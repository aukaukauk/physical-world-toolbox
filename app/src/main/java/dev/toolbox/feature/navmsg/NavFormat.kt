package dev.toolbox.feature.navmsg

import java.time.LocalDate
import java.util.Locale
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

    /** 条数，千分位逗号：`1,286`。 */
    fun count(n: Int): String = String.format(Locale.ROOT, "%,d", n)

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

    /** 接收用时：`0:07`、`12:34`，满一小时写成 `1:02:03`（负数按 0）。 */
    fun elapsed(totalSeconds: Long): String {
        val s = totalSeconds.coerceAtLeast(0)
        val hours = s / 3600
        val minutes = s % 3600 / 60
        val seconds = s % 60
        return if (hours > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
        }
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
