package dev.toolbox.feature.irremote

import dev.toolbox.core.ir.IrPattern
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 全帧重发的协议（三星、索尼、RC5 / RC6）按住多久才开始重发。点一下通常在 100～200 ms 内松手，
 * 不等一下的话，三星这种整帧重发的协议点一下会多发一帧，数字键可能被电视当成按了两次。
 * NEC 的重复码只表示「还按着」，不会多算一次，所以不等。
 */
const val HOLD_DELAY_MILLIS = 300L

/** 一直按着最多重发多久，防止手指卡住时一直发。 */
const val MAX_HOLD_MILLIS = 30_000L

/** 一次按下要发的东西：首帧，和按住时重发的帧（NEC 是短重复码，其他协议是同一帧）。 */
data class PressFrames(val first: IrPattern, val repeat: IrPattern, val dedicatedRepeat: Boolean)

/**
 * 一次按下的发射时序（纯逻辑，时间和发射都由调用方给，测试里用虚拟时间）。
 *
 * - 按下立即发首帧。
 * - 之后按帧周期（波形自带尾部静默，总时长就是周期）排出后续各帧的时刻；每个时刻到了先看还按着没有，松手就停。
 * - 整帧重发的协议，前 [holdDelayMillis] 里的时刻跳过不发（见 [HOLD_DELAY_MILLIS]）。
 * - [transmit] 一般阻塞到这一帧发完；它比周期慢时不补发落下的帧，从发完的时刻接着排。
 *
 * @return 发了几帧。
 */
suspend fun runPress(
    frames: PressFrames,
    isHeld: () -> Boolean,
    nowMillis: () -> Long,
    transmit: suspend (IrPattern) -> Unit,
    holdDelayMillis: Long = HOLD_DELAY_MILLIS,
    maxHoldMillis: Long = MAX_HOLD_MILLIS,
): Int {
    val start = nowMillis()
    transmit(frames.first)
    var sent = 1
    val period = ceilMillis(frames.repeat.totalMicros).coerceAtLeast(1)
    var due = start + ceilMillis(frames.first.totalMicros)
    while (true) {
        val wait = due - nowMillis()
        if (wait > 0) delay(wait)
        if (!isHeld()) break
        if (due - start >= maxHoldMillis) break
        if (frames.dedicatedRepeat || due - start >= holdDelayMillis) {
            transmit(frames.repeat)
            sent++
            due = maxOf(due + period, nowMillis())
        } else {
            due += period
        }
    }
    return sent
}

/**
 * 串行发射队列：所有发射排成一队，一次只发一个（`ConsumerIrManager.transmit` 一次只能发一段）。
 * 队列满了新的请求直接丢掉（[offer] 返回 false），不在后面越积越多。
 * [cancelAll] 停掉正在发的（发到一半的那一帧系统会发完）并清空排队的；之后还能接着用。
 * 只在一个线程（主线程）上调用。
 */
class SerialQueue<T>(
    private val scope: CoroutineScope,
    private val capacity: Int = 4,
    private val handler: suspend (T) -> Unit,
) {
    private var channel = Channel<T>(capacity)
    private var worker: Job? = null

    fun offer(item: T): Boolean {
        if (worker?.isActive != true) {
            val ch = channel
            worker = scope.launch { for (next in ch) handler(next) }
        }
        return channel.trySend(item).isSuccess
    }

    fun cancelAll() {
        worker?.cancel()
        worker = null
        channel.cancel()
        channel = Channel(capacity)
    }
}
