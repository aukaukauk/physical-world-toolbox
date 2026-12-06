package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OptionFadeTest {

    private val ramp = 24f

    @Test
    fun `content that fits draws no fade on either side`() {
        assertEquals(0f to 0f, OptionFade.alphas(0, 0, ramp))
        assertEquals(0f to 0f, OptionFade.alphas(5, 0, ramp))
    }

    @Test
    fun `at the start only the far end fades`() {
        assertEquals(0f to 1f, OptionFade.alphas(0, 300, ramp))
    }

    @Test
    fun `the near end eases in over the ramp`() {
        val (start, end) = OptionFade.alphas(12, 300, ramp)
        assertEquals(0.5f, start, 1e-6f)
        assertEquals(1f, end, 0f)
        assertEquals(1f, OptionFade.alphas(24, 300, ramp).first, 0f)
    }

    @Test
    fun `at the end the far edge disappears`() {
        assertEquals(1f to 0f, OptionFade.alphas(300, 300, ramp))
        // 离末尾还差四分之一个过渡距离
        assertEquals(0.25f, OptionFade.alphas(294, 300, ramp).second, 1e-6f)
    }

    @Test
    fun `a short overflow never reaches full strength`() {
        // 只多出 6 px：两边都不到满浓度，在两头各自消失
        val (start, end) = OptionFade.alphas(0, 6, ramp)
        assertEquals(0f, start, 0f)
        assertEquals(0.25f, end, 1e-6f)
    }

    @Test
    fun `positions past either end are clamped`() {
        assertEquals(OptionFade.alphas(0, 300, ramp), OptionFade.alphas(-40, 300, ramp))
        assertEquals(OptionFade.alphas(300, 300, ramp), OptionFade.alphas(340, 300, ramp))
    }

    @Test
    fun `each edge can be read on its own`() {
        // 绘制时两边分开取，不经过 Pair
        assertEquals(0f, OptionFade.startAlpha(5, 0, ramp), 0f)
        assertEquals(0f, OptionFade.endAlpha(5, 0, ramp), 0f)
        assertEquals(0f, OptionFade.startAlpha(-40, 300, ramp), 0f)
        assertEquals(0.5f, OptionFade.startAlpha(12, 300, ramp), 1e-6f)
        assertEquals(1f, OptionFade.endAlpha(12, 300, ramp), 0f)
        assertEquals(0.25f, OptionFade.endAlpha(294, 300, ramp), 1e-6f)
        assertEquals(0f, OptionFade.endAlpha(340, 300, ramp), 0f)
        assertEquals(0.25f, OptionFade.endAlpha(0, 6, ramp), 1e-6f)
        // 和成对取的结果一样
        for (max in listOf(-5, 0, 6, 300)) for (value in -40..340 step 7) {
            val (start, end) = OptionFade.alphas(value, max, ramp)
            assertEquals("value=$value max=$max", start, OptionFade.startAlpha(value, max, ramp), 0f)
            assertEquals("value=$value max=$max", end, OptionFade.endAlpha(value, max, ramp), 0f)
        }
    }

    // 一排 1000 px、视口 600 px（可滚 400），渐隐带 48 px
    private val total = 1000
    private val viewport = 600
    private val max = total - viewport
    private val inset = 48

    private fun target(start: Int, end: Int, value: Int, viewport: Int = this.viewport, inset: Int = this.inset) =
        OptionFade.scrollTarget(start, end, value, total - viewport, viewport, inset)

    @Test
    fun `a cell clear of both fades does not move`() {
        assertNull(target(200, 300, 0))
        assertNull(target(300, 400, 150))
    }

    @Test
    fun `a cell off to the right lands clear of the right fade`() {
        // 第一次显示、选中的格子在视野外：它的终点停在视口右沿往里一段渐隐带宽
        assertEquals(800 - viewport + inset, target(700, 800, 0))
        // 只是压在右边的渐隐里，也挪出来
        assertEquals(580 - viewport + inset, target(500, 580, 0))
    }

    @Test
    fun `a cell off to the left lands clear of the left fade`() {
        assertEquals(300 - inset, target(300, 400, 350))
    }

    @Test
    fun `the cells at either end go flush to the end of the scroll range`() {
        // 最后一格：滚到头，右边没有渐隐，贴边
        assertEquals(max, target(880, total, 0))
        assertNull(target(880, total, max))
        // 第一格
        assertEquals(0, target(0, 120, 200))
        assertNull(target(0, 120, 0))
    }

    @Test
    fun `a narrow viewport gives up part of the fade inset`() {
        // 视口 200、格子 160：两边各只能让 20
        assertEquals(560 - 200 + 20, target(400, 560, 0, viewport = 200))
        // 格子比视口还宽：对齐它的起点
        assertEquals(400, target(400, 700, 0, viewport = 200))
        assertEquals(400, target(400, 700, 600, viewport = 200))
    }
}
