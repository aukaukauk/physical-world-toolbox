package dev.toolbox.feature.datasource

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DetailFormatTest {

    @Test
    fun `fixed decimals follow the design and use the real minus sign`() {
        assertEquals("1013.25", DetailFormat.value(1013.25f, NumberStyle(2)))
        assertEquals("−40.0", DetailFormat.value(-40f, NumberStyle(1)))
        assertEquals("0.00", DetailFormat.value(-0.001f, NumberStyle(2)))
        assertEquals("0.707", DetailFormat.value(0.7071f, NumberStyle(3)))
    }

    @Test
    fun `light keeps an extra decimal below ten`() {
        val light = NumberStyle(0, extraDecimalBelowTen = true)
        assertEquals("318", DetailFormat.value(318.4f, light))
        assertEquals("4.5", DetailFormat.value(4.46f, light))
        assertEquals("1234", DetailFormat.value(1234f, light))
    }

    @Test
    fun `non finite values have no text`() {
        assertNull(DetailFormat.value(Float.NaN, NumberStyle(2)))
        assertNull(DetailFormat.signed(Float.POSITIVE_INFINITY, NumberStyle(2)))
        assertNull(DetailFormat.smart(Float.NEGATIVE_INFINITY))
    }

    @Test
    fun `axis values carry a sign except zero`() {
        val style = NumberStyle(2)
        assertEquals("+0.21", DetailFormat.signed(0.21f, style))
        assertEquals("−9.80", DetailFormat.signed(-9.8f, style))
        assertEquals("0.00", DetailFormat.signed(-0.001f, style))
        assertEquals("0.00", DetailFormat.signed(0f, style))
    }

    @Test
    fun `smart format shows integers plainly and keeps four significant digits`() {
        assertEquals("0", DetailFormat.smart(0f))
        assertEquals("5", DetailFormat.smart(5f))
        assertEquals("−3", DetailFormat.smart(-3f))
        assertEquals("1234567", DetailFormat.smart(1_234_567f))
        assertEquals("9.807", DetailFormat.smart(9.80665f))
        assertEquals("0.0123", DetailFormat.smart(0.0123f))
        assertEquals("−2.5", DetailFormat.smart(-2.5f))
        assertEquals("1235", DetailFormat.smart(1234.56f))
    }

    @Test
    fun `smart format switches to exponent for very large and very small values`() {
        assertEquals("1.23e−5", DetailFormat.smart(1.234e-5f))
        assertEquals("−4.50e8", DetailFormat.smart(-4.5e8f))
        assertEquals("1.00e10", DetailFormat.smart(9.999e9f))
    }

    @Test
    fun `sample rate is whole above ten hertz`() {
        assertEquals("50", DetailFormat.rate(49.6f))
        assertEquals("4.5", DetailFormat.rate(4.46f))
        assertNull(DetailFormat.rate(0f))
        assertNull(DetailFormat.rate(Float.NaN))
    }

    @Test
    fun `axis ends drop trailing zeros`() {
        assertEquals("−4", DetailFormat.axisEnd(-4f))
        assertEquals("12", DetailFormat.axisEnd(12f))
        assertEquals("1012.5", DetailFormat.axisEnd(1012.5f))
        assertEquals("0", DetailFormat.axisEnd(-0.0001f))
        assertEquals("0.25", DetailFormat.axisEnd(0.25f))
        assertEquals("100000", DetailFormat.axisEnd(100_000f))
    }
}
