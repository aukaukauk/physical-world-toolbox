package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BottomNavLayoutTest {

    // 360 dp 宽、2 px/dp：每项内容宽 176 px，图标 40 px，图标和文字间距 16 px
    private val icon = 40
    private val gap = 16
    private val itemWidth = 176

    @Test
    fun `widest label fits so every item is inline`() {
        // 1.3 倍：「数据源」约 110 px
        assertTrue(NavLabelLayout.inline(icon, gap, 110, itemWidth))
    }

    @Test
    fun `a short label stacks when the widest label does not fit`() {
        // 1.6 倍：「工具」约 90 px，只看本项放得下；「数据源」约 135 px 放不下
        assertTrue(NavLabelLayout.inline(icon, gap, 90, itemWidth))
        assertFalse(NavLabelLayout.inline(icon, gap, maxOf(135, 90), itemWidth))
    }

    @Test
    fun `exactly filling the width still counts as inline`() {
        assertTrue(NavLabelLayout.inline(icon, gap, itemWidth - icon - gap, itemWidth))
        assertFalse(NavLabelLayout.inline(icon, gap, itemWidth - icon - gap + 1, itemWidth))
    }

    @Test
    fun `icon width and gap both take space`() {
        val label = itemWidth - icon - gap
        assertTrue(NavLabelLayout.inline(icon, gap, label, itemWidth))
        assertFalse(NavLabelLayout.inline(icon + 1, gap, label, itemWidth))
        assertFalse(NavLabelLayout.inline(icon, gap + 1, label, itemWidth))
        assertTrue(NavLabelLayout.inline(icon - 1, gap, label + 1, itemWidth))
    }

    @Test
    fun `spare pixels make the items equally wide`() {
        // 三项、项间距 8 px：去掉间距后能被 3 整除就不用让
        assertEquals(0, NavLabelLayout.evenSpare(616, 8, 3))
        assertEquals(1, NavLabelLayout.evenSpare(617, 8, 3))
        assertEquals(2, NavLabelLayout.evenSpare(618, 8, 3))
        assertEquals(0, NavLabelLayout.evenSpare(619, 8, 3))
        for (width in 300..1200) {
            val spare = NavLabelLayout.evenSpare(width, 8, 3)
            assertTrue(spare in 0..2)
            assertEquals(0, (width - spare - 2 * 8) % 3)
        }
    }

    @Test
    fun `no spare for zero or one item or no room`() {
        assertEquals(0, NavLabelLayout.evenSpare(617, 8, 1))
        assertEquals(0, NavLabelLayout.evenSpare(617, 8, 0))
        assertEquals(0, NavLabelLayout.evenSpare(10, 8, 3))
    }
}
