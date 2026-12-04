package dev.toolbox.feature.actimer

import dev.toolbox.feature.reverb.curveSpan
import dev.toolbox.feature.timegrapher.plotHalfRange
import org.junit.Assert.assertEquals
import org.junit.Test

/** 三个页面共用的格式化、坐标范围。 */
class SoundEventFormatTest {

    @Test
    fun `signed values use a real minus sign and no sign for zero`() {
        assertEquals("+4.2", formatSigned(4.2, 1))
        assertEquals("−3.0", formatSigned(-2.96, 1))
        assertEquals("0.0", formatSigned(-0.04, 1))
        assertEquals("0.0", formatSigned(0.0, 1))
        assertEquals("+600", formatSigned(600.2, 0))
        assertEquals("1.284", formatFixed(1.2844, 3))
        assertEquals("−0.50", formatFixed(-0.5, 2))
    }

    @Test
    fun `timegrapher plot range rounds up to 1 2 5 steps`() {
        assertEquals(1.0, plotHalfRange(floatArrayOf(0.2f, -0.3f)), 0.0)
        assertEquals(2.0, plotHalfRange(floatArrayOf(1.2f, -0.3f)), 0.0)
        assertEquals(5.0, plotHalfRange(floatArrayOf(-4.0f)), 0.0)
        assertEquals(20.0, plotHalfRange(floatArrayOf(17.5f, -12f)), 0.0)
        assertEquals(1.0, plotHalfRange(FloatArray(0)), 0.0)
    }

    @Test
    fun `reverb curve axis covers the curve in half seconds`() {
        assertEquals(1.5, curveSpan(null, 0.01), 0.0)
        assertEquals(1.0, curveSpan(FloatArray(30), 0.01), 1e-9)
        assertEquals(1.5, curveSpan(FloatArray(120), 0.01), 1e-9)
        assertEquals(6.0, curveSpan(FloatArray(900), 0.01), 1e-9)
    }
}
