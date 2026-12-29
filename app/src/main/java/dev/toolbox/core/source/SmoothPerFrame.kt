package dev.toolbox.core.source

import dev.toolbox.core.measure.OneEuroFilter
import dev.toolbox.core.measure.OneEuroParams
import dev.toolbox.core.measure.OneEuroState
import dev.toolbox.core.measure.OneEuroVectorFilter
import dev.toolbox.core.measure.OneEuroVectorState
import dev.toolbox.core.measure.Trajectory
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch

/** 一路读数的平滑器：吃一条读数（[nanos] 是到达时间），给出当前状态；还没有有效读数时为 null。 */
fun interface Smoother<in T, out S> {
    fun update(value: T, nanos: Long): S?
}

/** [smoothPerFrame] 发出的一次刷新：平滑器的状态，和这次刷新的时刻（文字按这个时刻求值：`state.at(nanos)`）。 */
class SmoothedFrame<out S>(val state: S, val nanos: Long) {
    override fun toString() = "SmoothedFrame($state @ $nanos)"
}

/** 一个数的 One Euro 平滑器；[select] 返回 null 的读数不进滤波器。每次收集新建一个。 */
fun <T> oneEuro(params: OneEuroParams, select: (T) -> Float?): () -> Smoother<T, OneEuroState> = {
    val filter = OneEuroFilter(params)
    Smoother { value, nanos ->
        val x = select(value)
        if (x == null) filter.state else filter.update(x, nanos)
    }
}

/** 几个分量的 One Euro 平滑器（最多前 [maxSize] 个）；[select] 返回 null 的读数不进滤波器。每次收集新建一个。 */
fun <T> oneEuroVector(
    params: OneEuroParams,
    maxSize: Int = Int.MAX_VALUE,
    select: (T) -> FloatArray?,
): () -> Smoother<T, OneEuroVectorState> = {
    val filter = OneEuroVectorFilter(params, maxSize)
    Smoother { value, nanos ->
        val v = select(value)
        if (v == null) filter.state else filter.update(v, nanos)
    }
}

/**
 * 每条读数都进平滑器（不跳过、不合并：滤波器要看到每一条），平滑后的状态按 [perFrame] 的节拍发出（每帧最多一次，
 * 不超过 [maxHz]）。和 [perFrame] 不同的是：读数停下来以后，只要输出还没停稳（[Trajectory.isSettled]），
 * 就继续每帧发一次，让文字走到最后一条读数为止；「变了才报」的光线传感器不会停在半路。停稳以后不占帧。
 *
 * 发出的是状态本身（[Trajectory]），不是某一刻的值：ViewModel 按 [SmoothedFrame.nanos] 求文字；界面在每个显示帧上
 * 求图形的位置，120 Hz 屏幕上气泡、表盘也每帧动。
 *
 * 平滑器在上游的协程里逐条更新，发出在另一个协程里：两边用锁隔开，平滑器本身不用线程安全。
 * 时间统一用 [nanoClock]（`System.nanoTime()`，和帧时间同一个基准）记读数的到达时间。
 *
 * 节拍默认是 [TimerFrameClock]：图形的位置由界面按显示帧求，这里不用和屏幕对齐，也就不用每一拍都去主线程等一帧。
 *
 * @param newSmoother 每次收集新建一个平滑器（每个收集者各自的状态）。
 */
fun <T, S : Trajectory<*>> Flow<T>.smoothPerFrame(
    newSmoother: () -> Smoother<T, S>,
    clock: FrameClock = TimerFrameClock,
    nanoClock: () -> Long = System::nanoTime,
    maxHz: Int = MAX_REFRESH_HZ,
): Flow<SmoothedFrame<S>> {
    val upstream = this
    val minInterval = minFrameIntervalNanos(maxHz)
    return channelFlow {
        val smoother = newSmoother()
        val lock = Any()
        var latest: S? = null
        val fresh = Channel<Unit>(Channel.CONFLATED)
        launch {
            try {
                upstream.collect { value ->
                    val s = synchronized(lock) {
                        smoother.update(value, nanoClock())?.also { latest = it }
                    }
                    if (s != null) fresh.trySend(Unit)
                }
            } finally {
                fresh.close()
            }
        }
        var lastFrame = NO_FRAME
        while (fresh.receiveCatching().isSuccess) {
            // 这一帧还没发过：立即发，不额外等一帧
            var now = nanoClock()
            while (true) {
                val s = synchronized(lock) { latest } ?: break
                send(SmoothedFrame(s, now))
                lastFrame = clock.awaitPacedFrame(lastFrame, minInterval)
                now = lastFrame
                // 等的期间来了新读数：下一轮发新的。没有新读数且已经停稳：睡到下一条读数
                if (fresh.tryReceive().isFailure && s.isSettled(lastFrame)) break
            }
        }
    }
}
