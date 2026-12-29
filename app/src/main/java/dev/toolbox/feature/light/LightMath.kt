package dev.toolbox.feature.light

import dev.toolbox.core.fixed
import dev.toolbox.core.measure.NO_READING_TEXT
import dev.toolbox.core.source.MOTION_PX_PER_DP
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** 快门时间的显示形式：短于 2/3 s 写成「1/N s」（N ≥ 2），否则写秒数。 */
sealed interface ShutterDisplay {
    data class Fraction(val denominator: Int) : ShutterDisplay
    data class Seconds(val text: String) : ShutterDisplay
}

/** 一个照度写出来的样子：大数字、曝光值、快门；后两个没有时为 null。三样都一样的两个照度，页面上看不出差别。 */
internal data class LuxTexts(val lux: String, val ev: String?, val shutter: ShutterDisplay?)

/** 照度计的纯计算。 */
internal object LightMath {

    /** 入射式测光的校准常数 C（lux·s/ISO 下的常用值）：EV₁₀₀ = log₂(E · 100 / C) = log₂(E / 2.5)。 */
    const val INCIDENT_CALIBRATION = 250.0
    const val ISO = 100.0
    const val APERTURE = 2.8

    /** 刻度条两端：1 lux 到 100 000 lux，按对数均分五段。 */
    const val SCALE_MIN_LUX = 1f
    const val SCALE_MAX_LUX = 100_000f

    /** 刻度条上的位置 0..1：log₁₀(lux) / 5，1 lux 以下贴左端，100 k 以上贴右端。 */
    fun scalePosition(lux: Float): Float {
        if (lux.isNaN() || lux <= SCALE_MIN_LUX) return 0f
        val p = log10(lux / SCALE_MIN_LUX) / log10(SCALE_MAX_LUX / SCALE_MIN_LUX)
        return p.coerceIn(0f, 1f)
    }

    /** 刻度条有多长（dp），宁可估大。 */
    private const val SCALE_DP = 400f

    /** 两个照度的游标在刻度条上差多少像素。 */
    fun pixelsBetween(a: Float, b: Float): Float = abs(scalePosition(a) - scalePosition(b)) * SCALE_DP * MOTION_PX_PER_DP

    /** ISO 100 下的曝光值。照度 ≤ 0、NaN 或无穷大时没有定义，返回 null。 */
    fun ev(lux: Float): Double? =
        if (!lux.isFinite() || lux <= 0f) null else ln(lux * ISO / INCIDENT_CALIBRATION) / ln(2.0)

    /** f/[APERTURE] 时的快门时间（秒）：t = N² / 2^EV。 */
    fun shutterSeconds(ev: Double): Double = APERTURE * APERTURE / 2.0.pow(ev)

    /**
     * 快门时间的显示形式。分数形式的分母至少是 2：短于 2/3 s 时 1/t 大于 1.5，四舍五入后 ≥ 2；
     * 2/3 s 及以上一律写秒数，不会出现「1/1 s」。时间不是正的有限值时返回 null（无读数）。
     */
    fun shutterDisplay(seconds: Double): ShutterDisplay? = when {
        !seconds.isFinite() || seconds <= 0.0 || seconds > MAX_SHUTTER_SECONDS -> null
        seconds >= 10 -> ShutterDisplay.Seconds(seconds.roundToInt().toString())
        seconds >= FRACTION_MAX_SECONDS -> ShutterDisplay.Seconds(fixed(seconds, 1))
        else -> ShutterDisplay.Fraction((1 / seconds).roundToInt())
    }

    /** 分数形式和秒数形式的分界。 */
    const val FRACTION_MAX_SECONDS = 2.0 / 3.0

    /** 超过一小时的快门没有实际意义（照度接近 0 时会算出几十亿秒），不显示。 */
    const val MAX_SHUTTER_SECONDS = 3600.0

    /**
     * 低于这个照度时读数显示成「0」（一位小数四舍五入后就是 0.0）。
     * 平滑后的照度在读数归零后会无限逼近 0，按它算出的 EV 是 −40 这类没有意义的数，曝光换算这时显示「—」。
     */
    const val ZERO_DISPLAY_LUX = 0.05f

    /** 显示用的曝光值：照度显示成「0」时没有曝光值。 */
    fun displayEv(lux: Float): Double? = if (lux < ZERO_DISPLAY_LUX) null else ev(lux)

    /** EV 的文字：一位小数，负号用 U+2212。NaN / 无穷大写「—」。 */
    fun formatEv(ev: Double): String {
        if (!ev.isFinite()) return NO_READING_TEXT
        val tenths = (ev * 10).roundToInt()
        val body = fixed(abs(tenths) / 10.0, 1)
        return if (tenths < 0) "−$body" else body
    }

