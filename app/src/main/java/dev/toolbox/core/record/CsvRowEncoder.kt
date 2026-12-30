package dev.toolbox.core.record

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.abs

/**
 * 一条录制的写盘协程独用。CSV 的数值、逗号、换行全是 ASCII，直接写字节，下一行复用同一块空间。
 * 表头仍单独按 UTF-8 编码。时间保留六位小数，读数保持九位有效数字、去尾零，舍入仍是 HALF_UP。
 */
internal class CsvRowEncoder(columns: Int) {
    var bytes = ByteArray(24 + columns * 20)
        private set
    private var length = 0
    private val digits = ByteArray(24)

    /** 返回这一行占了 [bytes] 的前多少字节。调用方必须在下一次编码前写完。 */
    fun encode(elapsedNanos: Long, values: DoubleArray): Int {
        length = 0
        // 先除再舍入，连 Long.MAX_VALUE 也不会溢出。录制器只会传非负时间。
        val us = abs(elapsedNanos / 1000) + if (abs(elapsedNanos % 1000) >= 500) 1 else 0
        if (elapsedNanos < 0 && us != 0L) put('-')
        decimal(us, 6)
        for (value in values) {
            reserve(20)
            put(',')
            if (value.isFinite()) number(value)
        }
        reserve(2)
        put('\r')
        put('\n')
        return length
    }

    private fun reserve(extra: Int) {
        if (length + extra > bytes.size) bytes = bytes.copyOf(maxOf(length + extra, bytes.size * 2))
    }

    private fun put(ch: Char) {
        bytes[length++] = ch.code.toByte()
    }

    private fun number(value: Double) {
        val x = abs(value)
        if (x == 0.0) {
            put('0')
            return
        }
        if (value < 0) put('-')
        if (x < 1e-7 || x >= 1e9) return exact(x)
        if (x == x.toInt().toDouble()) return decimal(x.toLong(), 0)
        // 先把九位有效数字移到整数部分。最多再做 8 次乘法，放大后误差远小于 0.0001。
        // 跨十进制数量级时，边界两侧都会舍入到同一整数幂。靠近半个单位才需要重看十进制展开。
        var scaled = x * 1e8
        var places = 8
        while (scaled < 1e8) {
            scaled *= 10.0
            places++
        }
        while (scaled >= 1e9 && places > 0) {
            scaled *= .1
            places--
        }
        var units = scaled.toInt()
        val fraction = scaled - units
        if (abs(fraction - .5) <= .0001) return exact(x)
        if (fraction > .5) units++
        while (places > 0 && units % 10 == 0) {
            units /= 10
            places--
        }
        decimal(units.toLong(), places)
    }

    private fun exact(x: Double) {
        val text = BigDecimal.valueOf(x).round(PRECISION).stripTrailingZeros().toPlainString()
        reserve(text.length)
        for (c in text) put(c)
    }

    /** 无符号的定点数。逆序填入暂存区，整数部分至少一位。 */
    private fun decimal(value: Long, places: Int) {
        var at = digits.size
        var n = value
        var i = 0
        do {
            if (i == places && places > 0) digits[--at] = '.'.code.toByte()
            digits[--at] = (48 + n % 10).toByte()
            n /= 10
            i++
        } while (n > 0 || i <= places)
        digits.copyInto(bytes, length, at)
        length += digits.size - at
    }

    private companion object {
        val PRECISION = MathContext(9, RoundingMode.HALF_UP)
    }
}
