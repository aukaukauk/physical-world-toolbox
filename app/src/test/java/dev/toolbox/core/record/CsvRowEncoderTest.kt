package dev.toolbox.core.record

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.pow
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class CsvRowEncoderTest {
    private val encoder = CsvRowEncoder(3)
    private val precision = MathContext(9, RoundingMode.HALF_UP)

    private fun checkRow(time: Long, values: DoubleArray) {
        val expected = buildString {
            append(BigDecimal.valueOf(time, 9).setScale(6, RoundingMode.HALF_UP).toPlainString())
            for (value in values) {
                append(',')
                if (value.isFinite()) append(BigDecimal.valueOf(value).round(precision).stripTrailingZeros().toPlainString())
            }
            append("\r\n")
        }.toByteArray()
        val length = encoder.encode(time, values)
        assertArrayEquals(expected, encoder.bytes.copyOf(length))
    }

    @Test fun allTimestampsAndUnusualNumbersMatchTheDecimalReference() {
        val values = doubleArrayOf(
            +0.0, -0.0, Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY,
            1.0, -100.0, 999999999.5, 1e9, 1e-7, -1e-8, Double.MAX_VALUE, -Double.MIN_VALUE,
        )
        for (t in listOf(0, 499, 500, -500, 999999499, 999999500, Long.MAX_VALUE, Long.MIN_VALUE)) {
            checkRow(t, values)
            checkRow(t, doubleArrayOf())
        }
    }

    @Test fun roundingTiesAdjacentNumbersAndChangesOfMagnitudeMatch() {
        val random = Random(234)
        for (d in -9..11) {
            val scale = 10.0.pow(d)
            val edge = doubleArrayOf(scale, Math.nextDown(scale), Math.nextUp(scale))
            checkRow(1000, edge)
            repeat(60) {
                val value = (random.nextInt(100_000_000, 1_000_000_000) + 0.5) * scale / 1e8
                checkRow(random.nextLong(), doubleArrayOf(value, Math.nextDown(value), Math.nextUp(value), -value))
            }
        }
    }

    @Test fun changingWidthsAndFloatInputsDoNotReusePreviousText() {
        val random = Random(9375)
        repeat(2_000) {
            val scale = 10.0.pow(random.nextInt(-8, 12))
            val values = DoubleArray(random.nextInt(1, 24)) { (random.nextFloat() - .5f) * scale }
            checkRow(random.nextLong(), values)
        }
    }
}
