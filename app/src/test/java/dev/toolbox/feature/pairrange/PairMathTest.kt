package dev.toolbox.feature.pairrange

import dev.toolbox.feature.sonar.SonarMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PairMathTest {

    private val speed20 = SonarMath.speedOfSound(20.0)

    @Test
    fun `x of 11_647 microseconds at 20 degrees is two metres`() {
        val d = PairMath.distance(listOf(0.011647, 0.011647, 0.011647), null, speed20)
        assertNotNull(d)
        assertEquals(2.000, d!!, 0.001)
    }

    @Test
    fun `distance uses the median of recent measurements`() {
        val d = PairMath.distance(listOf(0.011647, 0.5, 0.011647, -0.002, 0.011647), null, speed20)
        assertEquals(2.000, d!!, 0.001)
    }

    @Test
    fun `zero point is subtracted before converting`() {
        val d = PairMath.distance(listOf(0.0121, 0.0121, 0.0121), 0.0005, speed20)
        assertEquals(speed20 / 2 * 0.0116, d!!, 1e-9)
    }

    @Test
    fun `fewer than three measurements give no distance and no spread`() {
        assertNull(PairMath.distance(emptyList(), null, speed20))
        assertNull(PairMath.distance(listOf(0.01, 0.01), null, speed20))
        assertNull(PairMath.spread(listOf(0.01, 0.01), speed20))
        assertNull(PairMath.shownMedian(listOf(0.01, 0.01)))
    }

    @Test
    fun `spread is half the range converted to distance`() {
        val s = PairMath.spread(listOf(0.0100, 0.0102, 0.0101), speed20)
        assertEquals(speed20 / 2 * 0.0002 / 2, s!!, 1e-12)
        assertEquals("1.7", PairMath.formatSpread(s))
    }

    @Test
    fun `range window accepts about minus half a metre to 25 metres`() {
        assertTrue(PairMath.inRange(0.0))
        assertTrue(PairMath.inRange(-0.003))
        assertTrue(PairMath.inRange(0.150))
        assertFalse(PairMath.inRange(-0.0031))
        assertFalse(PairMath.inRange(0.151))
    }

    @Test
    fun `distance format uses two decimals and a real minus sign`() {
        assertEquals("2.37", PairMath.formatDistance(2.3712))
        assertEquals("−0.02", PairMath.formatDistance(-0.0213))
        assertEquals("0.00", PairMath.formatDistance(-0.001))
        assertEquals("0.00", PairMath.formatDistance(0.0))
        assertNull(PairMath.formatDistance(null))
        assertNull(PairMath.formatDistance(Double.NaN))
    }

    @Test
    fun `reply error is shown in signed microseconds`() {
        assertEquals("+10", PairMath.formatReplyError(10.2e-6))
        assertEquals("−4", PairMath.formatReplyError(-4.4e-6))
        assertEquals("0", PairMath.formatReplyError(0.3e-6))
        assertEquals("+5000", PairMath.formatReplyError(0.005))
        assertNull(PairMath.formatReplyError(null))
    }

    @Test
    fun `snr is rounded and signed`() {
        assertEquals("18", PairMath.formatSnr(18.4))
        assertEquals("−3", PairMath.formatSnr(-2.6))
        assertNull(PairMath.formatSnr(null))
    }

    @Test
    fun `chirp is twenty milliseconds at the sonar amplitude`() {
        val c = PairMath.chirp(48_000)
        assertEquals(960, c.size)
        assertTrue(c.maxOf { kotlin.math.abs(it) } <= SonarMath.CHIRP_AMPLITUDE.toFloat())
        assertEquals(882, PairMath.chirp(44_100).size)
    }

    @Test
    fun `units in the text stay with their numbers`() {
        val xml = File("src/main/res/values/strings_pairrange.xml").readText()
            .replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), "")
        // 句子里的数和单位之间用不换行空格，写成转义；单位在资源里，不由代码拼
        val loose = Regex("""(%\d\$[sd]|\d)[ \t](m/s|m|cm|dB|µs|ms|s|°C|kHz|Hz)(?![A-Za-z])""").findAll(xml).map { it.value }.toList()
        assertEquals(emptyList<String>(), loose)
        assertFalse("不写看不见的字面不换行空格", xml.contains('\u00A0'))
        assertTrue("气温说明里的声速带单位", xml.contains("""（现在 %1${'$'}d\u00A0m/\u2060s）"""))
    }
}
