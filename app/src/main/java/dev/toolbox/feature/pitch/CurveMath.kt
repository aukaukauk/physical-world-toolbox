package dev.toolbox.feature.pitch

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 曲线纵轴的范围。纵轴按音高等距（一个八度占一样高），上下限落在从 75 Hz 起每半个八度一档的格子上：
 * 第 0 档是 75 Hz，第 4 档是 300 Hz。
 */
data class CurveWindow(val low: Int, val high: Int) {
    companion object {
        /** 75–300 Hz：平常说话都在里面。 */
        val SPEECH = CurveWindow(0, 4)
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

    /** 纵轴最多标几个刻度。 */
    const val MAX_MARKS = 5

    private const val BASE_HZ = 75.0
    private const val STEPS_PER_OCTAVE = 2
    private const val MIN_STEPS = 4

    /** 曲线离上下边至少留多少档。 */
    private const val MARGIN_STEPS = 0.1

    /** 离上下边太近的刻度不标（占纵轴的比例），数字会伸出去。 */
    private const val MARK_MARGIN = 0.06

    /** 刻度用的数，从密到疏，取放得下的最密一组。每个都再乘 10、100、1000。 */
    private val MARK_SETS = listOf(
        listOf(1.0, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 6.0, 8.0),
        listOf(1.0, 1.5, 2.0, 3.0, 5.0, 7.0),
        listOf(1.0, 2.0, 3.0, 5.0),
        listOf(1.0, 2.0, 5.0),
        listOf(1.0, 3.0),
        listOf(1.0),
    )

    /** 频率在第几档，带小数。 */
    fun step(hz: Double): Double = STEPS_PER_OCTAVE * log2(hz / BASE_HZ)

    /** 频率在纵轴上的位置：0 在下限 [low] 档，1 在上限 [high] 档；超出的不夹。 */
    fun fraction(hz: Double, low: Float, high: Float): Float = ((step(hz) - low) / (high - low)).toFloat()

    /**
     * 装得下 [values]（NaN 是没有声音的帧）的纵轴。都在说话的范围里时固定用 [CurveWindow.SPEECH]；不在时按数据取，
     * 至少两个八度。最高、最低的各 2% 不算，偶尔认错的几帧不会把纵轴撑开。没有数据时还是 [previous]。
     */
    fun window(values: FloatArray, previous: CurveWindow): CurveWindow {
        val sorted = values.filter { !it.isNaN() }.sorted()
        return window(DoubleArray(sorted.size) { sorted[it].toDouble() }, sorted.size, previous)
    }

    /** 同上，给已经排好的：[sorted] 的前 [count] 个从小到大，没有 NaN。 */
    internal fun window(sorted: DoubleArray, count: Int, previous: CurveWindow): CurveWindow {
        if (count == 0) return previous
        val trim = count / 50
        val from = step(sorted[trim]) - MARGIN_STEPS
        val to = step(sorted[count - 1 - trim]) + MARGIN_STEPS
        if (from >= CurveWindow.SPEECH.low - MARGIN_STEPS && to <= CurveWindow.SPEECH.high + MARGIN_STEPS) return CurveWindow.SPEECH
        var low = floor(from).toInt()
        var high = ceil(to).toInt()
        // 不够两个八度：哪边离得近就往哪边加，曲线留在中间
        while (high - low < MIN_STEPS) if (from - low < high - to) low-- else high++
        return CurveWindow(low, high)
    }

    /** 纵轴上标数字的频率，从低到高，最多 [MAX_MARKS] 个整数。 */
    fun marks(window: CurveWindow): List<Int> {
        val low = window.low.toFloat()
        val high = window.high.toFloat()
        for (set in MARK_SETS) {
            val marks = (1..3).flatMap { exponent -> set.map { it * 10.0.pow(exponent) } }
                .filter { fraction(it, low, high) in MARK_MARGIN.toFloat()..(1 - MARK_MARGIN).toFloat() }
            if (marks.size <= MAX_MARKS) return marks.map { it.roundToInt() }
        }
        return emptyList()
    }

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
