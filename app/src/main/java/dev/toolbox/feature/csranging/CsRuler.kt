package dev.toolbox.feature.csranging

import java.util.Locale

/** 尺子的几档量程（米）。 */
private val RULER_STEPS = listOf(5, 10, 20, 50, 100, 200)

/** 换回小一档之前，读数要比那一档小这么多：在分界上来回时尺子不来回换。 */
private const val RULER_SHRINK = 0.8

/** 尺子分几格。 */
const val RULER_DIVISIONS = 5

/**
 * 尺子最右边是多少米：放不下就换大一档，走近了再换回来。
 *
 * @param current 现在的量程。
 * @param meters 最近一次读数；没有时量程不变。
 */
fun rulerMax(current: Int, meters: Double?): Int {
    if (meters == null || !meters.isFinite()) return current
    val fit = RULER_STEPS.firstOrNull { it >= meters } ?: RULER_STEPS.last()
    if (fit >= current) return fit
    return RULER_STEPS.first { meters <= it * RULER_SHRINK || it >= current }
}

/** 第 [index] 格的刻度数字。 */
fun rulerLabel(max: Int, index: Int): String = String.format(Locale.ROOT, "%d", max * index / RULER_DIVISIONS)
