package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 数字按 1 dp = 1 px 写：列表左右各留 20、行内边距各 16，所以 360 dp 宽的屏幕上一行的内容宽 288。
 * 图标 28、间距 10、曲线 64；读数一栏至少 98（大字体下「9.81 m/s²」约 108）；名称 15 sp 一个字。
 */
class DataSourceRowLayoutTest {

    private fun fits(screenDp: Int, fontScale: Float, nameChars: Int, value: Int = 98): Boolean {
        val em = 15f * fontScale
        val need = DataSourceRowLayout.nameNeed(nameWidth = (nameChars * em).toInt(), em = em)
        return DataSourceRowLayout.showSparkline(
            width = screenDp - 40 - 32,
            leading = 28,
            value = value,
            sparkline = 64,
            gap = 10,
            nameNeed = need,
        )
    }

    @Test
    fun `common phones at default size keep the sparkline`() {
        assertTrue(fits(411, 1f, nameChars = 4))
        assertTrue(fits(393, 1f, nameChars = 5))
        assertTrue(fits(360, 1f, nameChars = 4))
        assertTrue(fits(411, 1.3f, nameChars = 4, value = 104))
    }

    @Test
    fun `narrow screen with large text drops the sparkline before squeezing the name`() {
        // 360 dp、1.5 倍：四个字的名称只剩 58，放曲线会把名称挤成一字一行
        assertFalse(fits(360, 1.5f, nameChars = 4, value = 108))
        assertFalse(fits(411, 2f, nameChars = 4, value = 130))
        // 360 dp 默认字号：五个字的名称放了曲线就要换行，这一行不画
        assertFalse(fits(360, 1f, nameChars = 5))
    }

    @Test
    fun `short names leave room for the sparkline even with large text`() {
        // 「光线」「接近」两个字
        assertTrue(fits(411, 1.5f, nameChars = 2, value = 108))
        // 横屏总是够
        assertTrue(fits(800, 2f, nameChars = 5, value = 130))
    }

    @Test
    fun `long names only need a few characters of room`() {
        val em = 15f
        assertEquals(60, DataSourceRowLayout.nameNeed(nameWidth = 60, em = em))
        assertEquals(90, DataSourceRowLayout.nameNeed(nameWidth = 300, em = em))
        // 名称太长，去掉曲线也放不下一行：给到六个字宽就画曲线
        assertTrue(DataSourceRowLayout.showSparkline(320, 28, 98, 64, 10, DataSourceRowLayout.nameNeed(300, em)))
    }
}
