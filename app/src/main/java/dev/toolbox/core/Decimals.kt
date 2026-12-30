package dev.toolbox.core

import java.util.Locale
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.abs

/**
 * 固定小数位数的写法，结果和 `String.format(Locale.ROOT, "%.${decimals}f", value)` 一个字不差（负号是「-」，−0.04 写成「-0.0」），
 * 只是快得多。读数每秒要写几十次，`String.format` 每次都要解析一遍格式、建一串对象，在传感器页上占到主线程的百分之五。
 */
fun fixed(value: Double, decimals: Int): String {
    val units = fixedUnits(value, decimals)
    if (units < 0) return format(value, decimals)
    val negative = value.toRawBits() < 0L
    // 负零、位数也属于键，不能只比较数值。只保留最常见的短读数，长数字照常转换。
    if (decimals < 4 && units < SHORT_LIMIT) {
        val index = (decimals * 2 + if (negative) 1 else 0) * SHORT_LIMIT + units
        return shortTexts[index] ?: render(units, decimals, negative).also { shortTexts.set(index, it) }
    }
    return render(units, decimals, negative)
}

private const val SHORT_LIMIT = 101
private val shortTexts = AtomicReferenceArray<String>(8 * SHORT_LIMIT)

// 十亿最多 10 位，另留符号和小数点各一位。只有常规短读数没命中时才取。
private val scratch = ThreadLocal.withInitial { CharArray(12) }

// 00 到 99 的十位和个位。只给两位以上的整数部分用。
private val pairs = CharArray(200) { i -> '0' + if (i % 2 == 0) i / 20 else i / 2 % 10 }

private fun render(value: Int, decimals: Int, negative: Boolean): String {
    val text = checkNotNull(scratch.get())
    var at = text.size
    var units = value
    if (decimals != 0) {
        repeat(decimals) {
            text[--at] = '0' + (units % 10)
            units /= 10
        }
        text[--at] = '.'
    }
    while (units >= 100) {
        val slot = units % 100 * 2
        text[--at] = pairs[slot + 1]
        text[--at] = pairs[slot]
        units /= 100
    }
    if (units < 10) {
        text[--at] = '0' + units
    } else {
        text[--at] = pairs[units * 2 + 1]
        text[--at] = pairs[units * 2]
    }
    if (negative) text[--at] = '-'
    return text.concatToString(at, text.size)
}

/** 固定小数的绝对值换成整数单位。舍入边界、大数或不支持的位数用 -1 表示，交给格式化器。 */
internal fun fixedUnits(value: Double, decimals: Int): Int {
    if (decimals !in POWERS.indices) return -1
    val scaled = abs(value) * POWERS[decimals]
    if (!(scaled < MAX_SCALED)) return -1
    val units = scaled.toInt()
    val rest = scaled - units
    // 乘以 10ⁿ 可能把边界附近的数挪到半格上。只直接进位能精确表示的半格，
    // 即 |value| = 奇数 / 2ⁿ⁺¹。乘 2ⁿ⁺¹ 只改变二进制指数，且结果小于 2 × 10⁹。
    // 转整数并置最低位后仍精确相等才是奇数。其余仍由原格式化器处理。
    if (abs(rest - 0.5) < NEAR_HALF) {
        val binary = abs(value) * (2 shl decimals)
        if ((binary.toInt() or 1).toDouble() == binary) return units + 1
        return -1
    }
    return if (rest > 0.5) units + 1 else units
}

/** 见上。和 `String.format` 一样按 `Double` 算。 */
fun fixed(value: Float, decimals: Int): String = fixed(value.toDouble(), decimals)

private fun format(value: Double, decimals: Int) = String.format(Locale.ROOT, "%.${decimals}f", value)

private val POWERS = doubleArrayOf(1.0, 10.0, 100.0, 1_000.0, 10_000.0, 100_000.0, 1_000_000.0)

/** 放大以后不到这么大时，乘法的误差远小于 [NEAR_HALF]。 */
private const val MAX_SCALED = 1e9
private const val NEAR_HALF = 1e-5
