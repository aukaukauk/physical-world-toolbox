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
        assertEquals("94 141 181", ColorPickMath.rgbText(c))
        val hsl = ColorMath.rgbToHsl(c)
        assertEquals("208° 37%", ColorPickMath.hueSaturationText(hsl))
        assertEquals("54%", ColorPickMath.percentText(hsl.l))
        assertEquals("100%", ColorPickMath.percentText(ColorMath.relativeLuminance(Rgb(255, 255, 255))))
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
    fun uiStateDerivesReadings() {
        val s = ColorPickUiState(color = Rgb(255, 255, 255), luma = 250.0)
        assertEquals("白色", names[s.nameIndex!!])
        assertEquals(1.0, s.luminance!!, 1e-9)
        assertEquals(SampleExposure.BRIGHT, s.exposure)
        assertNull(ColorPickUiState().hsl)
    }
}