    /**
     * 照度的文字：1 万以上写「12.3k」，10 以上取整，10 以下保留一位小数（正好 0 写「0」）。NaN / 无穷大写「—」。
     */
    fun formatLux(lux: Float): String = when {
        !lux.isFinite() -> NO_READING_TEXT
        lux >= 10_000f -> "${fixed(lux / 1000f, 1)}k"
        lux >= 10f -> lux.roundToInt().toString()
        lux < ZERO_DISPLAY_LUX -> "0"
        else -> fixed(lux, 1)
    }

    fun texts(lux: Float): LuxTexts {
        val ev = displayEv(lux)
        return LuxTexts(formatLux(lux), ev?.let(::formatEv), ev?.let { shutterDisplay(shutterSeconds(it)) })
    }

    /**
     * 没有新读数时自己也在走的数（时间加权的平均、还差一点没走完的平滑读数），再过多少纳秒写出来的字会变；
     * 不会再变时为 null。
     *
     * 这些数时时刻刻都在变，写出来的字却隔很久才变一次。照这里给的时间睡，不用每一帧都醒来拼一遍。
     * 先一倍一倍往后看，看到字变了再对半找到一毫秒以内。最多看到 [LONGEST_WAIT_NANOS]，再远的到时候接着看；
     * 最少等 [SHORTEST_WAIT_NANOS]，一帧里变几次也只写一次。
     *
     * 只用于一直朝 [end] 走、不回头的数，这样字变过一次就不会又变回去。
     *
     * @param end 走到头是多少。
     * @param text 写成什么样。
     * @param after 再过这么多纳秒时是多少。
     */
    fun <T> nanosToNewText(end: Float, text: (Float) -> T, after: (Long) -> Float): Long? {
        val shown = text(after(0L))
        if (text(end) == shown) return null
        var same = 0L
        var changed = SHORTEST_WAIT_NANOS
        while (text(after(changed)) == shown) {
            if (changed >= LONGEST_WAIT_NANOS) return changed
            same = changed
            changed *= 2
        }
        if (same == 0L) return changed
        while (changed - same > 1_000_000L) {
            val middle = (same + changed) / 2
            if (text(after(middle)) == shown) same = middle else changed = middle
        }
        return changed
    }

    /** 60 Hz 的一帧。 */
    const val SHORTEST_WAIT_NANOS = 16_000_000L
    const val LONGEST_WAIT_NANOS = 60_000_000_000L
}

/**
 * 进入页面以来的最小 / 平均 / 最大。
 *
 * 平均按时间加权：光线传感器多数是「变了才报」，读数不变时没有新读数，按条数平均会偏向变化多的时段。
 * 每个读数一直有效到下一条读数（或到「现在」）。时间用调用方给的同一个时钟（毫秒级的单调时钟即可）。
 */
class LightStats {
    var min: Float? = null
        private set
    var max: Float? = null
        private set

    private var weightedSum = 0.0
    private var totalSeconds = 0.0
    private var lastValue: Float? = null
    private var lastNanos: Long? = null

    /** 加一条读数。NaN / 无穷大不计入（否则最小、平均、最大会一直是 NaN）。 */
    fun add(lux: Float, nowNanos: Long) {
        if (!lux.isFinite()) return
        closeSegment(nowNanos)
        lastValue = lux
        lastNanos = nowNanos
        min = min?.coerceAtMost(lux) ?: lux
        max = max?.coerceAtLeast(lux) ?: lux
    }

    /**
     * 读数中断（页面退到后台、传感器注销）：中断期间没有数据，不计入平均。
     * 下一条读数从它到达时开始计时。
     */
    fun pause(nowNanos: Long) {
        closeSegment(nowNanos)
        lastNanos = null
    }

    /** 到 [nowNanos] 为止的时间加权平均；没有读数时为 null。 */
    fun average(nowNanos: Long): Float? {
        val value = lastValue ?: return null
        val since = lastNanos
        val pending = if (since != null) ((nowNanos - since).coerceAtLeast(0L)) / 1e9 else 0.0
        val total = totalSeconds + pending
        if (total <= 0.0) return value
        return ((weightedSum + value * pending) / total).toFloat()
    }

    /**
     * 一直没有新读数的话，从 [nowNanos] 起再过多少纳秒，平均写成 [text] 会和这时不一样；不会再变时为 null。
     * 读数不变时平均一直朝它靠，不回头。
     */
    fun nanosToNewAverage(nowNanos: Long, text: (Float) -> String): Long? {
        val value = lastValue ?: return null
        // 中断了：平均停着
        if (lastNanos == null) return null
        return LightMath.nanosToNewText(value, text) { average(nowNanos + it) ?: value }
    }

    private fun closeSegment(nowNanos: Long) {
        val value = lastValue ?: return
        val since = lastNanos ?: return
        val dt = (nowNanos - since).coerceAtLeast(0L) / 1e9
        weightedSum += value * dt
        totalSeconds += dt
        lastNanos = nowNanos
    }
}
