package dev.toolbox.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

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
    fun `chart series lines stand out on white`() {
        val c = DefaultColors
        // 图形要求 ≥ 3:1；这三种线实际都 ≥ 4.5
        listOf(c.seriesX, c.seriesY, c.seriesZ).forEach { assertText("曲线", it, c.card, min = 3.0) }
    }
}
