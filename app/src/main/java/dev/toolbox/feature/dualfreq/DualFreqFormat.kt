package dev.toolbox.feature.dualfreq

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 双频实验页的数字格式。`Locale.ROOT`，负号用「−」（U+2212），四舍五入成 0 的不带符号。 */
object DualFreqFormat {
    private const val MINUS = "−"

    private fun fixed(value: Double, decimals: Int): String = String.format(Locale.ROOT, "%.${decimals}f", value)

    /** 带正负号、[decimals] 位小数：「+0.42」「−0.42」「0.00」。 */
    fun signed(value: Double, decimals: Int): String {
        val text = fixed(abs(value), decimals)
        val zero = text.all { it == '0' || it == '.' }
        return when {
            zero -> text
            value < 0 -> MINUS + text
            else -> "+$text"
        }
    }

    /** 不带正号、[decimals] 位小数，负数用「−」。 */
    fun plain(value: Double, decimals: Int): String {
        val text = fixed(abs(value), decimals)
        val zero = text.all { it == '0' || it == '.' }
        return if (value < 0 && !zero) MINUS + text else text
    }

    /** ΔTEC：两位小数，带符号。 */
    fun deltaTecu(value: Double): String = signed(value, 2)

    /** 伪距法的噪声（TECU）：小于 10 时一位小数，否则取整。 */
    fun noiseTecu(value: Double): String = if (value < 10.0) fixed(value, 1) else value.roundToLong().toString()

    /** 米，一位小数。 */
    fun meters(value: Double): String = plain(value, 1)

    /** 米 → 厘米，一位小数，带符号。 */
    fun signedCentimeters(meters: Double): String = signed(meters * 100.0, 1)

    /** 米 → 厘米，一位小数，不带正号。 */
    fun centimeters(meters: Double): String = plain(meters * 100.0, 1)

    /** 米 → 毫米，取整。 */
    fun millimeters(meters: Double): String = (meters * 1000.0).roundToLong().toString()

    /** 角度取整（度）。 */
    fun degrees(value: Double): String = value.roundToInt().toString()

    /** 秒数拆成分、秒。负数当 0。 */
    fun minutesAndSeconds(totalSeconds: Long): Pair<Long, Long> {
        val s = totalSeconds.coerceAtLeast(0)
        return s / 60 to s % 60
    }
}
