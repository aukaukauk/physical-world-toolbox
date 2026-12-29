package dev.toolbox.feature.pitch

import kotlin.math.roundToInt

/** 曲线纵轴的上下限，单位 Hz。中间分成一样高的 [CurveMath.DIVISIONS] 格，一格 [stepHz]。 */
data class CurveWindow(val low: Int, val high: Int) {
    val stepHz: Int get() = (high - low) / CurveMath.DIVISIONS

    companion object {
        /** 50–300 Hz：平常说话都在里面。 */
        val SPEECH = CurveWindow(50, 300)
    }
}

/**
 * 音高曲线和统计的纯计算：纵轴、刻度、两段参考范围、百分位和格式化。单元测试覆盖。
 *
 * 两条参考带是成年人说话基频常被引用的两段范围（低的一段约 85–180 Hz，高的一段约 165–255 Hz），
 * 中间 165–180 Hz 重叠。界面上只画成纵轴旁边的两根竖条，不写它们代表谁。
 */
object CurveMath {
    const val LOW_BAND_FROM_HZ = 85.0
    const val LOW_BAND_TO_HZ = 180.0
    const val HIGH_BAND_FROM_HZ = 165.0
    const val HIGH_BAND_TO_HZ = 255.0

    /** 统计用最近多少秒的有声帧。 */
    const val STATS_SECONDS = 60.0

    /** 攒够这么多秒的有声帧才给统计值。 */
    const val MIN_STATS_SECONDS = 0.5

    /** 常用范围取有声帧的第几个百分位到第几个。 */
    const val RANGE_LOW_PERCENTILE = 0.1
    const val RANGE_HIGH_PERCENTILE = 0.9

    /** 纵轴分几格，格线之间标数字。 */
    const val DIVISIONS = 5

    /** 一格可以是多少赫兹，取装得下的最小一档。 */
    private val STEPS_HZ = intArrayOf(50, 100, 200, 500, 1_000, 2_000)

    /** 曲线离上下边至少留多少（占纵轴的比例）。 */
    private const val MARGIN = 0.02

    /** 频率在纵轴上的位置：0 在下限 [low]，1 在上限 [high]，中间按赫兹平均分；超出的不夹。 */
    fun fraction(hz: Double, low: Float, high: Float): Float = ((hz - low) / (high - low)).toFloat()

    /**
     * 装得下 [values]（NaN 是没有声音的帧）的纵轴。都在说话的范围里时固定用 [CurveWindow.SPEECH]；不在时按数据取。
     * 最高、最低的各 2% 不算，偶尔认错的几帧不会把纵轴撑开。没有数据，或者 [previous] 还合适时不换。
     */
    fun window(values: FloatArray, previous: CurveWindow): CurveWindow {
        val sorted = values.filter { !it.isNaN() }.sorted()
        return window(DoubleArray(sorted.size) { sorted[it].toDouble() }, sorted.size, previous)
    }

    /** 同上，给已经排好的：[sorted] 的前 [count] 个从小到大，没有 NaN。 */
    internal fun window(sorted: DoubleArray, count: Int, previous: CurveWindow): CurveWindow {
        if (count == 0) return previous
        val trim = count / 50
        val from = sorted[trim]
        val to = sorted[count - 1 - trim]
        if (CurveWindow.SPEECH.holds(from, to)) return CurveWindow.SPEECH
        for (step in STEPS_HZ) {
            if (previous.stepHz == step && previous.holds(from, to)) return previous
            // 数据放在正中，下限对到整格、不低于 0
            val span = step * DIVISIONS
            val low = (((from + to - span) / 2 / step).roundToInt() * step).coerceAtLeast(0)
            val window = CurveWindow(low, low + span)
            if (window.holds(from, to)) return window
        }
        val step = STEPS_HZ.last()
        return CurveWindow(0, step * DIVISIONS)
    }

    private fun CurveWindow.holds(from: Double, to: Double): Boolean {
        val margin = (high - low) * MARGIN
        return from >= low + margin && to <= high - margin
    }

    /** 纵轴上标数字的频率，从低到高：上下两边之间的格线。 */
    fun marks(window: CurveWindow): List<Int> = (1 until DIVISIONS).map { window.low + it * window.stepHz }

    /** 排好序的 [sorted] 的第 [p]（0..1）个百分位，相邻两个之间线性插值。 */
    fun percentile(sorted: DoubleArray, p: Double, size: Int = sorted.size): Double {
        require(size > 0)
        val position = p.coerceIn(0.0, 1.0) * (size - 1)
        val below = position.toInt()
        val above = minOf(below + 1, size - 1)
        val t = position - below
        return sorted[below] * (1 - t) + sorted[above] * t
    }

    fun formatHz(hz: Double): String = hz.roundToInt().toString()

    /** 「142–196」：两头都取整，中间是短横线（U+2013）。 */
    fun formatRange(lowHz: Double, highHz: Double): String = "${lowHz.roundToInt()}–${highHz.roundToInt()}"
}
