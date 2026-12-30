package dev.toolbox.core

import java.util.Locale
import kotlin.math.abs

/**
 * 固定小数位数的写法，结果和 `String.format(Locale.ROOT, "%.${decimals}f", value)` 一个字不差（负号是「-」，−0.04 写成「-0.0」），
 * 只是快得多。读数每秒要写几十次，`String.format` 每次都要解析一遍格式、建一串对象，在传感器页上占到主线程的百分之五。
 */
fun fixed(value: Double, decimals: Int): String {
    if (decimals !in POWERS.indices) return format(value, decimals)
    val scaled = abs(value) * POWERS[decimals]
    // 特别大的、NaN 和无穷大
    if (!(scaled < MAX_SCALED)) return format(value, decimals)
    var units = scaled.toLong()
    val rest = scaled - units
    // 正好在「五入」的边上：乘法有误差，得按十进制展开才知道进不进
    if (abs(rest - 0.5) < NEAR_HALF) return format(value, decimals)
    if (rest > 0.5) units++
    val negative = value < 0.0 || (value == 0.0 && 1.0 / value < 0.0)

    var digits = 1
    var bound = 10L
    while (bound <= units) {
        digits++
        bound *= 10
    }
    if (digits <= decimals) digits = decimals + 1
    val text = CharArray(digits + (if (decimals > 0) 1 else 0) + (if (negative) 1 else 0))
    var at = text.size
    for (k in 0 until digits) {
        if (k == decimals && k > 0) text[--at] = '.'
        text[--at] = '0' + (units % 10).toInt()
        units /= 10
    }
    if (negative) text[0] = '-'
    return text.concatToString()
}

/** 见上。和 `String.format` 一样按 `Double` 算。 */
fun fixed(value: Float, decimals: Int): String = fixed(value.toDouble(), decimals)

/** 给人看的写法：负号用「−」（U+2212），四舍五入后是 0 的不带负号。 */
fun fixedMinus(value: Double, decimals: Int): String {
    val text = fixed(value, decimals)
    if (text[0] != '-') return text
    val isZero = text.none { it != '-' && it != '0' && it != '.' }
    return if (isZero) text.substring(1) else "−" + text.substring(1)
}

/** 见上。 */
fun fixedMinus(value: Float, decimals: Int): String = fixedMinus(value.toDouble(), decimals)

/** 整数，负号用「−」（U+2212）：「−63」。 */
fun signed(value: Int): String = if (value < 0) "−${-value}" else value.toString()

private fun format(value: Double, decimals: Int) = String.format(Locale.ROOT, "%.${decimals}f", value)

private val POWERS = doubleArrayOf(1.0, 10.0, 100.0, 1_000.0, 10_000.0, 100_000.0, 1_000_000.0)

/** 放大以后不到这么大时，乘法的误差远小于 [NEAR_HALF]。 */
private const val MAX_SCALED = 1e9
private const val NEAR_HALF = 1e-5
