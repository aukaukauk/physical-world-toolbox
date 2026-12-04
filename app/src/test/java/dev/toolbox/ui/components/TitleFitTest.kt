package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleFitTest {

    private val zwsp = '\u200B'
    private val vendor = "xiaomi.sensor.aod.ambient_light_and_proximity_fusion Non-wakeup"

    @Test
    fun `identifiers get break points after dots underscores and slashes`() {
        assertEquals("xiaomi.${zwsp}sensor.${zwsp}aod", TitleFit.breakable("xiaomi.sensor.aod"))
        assertEquals("ambient_${zwsp}light", TitleFit.breakable("ambient_light"))
        assertEquals("a/${zwsp}b", TitleFit.breakable("a/b"))
    }

    @Test
    fun `ordinary titles stay as they are`() {
        assertEquals("加速度计", TitleFit.breakable("加速度计"))
        assertEquals("工具 / 声音", TitleFit.breakable("工具 / 声音"))
        // 数字里的小数点、结尾的点不加
        assertEquals("802.11mc", TitleFit.breakable("802.11mc"))
        assertEquals("v2.", TitleFit.breakable("v2."))
    }

    @Test
    fun `a title that fits is shown whole`() {
        assertEquals(TitleFit.breakable(vendor), TitleFit.fit(vendor) { true })
        assertEquals("水平仪", TitleFit.fit("水平仪") { true })
    }

    @Test
    fun `a title that does not fit keeps its start and end around an ellipsis`() {
        // 假设标题区最多放 30 个可见字符
        val fits = { s: String -> s.count { it != zwsp } <= 30 }
        val shown = TitleFit.fit(vendor, fits)
        assertTrue(fits(shown))
        val visible = shown.filter { it != zwsp }
        assertEquals(30, visible.length)
        assertTrue(visible.startsWith("xiaomi.sensor.a"))
        assertTrue(visible.endsWith("Non-wakeup"))
        assertTrue(visible.contains(TitleFit.ELLIPSIS))
    }

    @Test
    fun `keeps as many characters as fit`() {
        val title = "abcdefghij"
        assertEquals("abc${TitleFit.ELLIPSIS}hij", TitleFit.fit(title) { it.length <= 7 })
        assertEquals(TitleFit.ELLIPSIS, TitleFit.fit(title) { it.length <= 1 })
    }

    @Test
    fun `middle never splits a surrogate pair`() {
        val title = "ab😀cd" // a、b、一个表情（两个 char）、c、d
        // 前半截停在表情中间时往前退，后半截从表情中间开始时往后让
        assertEquals("ab${TitleFit.ELLIPSIS}cd", TitleFit.middle(title, keep = 5))
        assertEquals("ab${TitleFit.ELLIPSIS}cd", TitleFit.middle(title, keep = 6))
        assertFalse(TitleFit.middle(title, keep = 5).any { it.isSurrogate() })
    }
}
