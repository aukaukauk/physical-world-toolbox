package dev.toolbox.feature.audiocheck

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class WelchAccumulatorTest {

    private val rate = 48_000
    private val sine = FloatArray(2 * rate) { (0.5 * sin(2 * PI * 1_000.0 * it / rate)).toFloat() }

    private fun feed(block: Int): WelchAccumulator {
        val acc = WelchAccumulator(rate)
        var i = 0
        while (i < sine.size) {
            val n = minOf(block, sine.size - i)
            acc.push(sine, i, i + n)
            i += n
        }
        return acc
    }

    @Test
    fun `each row holds the whole power of a 1 kHz sine`() {
        val rows = feed(960).rows
        rows.forEach { row -> assertEquals(0.125, row.sum(), 0.125 * 0.02) }
        assertEquals(ResponseMath.BANDS, rows.first().size)
    }

    @Test
    fun `rows do not depend on how the samples are chunked`() {
        val a = feed(960).rows
        val b = feed(4096).rows
        assertEquals(a.size, b.size)
        a.indices.forEach { assertArrayEquals(a[it], b[it], 0.0) }
    }

    @Test
    fun `one row per hop once the first window is full`() {
        assertEquals((sine.size - 4096) / 1024 + 1, feed(1000).rows.size)
    }
}
