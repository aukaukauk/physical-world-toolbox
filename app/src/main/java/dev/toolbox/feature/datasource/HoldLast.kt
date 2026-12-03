package dev.toolbox.feature.datasource

import dev.toolbox.core.source.SensorReading
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch

/** 多久没有新读数就补一个点（曲线约每秒滚动 10 次）。 */
internal const val HOLD_PERIOD_MILLIS = 100L

private sealed interface HoldEvent {
    class Value(val reading: SensorReading) : HoldEvent
    data object Tick : HoldEvent
}

/**
 * 「变化时才上报」的传感器读数不变时不会有新读数，而曲线的时间窗是按最新一个点算的（`TimeSeriesChart`），
 * 曲线就会停住不动，看起来像卡死了。这里在没有新读数时每 [periodMillis] 补一个点：数值照抄上一条，
 * 时间往后推实际过去的时长，曲线就能一直往左滚，平的一段就是「读数没变」。
 *
 * - 只给曲线的历史用，读数文字和实测采样率不经过这里（补的点 [SensorReading.sampleRateHz] 为 null）。
 * - 连续上报的传感器两条读数之间不到 [periodMillis]，不会补点。
 * - 时间戳不会倒退：真读数的时间早于已经补出去的点时，按已补到的时间算（滚动历史遇到倒退会清空）。
 * - 一个收集者一份状态，按顺序处理，不需要加锁。
 *
 * @param nanoClock 单调时钟（纳秒），只用差值；测试里换成虚拟时间。
 */
internal fun Flow<SensorReading>.holdLast(
    periodMillis: Long = HOLD_PERIOD_MILLIS,
    nanoClock: () -> Long = System::nanoTime,
): Flow<SensorReading> {
    val upstream = this
    val periodNanos = periodMillis * 1_000_000L
    return flow {
        // 每个收集者一份状态
        var last: SensorReading? = null
        var receivedAt = 0L
        var emittedNanos = Long.MIN_VALUE
        // 上游结束（传感器读不到、被注销）时一起结束，不留一个空转的计时器
        val merged = channelFlow {
            val ticker = launch {
                while (true) {
                    delay(periodMillis)
                    send(HoldEvent.Tick)
                }
            }
            upstream.collect { send(HoldEvent.Value(it)) }
            ticker.cancel()
        }
        val events = merged.transform { event ->
            when (event) {
                is HoldEvent.Value -> {
                    val r = event.reading
                    last = r
                    receivedAt = nanoClock()
                    val out = if (r.timestampNanos < emittedNanos) {
                        SensorReading(r.values, emittedNanos, r.accuracy, r.sampleRateHz)
                    } else {
                        r
                    }
                    emittedNanos = out.timestampNanos
                    emit(out)
                }
                HoldEvent.Tick -> {
                    val held = last ?: return@transform
                    val idle = nanoClock() - receivedAt
                    if (idle < periodNanos) return@transform
                    val t = maxOf(held.timestampNanos + idle, emittedNanos)
                    emittedNanos = t
                    emit(SensorReading(held.values, t, held.accuracy, null))
                }
            }
        }
        emitAll(events)
    }
}
