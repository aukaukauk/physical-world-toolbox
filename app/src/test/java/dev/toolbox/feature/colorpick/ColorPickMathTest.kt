package dev.toolbox.feature.colorpick

import dev.toolbox.core.camera.ColorMath
import dev.toolbox.core.camera.Rgb
import dev.toolbox.core.camera.YuvMean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ColorPickMathTest {

    @Test
    fun colorNamesMatchAFullScan() {
        val refs = ColorNames.COLORS.map(ColorMath::rgbToLab)
        for (r in 0..255 step 17) for (g in 0..255 step 17) for (b in 0..255 step 17) {
            val sample = Rgb(r, g, b)
            val lab = ColorMath.rgbToLab(sample)
            val expected = refs.indices.minBy { ColorMath.deltaE2000(lab, refs[it]) }
            assertEquals(sample.toString(), expected, ColorNames.nearestIndex(sample))
        }
    }

    private val names: List<String> by lazy {
        // 单元测试的工作目录是 app 模块
        val xml = File("src/main/res/values/strings_colorpick.xml").readText()
        val array = Regex("""<string-array name="colorpick_names">(.*?)</string-array>""", RegexOption.DOT_MATCHES_ALL)
            .find(xml)!!.groupValues[1]
        Regex("""<item>(.*?)</item>""").findAll(array).map { it.groupValues[1] }.toList()
    }

    private fun nameOf(c: Rgb) = names[ColorNames.nearestIndex(c)]

    @Test
    fun nameTableMatchesResources() {
        assertEquals(ColorNames.COLORS.size, names.size)
        assertTrue("色名要有几十个", names.size >= 40)
        assertEquals(names.size, names.toSet().size)
    }

    @Test
    fun representativeColorsMapToThemselves() {
        ColorNames.COLORS.forEachIndexed { i, c -> assertEquals(names[i], nameOf(c)) }
    }

    @Test
    fun everydayColorsGetSensibleNames() {
        assertEquals("红色", nameOf(Rgb(230, 20, 30)))
        assertEquals("黑色", nameOf(Rgb(0, 0, 0)))
        assertEquals("白色", nameOf(Rgb(255, 255, 255)))
        assertEquals("灰色", nameOf(Rgb(125, 125, 125)))
        assertEquals("黄色", nameOf(Rgb(255, 215, 0)))
        assertEquals("天蓝", nameOf(Rgb(135, 195, 235)))
        assertEquals("橙色", nameOf(Rgb(255, 140, 0)))
        assertTrue(nameOf(Rgb(0, 128, 0)) in setOf("绿色", "深绿"))
        // 模拟器虚拟场景里木地板的颜色：低饱和的褐色不该叫成橄榄色
        assertEquals("灰褐", nameOf(Rgb(129, 114, 88)))
    }

    @Test
    fun smoothingConvergesToNewValue() {
        var m: YuvMean = ColorPickMath.smooth(null, YuvMean(100.0, 128.0, 128.0, 10))
        assertEquals(100.0, m.y, 1e-9)
        repeat(20) { m = ColorPickMath.smooth(m, YuvMean(200.0, 100.0, 150.0, 10)) }
        assertEquals(200.0, m.y, 0.1)
        assertEquals(100.0, m.u, 0.1)
        assertEquals(150.0, m.v, 0.1)
        // 一帧只走 35%
        val one = ColorPickMath.smooth(YuvMean(0.0, 128.0, 128.0, 1), YuvMean(100.0, 128.0, 128.0, 1))
        assertEquals(35.0, one.y, 1e-9)
    }

    @Test
    fun exposureHints() {
        assertEquals(SampleExposure.DARK, ColorPickMath.exposure(10.0))
        assertEquals(SampleExposure.OK, ColorPickMath.exposure(128.0))
        assertEquals(SampleExposure.BRIGHT, ColorPickMath.exposure(250.0))
        assertEquals(SampleExposure.OK, ColorPickMath.exposure(null))
    }

    @Test
    fun formatsValues() {
        val c = Rgb(0x5E, 0x8D, 0xB5)
        assertEquals(listOf("94", "141", "181"), ColorPickMath.rgbParts(c))
        val hsl = ColorMath.rgbToHsl(c)
        assertEquals(listOf("208", "37", "54"), ColorPickMath.hslParts(hsl))
        assertEquals("54%", ColorPickMath.percentText(hsl.l))
        // 两张卡每列都不超过三位数（列宽按「888」算）
        assertEquals(listOf("255", "255", "255"), ColorPickMath.rgbParts(Rgb(255, 255, 255)))
        assertEquals(listOf("0", "100", "50"), ColorPickMath.hslParts(ColorMath.rgbToHsl(Rgb(255, 0, 2))))
        assertEquals("100%", ColorPickMath.percentText(ColorMath.relativeLuminance(Rgb(255, 255, 255))))
    }

    @Test
    fun copiesInTheFormatThatWasTapped() {
        // 真机截图里的那个蓝色
        val c = Rgb(8, 118, 233)
        assertEquals("#0876E9", ColorPickMath.copyText(c, ColorFormat.HEX))
        assertEquals("rgb(8, 118, 233)", ColorPickMath.copyText(c, ColorFormat.RGB))
        // 色相 210.67° 进到 211，饱和度 93.4% 舍到 93，明度 47.3% 舍到 47
        assertEquals("hsl(211, 93%, 47%)", ColorPickMath.copyText(c, ColorFormat.HSL))
    }

    @Test
    fun copyFormatsAtTheEdges() {
        val black = Rgb(0, 0, 0)
        assertEquals("#000000", ColorPickMath.copyText(black, ColorFormat.HEX))
        assertEquals("rgb(0, 0, 0)", ColorPickMath.copyText(black, ColorFormat.RGB))
        assertEquals("hsl(0, 0%, 0%)", ColorPickMath.copyText(black, ColorFormat.HSL))
        val white = Rgb(255, 255, 255)
        assertEquals("#FFFFFF", ColorPickMath.copyText(white, ColorFormat.HEX))
        assertEquals("rgb(255, 255, 255)", ColorPickMath.copyText(white, ColorFormat.RGB))
        assertEquals("hsl(0, 0%, 100%)", ColorPickMath.copyText(white, ColorFormat.HSL))
        // 灰色没有色相：写 0；明度 128 / 255 = 50.2% 取整到 50%
        assertEquals("hsl(0, 0%, 50%)", ColorPickMath.copyText(Rgb(128, 128, 128), ColorFormat.HSL))
        assertEquals("hsl(0, 100%, 50%)", ColorPickMath.copyText(Rgb(255, 0, 0), ColorFormat.HSL))
        assertEquals("hsl(120, 100%, 50%)", ColorPickMath.copyText(Rgb(0, 255, 0), ColorFormat.HSL))
        assertEquals("hsl(240, 100%, 50%)", ColorPickMath.copyText(Rgb(0, 0, 255), ColorFormat.HSL))
        // 色相 359.53° 取整是 360°，和 0° 是同一个色相，写成 0（CSS 两种都认，0 是规范写法）
        assertEquals("hsl(0, 100%, 50%)", ColorPickMath.copyText(Rgb(255, 0, 2), ColorFormat.HSL))
        // 极暗的颜色明度不到 0.5% 时写 0%，但色相、饱和度照常
        assertEquals("hsl(240, 100%, 0%)", ColorPickMath.copyText(Rgb(0, 0, 1), ColorFormat.HSL))
    }

    @Test
    fun copiedHslMatchesWhatTheCardsShow() {
        // 复制的数和 RGB、HSL 两张卡上显示的逐个一致
        for (r in 0..255 step 17) for (g in 0..255 step 17) for (b in 0..255 step 17) {
            val c = Rgb(r, g, b)
            val hsl = ColorMath.rgbToHsl(c)
            val (h, s, l) = ColorPickMath.hslParts(hsl)
            assertEquals("hsl($h, $s%, $l%)", ColorPickMath.copyText(c, ColorFormat.HSL))
            assertEquals("rgb(${ColorPickMath.rgbParts(c).joinToString(", ")})", ColorPickMath.copyText(c, ColorFormat.RGB))
        }
    }

    @Test
    fun historyKeepsNewestEightWithoutRepeats() {
        var h = emptyList<Rgb>()
        repeat(10) { h = ColorPickMath.pushHistory(h, Rgb(it, it, it)) }
        assertEquals(8, h.size)
        assertEquals(Rgb(9, 9, 9), h.first())
        assertEquals(Rgb(2, 2, 2), h.last())
        assertEquals(h, ColorPickMath.pushHistory(h, Rgb(9, 9, 9)))
    }

    @Test
    fun historyRoundTripsThroughStorage() {
        val h = listOf(Rgb(0x5E, 0x8D, 0xB5), Rgb(0, 0, 0), Rgb(255, 255, 255))
        assertEquals("5E8DB5,000000,FFFFFF", ColorPickMath.encodeHistory(h))
        assertEquals(h, ColorPickMath.decodeHistory(ColorPickMath.encodeHistory(h)))
        assertEquals("", ColorPickMath.encodeHistory(emptyList()))
        assertEquals(emptyList<Rgb>(), ColorPickMath.decodeHistory(""))
        assertEquals(emptyList<Rgb>(), ColorPickMath.decodeHistory(null))
    }

    @Test
    fun brokenStoredHistoryIsSkippedNotFatal() {
        // 看不懂的项（长度不对、不是十六进制、带正负号）跳过，其余照读；小写也认
        assertEquals(
            listOf(Rgb(0x5E, 0x8D, 0xB5), Rgb(0xC9, 0xA4, 0x6B)),
            ColorPickMath.decodeHistory("5E8DB5,12345,GGGGGG,-12345,+12345, c9a46b ,,1234567"),
        )
        // 多于 8 个只留前 8 个
        val many = (0 until 12).joinToString(",") { it.toString(16).padStart(6, '0') }
        assertEquals(8, ColorPickMath.decodeHistory(many).size)
    }

    @Test
    fun uiStateDerivesReadings() {
        val s = ColorPickUiState(color = Rgb(255, 255, 255), luma = 250.0)
        assertEquals("白色", names[s.nameIndex!!])
        assertEquals(1.0, s.luminance!!, 1e-9)
        assertEquals(SampleExposure.BRIGHT, s.exposure)
        assertNull(ColorPickUiState().hsl)
    }
}
