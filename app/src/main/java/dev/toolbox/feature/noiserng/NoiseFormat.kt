package dev.toolbox.feature.noiserng

import java.math.BigInteger

/** 结果的格式化。显示用的负号是「−」，复制的文本用 ASCII 的「-」。 */
object NoiseFormat {
    private const val MINUS = "−"
    private const val ELLIPSIS = "…"

    /** 密钥每组几个字符。 */
    private const val HEX_GROUP_CHARS = 8
    private const val PASSWORD_SHORT_CHARS = 4

    /** 上标 0..9。 */
    private const val SUPERSCRIPTS = "\u2070\u00B9\u00B2\u00B3\u2074\u2075\u2076\u2077\u2078\u2079"

    /** 可能数不超过它时写成「1/100」，再多写成 2 的负几次方。 */
    private val FRACTION_MAX = BigInteger.valueOf(1_000_000)

    fun signed(v: Long): String = if (v < 0) MINUS + (-v).toString() else v.toString()

    /** 「1 – 100」。 */
    fun range(min: Int, max: Int): String = "${signed(min.toLong())} – ${signed(max.toLong())}"

    /** 几个整数，空两格隔开。 */
    fun integers(values: List<Long>): String = values.joinToString("  ") { signed(it) }

    /** 十六进制，小写，每 8 个字符一组、组间一个空格（空格也是换行点）。 */
    fun hexGroups(bytes: List<Long>): String = hex(bytes).chunked(HEX_GROUP_CHARS).joinToString(" ")

    /** 复制用：小写、不带空格。 */
    fun hex(bytes: List<Long>): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            append(HEX_DIGITS[v ushr 4])
            append(HEX_DIGITS[v and 0xF])
        }
    }

    /** 历史里只写前 8 个字符。 */
    fun hexShort(bytes: List<Long>): String = hex(bytes).take(HEX_GROUP_CHARS) + ELLIPSIS

    /** 密码的原文。 */
    fun password(charset: PasswordCharset, values: List<Long>): String =
        buildString(values.size) { for (v in values) append(charset.chars[v.toInt()]) }

    /** 历史里的密码只写前几个字符。 */
    fun passwordShort(text: String): String = text.take(PASSWORD_SHORT_CHARS) + ELLIPSIS

    /** 「2⁻²⁵⁶」。 */
    fun negativePower(exponent: Int): String = "2\u207B" + superscript(exponent)

    /** 要不要把 N 写出来：太大的写不下。 */
    fun fits(outcomes: BigInteger): Boolean = outcomes <= FRACTION_MAX

    /** 瞎猜的概率 1/N，太小时写成不比它小的 2⁻ᵏ：放在「≤」右边仍然成立。 */
    fun chance(outcomes: BigInteger): String =
        if (fits(outcomes)) "1/$outcomes" else negativePower(outcomes.bitLength() - 1)

    private fun superscript(n: Int): String = n.toString().map { SUPERSCRIPTS[it - '0'] }.joinToString("")

    private val HEX_DIGITS = "0123456789abcdef".toCharArray()
}
