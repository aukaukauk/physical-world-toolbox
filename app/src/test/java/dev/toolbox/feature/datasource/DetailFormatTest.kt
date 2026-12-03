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
    fun `axis ends share decimals that fit the span`() {
        assertEquals("−4" to "12", DetailFormat.axisEnds(-4f, 12f))
        assertEquals("1012.5" to "1014", DetailFormat.axisEnds(1012.5f, 1014f))
        assertEquals("1004" to "1006", DetailFormat.axisEnds(1004f, 1006f))
        assertEquals("−0.1" to "0", DetailFormat.axisEnds(-0.1f, 0f))
        assertEquals("−0.03" to "0.03", DetailFormat.axisEnds(-0.03f, 0.03f))
        assertEquals("−0.0005" to "0.0005", DetailFormat.axisEnds(-0.0005f, 0.0005f))
        // 浮点误差留下的 −0.0001 不写成「−0」
        assertEquals("0" to "10", DetailFormat.axisEnds(-0.0001f, 10f))
        assertEquals("0" to "100000", DetailFormat.axisEnds(0f, 100_000f))
    }

    @Test
    fun `only the plain degree sign hugs the number`() {
        assertEquals(true, DetailFormat.unitHugsNumber("°"))
        assertEquals(false, DetailFormat.unitHugsNumber("°C"))
        assertEquals(false, DetailFormat.unitHugsNumber("m/s²"))
    }

    @Test
    fun `huge and tiny values never expand into dozens of digits`() {
        // 模拟器的环境温度传感器一直报 −1e30
        assertEquals("−1.00e30", DetailFormat.value(-1e30f, NumberStyle(1)))
        assertEquals("−1.00e30", DetailFormat.signed(-1e30f, NumberStyle(2)))
        assertEquals("+2.50e7", DetailFormat.signed(2.5e7f, NumberStyle(0)))
        assertEquals("9999999", DetailFormat.value(9_999_999f, NumberStyle(0)))
        assertEquals("−1.05e30" to "−9.50e29", DetailFormat.axisEnds(-1.05e30f, -9.5e29f))
        assertEquals("1.00e−6" to "3.00e−6", DetailFormat.axisEnds(1e-6f, 3e-6f))
    }

    @Test
    fun `hardware numbers stay plain unless they are extreme`() {
        assertEquals("39.23", DetailFormat.hardware(39.2266f))
        assertEquals("0.0001", DetailFormat.hardware(1e-4f))
        assertEquals("40000", DetailFormat.hardware(40_000f))
        // 模拟器旋转矢量的分辨率：「0.0000000596」在大字号下会从数字中间折行
        assertEquals("5.96e−8", DetailFormat.hardware(5.96046e-8f))
        // 计步器量程照常写全，异常大的才用指数写法
        assertEquals("1000000000", DetailFormat.hardware(1e9f))
        assertEquals("1.00e30", DetailFormat.hardware(1e30f))
    }
}
