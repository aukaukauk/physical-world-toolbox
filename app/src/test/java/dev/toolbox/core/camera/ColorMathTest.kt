package dev.toolbox.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class ColorMathTest {

    @Test
    fun yuvNeutralIsGray() {
        assertEquals(Rgb(128, 128, 128), ColorMath.yuvToRgb(128.0, 128.0, 128.0))
        assertEquals(Rgb(0, 0, 0), ColorMath.yuvToRgb(0.0, 128.0, 128.0))
        assertEquals(Rgb(255, 255, 255), ColorMath.yuvToRgb(255.0, 128.0, 128.0))
    }

    @Test
    fun yuvPrimariesRoundTrip() {
        // JFIF 正向：Y = .299R + .587G + .114B，Cb = 128 − .168736R − .331264G + .5B，Cr = 128 + .5R − .418688G − .081312B
        fun forward(c: Rgb): Triple<Double, Double, Double> = Triple(
            0.299 * c.r + 0.587 * c.g + 0.114 * c.b,
            128 - 0.168736 * c.r - 0.331264 * c.g + 0.5 * c.b,
            128 + 0.5 * c.r - 0.418688 * c.g - 0.081312 * c.b,
        )
        listOf(Rgb(255, 0, 0), Rgb(0, 255, 0), Rgb(0, 0, 255), Rgb(94, 107, 140), Rgb(250, 200, 10)).forEach { c ->
            val (y, u, v) = forward(c)
            assertEquals(c, ColorMath.yuvToRgb(y, u, v))
        }
    }

    @Test
    fun yuvOutOfGamutIsClamped() {
        val c = ColorMath.yuvToRgb(250.0, 128.0, 255.0)
        assertEquals(255, c.r)
    }

    @Test
    fun fullAndShortHexHaveTheSameRules() {
        for (code in 0..0xFFF) {
            val digits = code.toString(16).padStart(3, '0')
            val repeated = digits.map { "$it$it" }.joinToString("")
            val rgb = requireNotNull(ColorMath.parseHex("#$digits"))
            assertEquals(repeated.uppercase(), rgb.hex.drop(1))
            assertEquals(rgb, ColorMath.parseHex("　$repeated  "))
        }
        assertEquals(Rgb(0xBB, 0xCC, 0x44), ColorMath.parseHex("#Ｂｃ４"))
        for (bad in listOf("##012345", "# 012345", "00000X", "‐1a", "0x1234", "00000000")) {
            assertNull(bad, ColorMath.parseHex(bad))
        }
    }

    @Test
    fun hexFormatAndParse() {
        assertEquals("#5E6B8C", Rgb(94, 107, 140).hex)
        assertEquals(Rgb(94, 107, 140), ColorMath.parseHex("#5e6b8c"))
        assertEquals(Rgb(94, 107, 140), ColorMath.parseHex("  5E6B8C "))
        assertEquals(Rgb(255, 0, 170), ColorMath.parseHex("#F0A"))
        assertNull(ColorMath.parseHex("#12345"))
        assertNull(ColorMath.parseHex("#GG0000"))
        assertNull(ColorMath.parseHex(""))
    }

    @Test
    fun hslKnownValues() {
        val red = ColorMath.rgbToHsl(Rgb(255, 0, 0))
        assertEquals(0.0, red.h, 1e-9)
        assertEquals(1.0, red.s, 1e-9)
        assertEquals(0.5, red.l, 1e-9)
        val gray = ColorMath.rgbToHsl(Rgb(128, 128, 128))
        assertEquals(0.0, gray.s, 1e-9)
        val c = ColorMath.rgbToHsl(Rgb(94, 107, 140))
        assertEquals(223.0, c.h, 0.5)
        assertEquals(0.197, c.s, 0.002)
        assertEquals(0.459, c.l, 0.002)
    }

    @Test
    fun hslRoundTripsEvery8BitColorSample() {
        val rnd = Random(7)
        repeat(5_000) {
            val c = Rgb(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256))
            assertEquals(c, ColorMath.hslToRgb(ColorMath.rgbToHsl(c)))
        }
    }

    @Test
    fun luminanceAndContrast() {
        assertEquals(1.0, ColorMath.relativeLuminance(Rgb(255, 255, 255)), 1e-9)
        assertEquals(0.0, ColorMath.relativeLuminance(Rgb(0, 0, 0)), 1e-9)
        assertEquals(0.2126, ColorMath.relativeLuminance(Rgb(255, 0, 0)), 1e-6)
        assertEquals(21.0, ColorMath.contrastRatio(1.0, 0.0), 1e-9)
        assertEquals(21.0, ColorMath.contrastRatio(0.0, 1.0), 1e-9)
    }

    @Test
    fun srgbTransferRoundTrip() {
        for (i in 0..255) {
            val e = i / 255.0
            assertEquals(e, ColorMath.linearToSrgb(ColorMath.srgbToLinear(e)), 1e-12)
        }
    }

    @Test
    fun labOfWhiteAndBlack() {
        val white = ColorMath.rgbToLab(Rgb(255, 255, 255))
        assertEquals(100.0, white.l, 0.01)
        assertEquals(0.0, white.a, 0.01)
        assertEquals(0.0, white.b, 0.01)
        val black = ColorMath.rgbToLab(Rgb(0, 0, 0))
        assertEquals(0.0, black.l, 1e-9)
        // sRGB 红：L 53.24、a 80.09、b 67.20
        val red = ColorMath.rgbToLab(Rgb(255, 0, 0))
        assertEquals(53.24, red.l, 0.02)
        assertEquals(80.09, red.a, 0.05)
        assertEquals(67.20, red.b, 0.05)
    }

    /** Sharma、Wu、Dalal（2005）论文附带的测试数据，覆盖色相跨 0°/360° 和均值色相的分支。 */
    @Test
    fun deltaE2000MatchesSharmaReferenceData() {
        data class Case(val p: Lab, val q: Lab, val expected: Double)
        val cases = listOf(
            Case(Lab(50.0, 2.6772, -79.7751), Lab(50.0, 0.0, -82.7485), 2.0425),
            Case(Lab(50.0, 3.1571, -77.2803), Lab(50.0, 0.0, -82.7485), 2.8615),
            Case(Lab(50.0, 2.8361, -74.0200), Lab(50.0, 0.0, -82.7485), 3.4412),
            Case(Lab(50.0, 0.0, 0.0), Lab(50.0, -1.0, 2.0), 2.3669),
            Case(Lab(50.0, -1.0, 2.0), Lab(50.0, 0.0, 0.0), 2.3669),
            Case(Lab(50.0, 2.49, -0.001), Lab(50.0, -2.49, 0.0009), 7.1792),
            Case(Lab(50.0, 2.49, -0.001), Lab(50.0, -2.49, 0.0011), 7.2195),
            Case(Lab(50.0, -0.001, 2.49), Lab(50.0, 0.0009, -2.49), 4.8045),
            Case(Lab(50.0, -0.001, 2.49), Lab(50.0, 0.0011, -2.49), 4.7461),
            Case(Lab(50.0, 2.5, 0.0), Lab(50.0, 0.0, -2.5), 4.3065),
            Case(Lab(50.0, 2.5, 0.0), Lab(73.0, 25.0, -18.0), 27.1492),
            Case(Lab(50.0, 2.5, 0.0), Lab(61.0, -5.0, 29.0), 22.8977),
        )
        cases.forEach { c ->
            assertEquals("${c.p} vs ${c.q}", c.expected, ColorMath.deltaE2000(c.p, c.q), 1e-4)
        }
        assertEquals(0.0, ColorMath.deltaE2000(Lab(40.0, 10.0, -5.0), Lab(40.0, 10.0, -5.0)), 1e-12)
    }
}
