package dev.toolbox.feature.navmsg

import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/** 导航电文页的数字和文字格式。数字一律 `Locale.ROOT`，负号用 U+2212。 */
object NavFormat {
    const val MINUS: String = "−"

    private val HEX = "0123456789ABCDEF".toCharArray()

    /** 原始字节的十六进制，每 4 字节一组、组间一个空格：`8B0000A1 2C40F3D0 …`。 */
    fun hex(data: ByteArray): String {
        val out = StringBuilder(data.size * 2 + data.size / 4)
        data.forEachIndexed { i, b ->
            if (i > 0 && i % 4 == 0) out.append(' ')
            val v = b.toInt() and 0xFF
            out.append(HEX[v ushr 4]).append(HEX[v and 0xF])
        }
        return out.toString()
    }

    /** 科学计数法，三位有效数字：`1.12e−8`、`−5.96e−8`、`9.01e4`；0 写成 `0`。 */
    fun scientific(value: Double): String {
        if (value == 0.0 || !value.isFinite()) return if (value == 0.0) "0" else value.toString()
        val text = String.format(Locale.ROOT, "%.2e", value)
        val (mantissa, exponentText) = text.split('e')
        val exponent = exponentText.toInt()
        val exp = if (exponent < 0) MINUS + abs(exponent) else exponent.toString()
        return mantissa.replace("-", MINUS) + "e" + exp
    }

    /** 半长轴，千米、千分位逗号、整数：`26,560`。 */
    fun kilometers(meters: Double): String = String.format(Locale.ROOT, "%,d", (meters / 1000.0).roundToLong())

    /** 偏心率，四位小数：`0.0123`。 */
    fun eccentricity(e: Double): String = String.format(Locale.ROOT, "%.4f", e)

    /** 角度，一位小数：`55.1`。 */
    fun degrees(deg: Double): String = signedFixed(deg, 1)

    /** 头顶延迟，米、一位小数：`4.7`。 */
    fun meters(m: Double): String = signedFixed(m, 1)

    /** UTC 日期 `2026-12-31`。 */
    fun date(epochDay: Long): String = LocalDate.ofEpochDay(epochDay).toString()

    /** 把秒数拆成分和秒（负数按 0），文字由页面按资源拼。 */
    fun minutesAndSeconds(totalSeconds: Long): Pair<Long, Long> {
        val s = totalSeconds.coerceAtLeast(0)
        return s / 60 to s % 60
    }

    private fun signedFixed(value: Double, decimals: Int): String {
        val text = String.format(Locale.ROOT, "%.${decimals}f", value)
        // 四舍五入成 0 的不带负号
        return if (text.startsWith("-")) {
            val body = text.substring(1)
            if (body.all { it == '0' || it == '.' }) body else MINUS + body
        } else {
            text
        }
    }
}
