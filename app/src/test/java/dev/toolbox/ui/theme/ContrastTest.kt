package dev.toolbox.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.atan2
import kotlin.math.pow
import kotlin.math.sqrt

/** 主题里定义的文字 / 底色组合都要达到 WCAG AA：正文 ≥ 4.5:1。 */
class ContrastTest {

    private fun channel(c: Float): Double = if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun luminance(c: Color): Double = 0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)

    private fun ratio(a: Color, b: Color): Double {
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun assertText(name: String, fg: Color, bg: Color, min: Double = 4.5) {
        val r = ratio(fg, bg)
        assertTrue("$name: %.2f:1 < $min:1".format(r), r >= min)
    }

    @Test
    fun `category containers carry ink and their secondary text`() {
        val ink = DefaultColors.ink
        DefaultCategoryColors.all.forEachIndexed { i, c ->
            assertText("分类 $i ink", ink, c.container)
            assertText("分类 $i 次要文字", c.onContainerSecondary, c.container)
            // 深色块上的强调色（说明卡项目名、分类页实时读数）
            assertText("分类 $i 在 inkFill 上", c.container, DefaultColors.inkFill)
        }
    }

    @Test
    fun `neutral text pairs`() {
        val c = DefaultColors
        assertText("ink / card", c.ink, c.card)
        assertText("ink / background", c.ink, c.background)
        assertText("ink / track", c.ink, c.track)
        assertText("inkSecondary / card", c.inkSecondary, c.card)
        assertText("inkSecondary / background", c.inkSecondary, c.background)
        assertText("inkSecondary / track", c.inkSecondary, c.track)
        // 深色块：上面的两种文字
        assertText("onInk / inkFill", c.onInk, c.inkFill)
        assertText("onInkSecondary / inkFill", c.onInkSecondary, c.inkFill)
        assertText("onAlert / alert", c.onAlert, c.alert)
        assertText("onViewfinder / viewfinder", c.onViewfinder, c.viewfinder)
        assertText("dimReading / dimBackground", c.dimReading, c.dimBackground)
        assertText("dimHint / dimBackground", c.dimHint, c.dimBackground)
    }

    @Test
    fun `high contrast text reaches 7 and graphics reach 3`() {
        val c = HighContrastColors
        assertText("ink / card", c.ink, c.card, 7.0)
        assertText("ink / track", c.ink, c.track, 7.0)
        assertText("inkSecondary / card", c.inkSecondary, c.card, 7.0)
        assertText("inkSecondary / background", c.inkSecondary, c.background, 7.0)
        assertText("inkSecondary / track", c.inkSecondary, c.track, 7.0)
        assertText("onInk / inkFill", c.onInk, c.inkFill, 7.0)
        assertText("onInkSecondary / inkFill", c.onInkSecondary, c.inkFill, 7.0)
        assertText("onAlert / alert", c.onAlert, c.alert, 7.0)
        assertText("onViewfinder / viewfinder", c.onViewfinder, c.viewfinder, 7.0)
        assertText("dimReading / dimBackground", c.dimReading, c.dimBackground, 7.0)
        assertText("dimHint / dimBackground", c.dimHint, c.dimBackground, 7.0)
        // 图形
        assertText("switchOff / card", c.switchOff, c.card, 3.0)
        assertText("barInactive / card", c.barInactive, c.card, 3.0)
        assertText("referenceBand / track", c.referenceBand, c.track, 3.0)
        assertText("trackOnInk / inkFill", c.trackOnInk, c.inkFill, 3.0)
        listOf(c.seriesX, c.seriesY, c.seriesZ).forEach { assertText("曲线", it, c.card, 4.5) }
        DefaultCategoryColors.all.forEachIndexed { i, category ->
            assertText("分类 $i ink", c.ink, category.container, 7.0)
            assertText("分类 $i 次要文字", category.onContainerSecondary, category.container, 7.0)
            assertText("分类 $i 参考线", c.guide.compositeOver(category.container), category.container, 3.0)
            assertText("分类 $i 刻度底轨", c.scaleTrack.compositeOver(category.container), category.container, 3.0)
            assertText("分类 $i 在 inkFill 上", category.container, c.inkFill)
        }
    }

    @Test
    fun `chart series lines stand out on white`() {
        val c = DefaultColors
        // 图形要求 ≥ 3:1；这三种线实际都 ≥ 4.5
        listOf(c.seriesX, c.seriesY, c.seriesZ).forEach { assertText("曲线", it, c.card, min = 3.0) }
    }

    @Test
    fun `axis lines differ by color alone`() {
        val c = DefaultColors
        // 三条分量线都是实线、一样粗，X、Y、Z 之间和它们与合成值的 ink 之间只靠颜色区分（实际都 ≥ 0.25）
        val lines = listOf("X" to c.seriesX, "Y" to c.seriesY, "Z" to c.seriesZ, "ink" to c.ink)
        for (i in lines.indices) {
            for (j in i + 1 until lines.size) {
                val d = okLabDistance(lines[i].second, lines[j].second)
                assertTrue("${lines[i].first} / ${lines[j].first}: OKLab 色差 %.3f < 0.15".format(d), d >= 0.15)
            }
        }
    }

    @Test
    fun `z axis line is green`() {
        val hue = okLabHue(DefaultColors.seriesZ)
        assertTrue("seriesZ 的 OKLCH 色相 %.0f° 不在绿色范围".format(hue), hue in 130.0..170.0)
    }

    /** sRGB 转 OKLab（Ottosson 2020），返回 L、a、b。 */
    private fun okLab(c: Color): DoubleArray {
        val r = channel(c.red)
        val g = channel(c.green)
        val b = channel(c.blue)
        val l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return doubleArrayOf(
            0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
        )
    }

    private fun okLabDistance(a: Color, b: Color): Double {
        val p = okLab(a)
        val q = okLab(b)
        return sqrt((p[0] - q[0]).pow(2) + (p[1] - q[1]).pow(2) + (p[2] - q[2]).pow(2))
    }

    /** OKLCH 色相，0–360°。 */
    private fun okLabHue(c: Color): Double {
        val (_, a, b) = okLab(c)
        return (Math.toDegrees(atan2(b, a)) + 360.0) % 360.0
    }
}
