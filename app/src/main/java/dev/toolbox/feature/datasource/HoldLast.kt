package dev.toolbox.feature.datasource

import dev.toolbox.core.source.DisplayFrameClock
import dev.toolbox.core.source.FrameClock
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.frameTicks
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch

/** 多久没有新读数就开始补点。连续上报的传感器两条读数之间远不到这么久，不会被补点。 */
internal const val HOLD_AFTER_MILLIS = 100L

/** 提前这么久开始按帧等，第一个补的点才落在刚满 [HOLD_AFTER_MILLIS] 的那一帧上；比最慢的一帧长就行。 */
private const val WAKE_EARLY_NANOS = 40_000_000L

private sealed interface HoldEvent {
    class Value(val reading: SensorReading) : HoldEvent
    data object Tick : HoldEvent
}

/**
 * 「变化时才上报」的传感器读数不变时不会有新读数，而曲线的时间窗是按最新一个点算的（`TimeSeriesChart`），
 * 曲线就会停住不动，看起来像卡死了。这里在超过 [holdAfterMillis] 没有新读数后，**每帧**（和 [frameTicks] 一样每秒最多
 * 60 次，和曲线快照的节奏一致）补一个点：
 * 数值照抄上一条，时间往后推实际过去的时长，曲线就和连续上报的一样每帧往左滚，平的一段就是「读数没变」。
 * 补的点进了滚动历史会按格抽稀（见 `RollingHistory`），每帧一个也不会占满缓冲。
 *
 * - 只给曲线的历史用，读数文字和实测采样率不经过这里（补的点 [SensorReading.sampleRateHz] 为 null）。
 * - 连续上报的传感器两条读数之间不到 [holdAfterMillis]，不会补点。
 * - 时间戳不会倒退：真读数的时间早于已经补出去的点时，按已补到的时间算（滚动历史遇到倒退会清空）。
 * - 一个收集者一份状态，按顺序处理，不需要加锁。
 *
 * @param frames 帧时钟（[DisplayFrameClock]）；测试里换成虚拟时间。
 * @param now 读数用的那个时钟（`elapsedRealtimeNanos`）。给了的话，第一条读数早于现在时按现在算：重新订阅先收到的是
 *   数据源重放的旧读数，照它原来的时间补点，曲线要等补到上次离开的地方才接着走。
 * @param nanoClock 单调时钟（纳秒），只用差值；测试里换成虚拟时间。
 */
internal fun Flow<SensorReading>.holdLast(
    holdAfterMillis: Long = HOLD_AFTER_MILLIS,
    frames: FrameClock = DisplayFrameClock,
    now: (() -> Long)? = null,
    nanoClock: () -> Long = System::nanoTime,
): Flow<SensorReading> {
    val upstream = this
    val holdAfterNanos = holdAfterMillis * 1_000_000L
    return flow {
        // 每个收集者一份状态
        var last: SensorReading? = null
        var receivedAt = 0L
        // 手里这条读数发出去时的时间，补的点从它往后推
        var heldNanos = 0L
        var emittedNanos = Long.MIN_VALUE
        // 上游结束（传感器读不到、被注销）时一起结束，不留一个空转的计时器
        val merged = channelFlow {
            val arrived = AtomicLong(nanoClock())
            val ticker = launch {
                while (true) {
                    // 读数还在一条接一条地来：睡到快要补点的时候再按帧醒，不然每一帧都白醒一次
                    val spare = holdAfterNanos - WAKE_EARLY_NANOS - (nanoClock() - arrived.get())
                    if (spare > 0) {
                        delay((spare + 999_999L) / 1_000_000L)
                    } else {
                        // 有新读数来了就回去睡
                        frameTicks(frames).takeWhile { nanoClock() - arrived.get() >= holdAfterNanos - WAKE_EARLY_NANOS }
                            .collect { send(HoldEvent.Tick) }
                    }
                }
            }
            upstream.collect {
                arrived.set(nanoClock())
                send(HoldEvent.Value(it))
            }
            ticker.cancel()
        }
        val events = merged.transform { event ->
            when (event) {
                is HoldEvent.Value -> {
                    val r = event.reading
                    if (last == null && now != null) emittedNanos = maxOf(r.timestampNanos, now())
                    last = r
                    receivedAt = nanoClock()
                    val out = if (r.timestampNanos < emittedNanos) {
                        SensorReading(r.values, emittedNanos, r.accuracy, r.sampleRateHz)
                    } else {
                        r
                    }
                    emittedNanos = out.timestampNanos
                    heldNanos = out.timestampNanos
                    emit(out)
                }
                HoldEvent.Tick -> {
                    val held = last ?: return@transform
                    val idle = nanoClock() - receivedAt
                    if (idle < holdAfterNanos) return@transform
                    val t = maxOf(heldNanos + idle, emittedNanos)
                    if (t == emittedNanos) return@transform
                    emittedNanos = t
                    emit(SensorReading(held.values, t, held.accuracy, null))
                }
            }
        }
        emitAll(events)
    }
}
