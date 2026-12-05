package dev.toolbox.feature.bounce

import dev.toolbox.feature.actimer.formatFixed
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * 一次弹跳：第 [index] 段空中时间（从 0 起，第 0 段是第一次落地到第二次落地之间）。
 *
 * @property flightSeconds 这一段在空中的时间（相邻两次落地的间隔）。
 * @property apexMeters 这一段弹起的最高点（[BounceMath.apexMeters]）。
 * @property restitution 这一段和上一段的时间比，就是这一次落地的恢复系数；第 0 段没有上一段，为 null。
 */
data class Bounce(
    val index: Int,
    val flightSeconds: Double,
    val apexMeters: Double,
    val restitution: Double?,
)

/**
 * 一次测量的结果。
 *
 * @property bounces 用上的每一段弹跳，按时间先后。
 * @property restitution 总的恢复系数：各段空中时间取对数后的直线拟合斜率换回来；只有一段时为 null。
 * @property firstApexMeters 第一次弹起的高度。
 * @property dropHeightMeters 最初的下落高度：第一次弹起高度除以第一次落地的恢复系数的平方；只有一段时为 null。
 * @property energyKept 每次落地保留的能量比例（恢复系数的平方）；只有一段时为 null。
 * @property droppedLeading 第一声和后面的节奏对不上，当作别的响声去掉了。
 * @property truncated 后面有落地没用上（间隔没有继续变短，或者和整体节奏差得太远）。
 */
data class BounceResult(
    val bounces: List<Bounce>,
    val restitution: Double?,
    val firstApexMeters: Double,
    val dropHeightMeters: Double?,
    val energyKept: Double?,
    val droppedLeading: Boolean = false,
    val truncated: Boolean = false,
) {
    /** 用上的落地次数（段数 + 1）。 */
    val impactCount: Int get() = bounces.size + 1
}

/** 弹跳球的公式和格式化。纯函数。 */
object BounceMath {
    /** 标准重力加速度。 */
    const val G = 9.80665

    /** 第一段比值和其余比值的中位数差出这么多（相对），就当第一声是别的响声。 */
    const val LEADING_TOLERANCE = 0.15

    /** 某个比值和全部比值的中位数差出这么多（相对），就在这里截断。 */
    const val MID_TOLERANCE = 0.25

    /** 空中时间 [flightSeconds] 对应的弹起高度：上升、下落各一半时间，h = g·(t/2)²/2 = g·t²/8。 */
    fun apexMeters(flightSeconds: Double): Double = G * flightSeconds * flightSeconds / 8

    /**
     * 由落地时刻（秒，升序）算结果；不到两个时刻时为 null。
     *
     * 1. 间隔有 4 段以上时，第一段比值和其余比值的中位数差出 [LEADING_TOLERANCE]，丢掉第一个时刻
     *    （松手前碰到东西、手机被碰了一下）。
     * 2. 比值有 3 个以上时，第一个和全部比值的中位数差出 [MID_TOLERANCE] 的地方截断。不太弹的球漏听一次时，
     *    合并出来的间隔和前一段的比值是 e·(1 + e)，e 小于约 0.62 时仍小于 1，只看「间隔变短」拦不住。
     * 3. 总的恢复系数用对数直线拟合：各段时间等比递减，取对数后是一条直线，斜率就是 ln e。用上所有段，比只用相邻两段稳。
     * 4. 下落高度用离第一次落地最近的那个比值反推（恢复系数会随落地速度变，第一次落地的速度最大）。
     */
    fun analyze(times: DoubleArray): BounceResult? {
        if (times.size < 2) return null
        var intervals = DoubleArray(times.size - 1) { times[it + 1] - times[it] }
        if (intervals.any { it <= 0.0 }) return null

        var droppedLeading = false
        if (intervals.size >= 4) {
            val first = intervals[1] / intervals[0]
            val rest = DoubleArray(intervals.size - 2) { intervals[it + 2] / intervals[it + 1] }
            if (abs(first / median(rest) - 1) > LEADING_TOLERANCE) {
                intervals = intervals.copyOfRange(1, intervals.size)
                droppedLeading = true
            }
        }

        var truncated = false
        val ratios = ratios(intervals)
        if (ratios.size >= 3) {
            val m = median(ratios)
            val k = ratios.indexOfFirst { abs(it / m - 1) > MID_TOLERANCE }
            if (k >= 0) {
                intervals = intervals.copyOf(k + 1)
                truncated = true
            }
        }

        val bounces = intervals.mapIndexed { i, t ->
            Bounce(i, t, apexMeters(t), if (i == 0) null else t / intervals[i - 1])
        }
        val restitution = if (intervals.size >= 2) exp(logSlope(intervals)) else null
        val firstApex = apexMeters(intervals[0])
        val e1 = if (intervals.size >= 2) intervals[1] / intervals[0] else null
        return BounceResult(
            bounces = bounces,
            restitution = restitution,
            firstApexMeters = firstApex,
            dropHeightMeters = e1?.let { firstApex / (it * it) },
            energyKept = restitution?.let { it * it },
            droppedLeading = droppedLeading,
            truncated = truncated,
        )
    }

    /** 点 (i, ln t[i]) 的最小二乘直线斜率。至少两个点。 */
    private fun logSlope(intervals: DoubleArray): Double {
        val n = intervals.size
        val meanX = (n - 1) / 2.0
        var meanY = 0.0
        for (t in intervals) meanY += ln(t)
        meanY /= n
        var sxy = 0.0
        var sxx = 0.0
        for (i in 0 until n) {
            val dx = i - meanX
            sxy += dx * (ln(intervals[i]) - meanY)
            sxx += dx * dx
        }
        return sxy / sxx
    }

    private fun ratios(intervals: DoubleArray): DoubleArray =
        DoubleArray(maxOf(0, intervals.size - 1)) { intervals[it + 1] / intervals[it] }

    internal fun median(values: DoubleArray): Double {
        val sorted = values.copyOf().also { it.sort() }
        val n = sorted.size
        return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
    }

    /** 恢复系数，两位小数。 */
    fun formatRestitution(e: Double): String = formatFixed(e, 2)

    /** 高度（厘米的数字，不带单位）：不到 1 m 写一位小数，1 m 以上取整。 */
    fun formatHeight(meters: Double): String {
        val cm = meters * 100
        // 按显示出来的一位小数选格式：99.96 cm 会进成「100.0」，应当写成「100」
        val tenths = (cm * 10).roundToLong() / 10.0
        return if (tenths < 100.0) String.format(Locale.ROOT, "%.1f", tenths) else cm.roundToInt().toString()
    }

    /** 空中时间（秒），三位小数。 */
    fun formatFlight(seconds: Double): String = formatFixed(seconds, 3)

    /** 比例换成百分数（不带 %），取整。 */
    fun formatPercent(fraction: Double): String = (fraction * 100).roundToInt().toString()
}
