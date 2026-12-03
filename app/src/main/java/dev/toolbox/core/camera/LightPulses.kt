package dev.toolbox.core.camera

import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/**
 * 一个开 / 关的边沿。
 *
 * @property atNanos 从序列起点算起的时间。
 * @property on 这一刻起是亮还是灭。
 * @property index 调用方自用的编号（摩尔斯码：发到第几个字符）。
 */
data class LightEdge(val atNanos: Long, val on: Boolean, val index: Int = -1)

/**
 * 按单调时钟依次执行一串边沿，手电的 SOS / 摩尔斯码和频闪仪的闪光灯模式共用。
 *
 * **不漂移**：每个边沿的时刻都是「起点 + 偏移」，不是「上一个边沿 + 间隔」，执行耗时、调度抖动只影响单个边沿，
 * 不会一路累积；跑一小时和跑一秒的误差一样。等待用 [delay]（毫秒精度，向上取整），所以单个边沿最多晚约 1 ms
 * 再加上 [apply] 自己的耗时。
 *
 * @param nowNanos 单调时钟（`System.nanoTime` / `SystemClock.elapsedRealtimeNanos`，测试里用虚拟时间）。
 * @param startNanos 序列起点，默认是现在。
 * @param lateToleranceNanos 晚了超过这么多的**亮灯**边沿直接跳过（频闪仪：宁可少闪一下，也不要连着补闪）；
 *   灭灯边沿再晚也执行，灯不会因为跳过而一直亮着。默认不跳（摩尔斯码：不能丢字，晚了就立刻补上）。
 * @param apply 执行一个边沿（开灯 / 关灯）。抛异常会结束整个序列。
 * @return 跳过了几个边沿。
 */
suspend fun runLightEdges(
    edges: Iterator<LightEdge>,
    nowNanos: () -> Long,
    startNanos: Long = nowNanos(),
    lateToleranceNanos: Long = Long.MAX_VALUE,
    apply: suspend (LightEdge) -> Unit,
): Int {
    var skipped = 0
    while (edges.hasNext()) {
        coroutineContext.ensureActive()
        val edge = edges.next()
        val due = startNanos + edge.atNanos
        val wait = due - nowNanos()
        if (wait > 0) {
            delay((wait + NANOS_PER_MILLI - 1) / NANOS_PER_MILLI)
        } else if (edge.on && -wait > lateToleranceNanos) {
            skipped++
            continue
        }
        apply(edge)
    }
    return skipped
}

private const val NANOS_PER_MILLI = 1_000_000L

/**
 * 周期性的亮灭：每个周期开头亮 [onNanos]，其余时间灭。第 k 个周期的边沿在 `round(k × period)`，
 * 由 k 直接算出，长时间运行也不累积舍入误差。无限序列。
 */
fun periodicEdges(periodNanos: Double, onNanos: Double): Sequence<LightEdge> {
    require(periodNanos > 0 && onNanos > 0 && onNanos < periodNanos)
    return generateSequence(0L) { it + 1 }.flatMap { k ->
        val start = k * periodNanos
        sequenceOf(
            LightEdge(Math.round(start), on = true, index = k.toInt()),
            LightEdge(Math.round(start + onNanos), on = false, index = k.toInt()),
        )
    }
}
