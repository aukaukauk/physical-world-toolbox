package dev.toolbox.feature.datasource

import dev.toolbox.core.source.HistorySpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.math.MathContext
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.random.Random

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
    fun `four significant digits round exactly like the decimal they stand for`() {
        fun check(v: Float) {
            if (v == floor(v) || abs(v) < 1e-4f || abs(v) >= 1e7f) return
            val exact = BigDecimal(v.toString()).round(MathContext(4)).stripTrailingZeros().toPlainString()
            assertEquals("$v", exact.replace('-', SourceFormat.MINUS), DetailFormat.smart(v))
        }
        val random = Random(7)
        repeat(50_000) { check((10.0.pow(random.nextDouble(-4.0, 7.0)) * if (random.nextBoolean()) 1 else -1).toFloat()) }
        // 第五位正好在 5 附近的，最容易往错的一边进
        for (digits in 1_000..9_999 step 13) for (exponent in -8..-1) for (tail in listOf("5", "49999", "50001")) {
            check("$digits${tail}e$exponent".toFloat())
        }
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
    fun `a rate between two numbers does not flicker`() {
        var shown: Float? = null
        val written = listOf(62.6f, 62.4f, 62.5f, 62.6f, 62.3f, 63.4f, 62.4f).map { hz ->
            shown = DetailFormat.steadyRate(hz, shown)
            shown?.let(DetailFormat::rate)
        }
        assertEquals(List(written.size) { "63" }, written)
        // 真的变了照样换
        assertEquals(50f, DetailFormat.steadyRate(49.6f, 63f))
        assertEquals(62f, DetailFormat.steadyRate(62.2f, 63f))
        assertEquals(4.5f, DetailFormat.steadyRate(4.46f, null))
        assertEquals(4.5f, DetailFormat.steadyRate(4.55f, 4.5f))
        assertEquals(4.6f, DetailFormat.steadyRate(4.58f, 4.5f))
        assertNull(DetailFormat.steadyRate(null, 63f))
        assertNull(DetailFormat.steadyRate(0f, 63f))
    }

    @Test
    fun `how long ago follows the span on screen`() {
        fun ago(millis: Long, span: HistorySpan) = DetailFormat.ago(millis, span, "现在", "%1\$s 秒前", "%1\$d 分 %2\$d 秒前")
        assertEquals("现在", ago(20, HistorySpan.TEN_SECONDS))
        assertEquals("3.8 秒前", ago(3_800, HistorySpan.TEN_SECONDS))
        assertEquals("现在", ago(400, HistorySpan.ONE_MINUTE))
        assertEquals("42 秒前", ago(41_600, HistorySpan.ONE_MINUTE))
        assertEquals("1 分 0 秒前", ago(59_900, HistorySpan.TEN_MINUTES))
        assertEquals("3 分 20 秒前", ago(200_000, HistorySpan.TEN_MINUTES))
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
