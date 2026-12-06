package dev.toolbox.ui.components

import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentFitTest {

    /** 每 sp 2 px 时 14 sp 的选项组：最小 10 sp、一档 1 sp。 */
    private val base = 28f
    private val min = 20f
    private val step = 2f

    @Test
    fun `labels that fit keep the base size`() {
        assertEquals(base, SegmentFit.fontSizePx(listOf(80f, 120f, 150f), textWidthPx = 150f, basePx = base, minPx = min, stepPx = step), 0f)
        assertEquals(base, SegmentFit.fontSizePx(listOf(10f), 150f, base, min, step), 0f)
        assertEquals(base, SegmentFit.fontSizePx(emptyList(), 150f, base, min, step), 0f)
    }

    @Test
    fun `one word too wide shrinks the whole row to a whole step`() {
        // 「Eddystone」按 28 px 宽 160，文字区 140：按 139 / 160 是 24.3 px，向下落到 24 px（12 sp）那一档
        val size = SegmentFit.fontSizePx(listOf(150f, 160f, 90f), 140f, base, min, step)
        assertEquals(24f, size, 1e-4f)
        // 整行同一个值，只由最紧的那一格决定
        assertEquals(size, SegmentFit.fontSizePx(listOf(160f), 140f, base, min, step), 0f)
        assertEquals(size, SegmentFit.fontSizePx(listOf(90f, 160f, 159f, 141f), 140f, base, min, step), 0f)
        // 缩完最长的一段放得下，还留了余量
        assertTrue(160f * size / base <= 140f - SegmentFit.MARGIN_PX)
    }

    @Test
    fun `the shrunk size is the largest whole step below the ratio at any density`() {
        var shrunk = 0
        var kept = 0
        for (density in listOf(1f, 2f, 2.625f, 2.75f, 3f, 3.5f)) for (scale in listOf(1f, 1.15f, 1.3f, 1.5f, 2f)) {
            val px = density * scale
            val basePx = 14f * px
            val minPx = 10f * px
            val stepPx = 1f * px
            for (k in 1..60) {
                val longest = 100f * px
                val width = longest * (1f - k / 100f)
                val runs = listOf(longest * 0.5f, longest)
                val size = SegmentFit.fontSizePx(runs, width, basePx, minPx, stepPx)
                // 放不下的段各自要缩到的字号；缩到最小字号还放不下的段不算
                val ratios = runs.filter { it > width }.map { basePx * (width - SegmentFit.MARGIN_PX) / it }
                val target = ratios.filter { it >= minPx }.minOrNull()
                val message = "density=$density scale=$scale width=$width"
                if (target == null) {
                    // 没有缩小能救的段：保持原字号
                    assertEquals(message, basePx, size, 0f)
                    kept++
                    continue
                }
                shrunk++
                assertTrue(message, size >= minPx && size < basePx)
                // 落在「最小字号 + 整数个档距」上
                val steps = (size - minPx) / stepPx
                assertEquals(message, Math.round(steps).toFloat(), steps, 1e-3f)
                // 不超过按比例算的字号，也不会少缩一整档
                assertTrue(message, size <= target + 1e-3f)
                assertTrue(message, size > target - stepPx)
                // 缩小能救的段缩完都放得下
                runs.filter { basePx * (width - SegmentFit.MARGIN_PX) / it >= minPx }.forEach {
                    assertTrue(message, it * size / basePx <= width - SegmentFit.MARGIN_PX + 1e-3f)
                }
            }
        }
        // 两种情况都走到了：长的那段缩得下、长的缩不下（短的放得下或者缩得下）
        assertTrue(shrunk > 0 && kept > 0)
    }

    @Test
    fun `too wide even at the minimum does not shrink the row`() {
        // 要缩到 8.5 sp 才放得下：缩到 10 sp 也照样在字母中间断开，整行保持原字号，放得下的几格不跟着变小
        assertEquals(base, SegmentFit.fontSizePx(listOf(330f), 100f, base, min, step), 0f)
        assertEquals(base, SegmentFit.fontSizePx(listOf(60f, 90f, 330f), 100f, base, min, step), 0f)
        assertEquals(base, SegmentFit.fontSizePx(listOf(330f), 0f, base, min, step), 0f)
        // 每 sp 1 px 的四格、文字区 62.5：「原始位」「纠偏后」「SHA-256」放得下，「SecureRandom」按 14 sp 宽 98，
        // 缩到 10 sp 还要 70，缩了也救不了：整行保持 14 sp
        assertEquals(14f, SegmentFit.fontSizePx(listOf(42f, 42f, 58f, 98f), 62.5f, 14f, 10f, 1f), 0f)
        // 样式字号本来就比最小字号小：不放大，就用样式字号
        assertEquals(18f, SegmentFit.fontSizePx(listOf(330f), 100f, 18f, min, step), 0f)
        assertEquals(18f, SegmentFit.fontSizePx(listOf(110f), 100f, 18f, min, step), 0f)
    }

    @Test
    fun `only words that fit at the minimum decide the row size`() {
        // 正好缩到最小字号放得下（留出余量）：缩到最小字号
        assertEquals(min, SegmentFit.fontSizePx(listOf(196f), 141f, base, min, step), 0f)
        // 再宽 1 px 就救不了：不缩
        assertEquals(base, SegmentFit.fontSizePx(listOf(197f), 141f, base, min, step), 0f)
        // 救不了的那一格不参与，另一格照样把整行缩到它放得下的那一档（和只有它时一样）
        assertEquals(24f, SegmentFit.fontSizePx(listOf(160f, 330f), 140f, base, min, step), 1e-4f)
        assertEquals(
            SegmentFit.fontSizePx(listOf(90f, 160f), 140f, base, min, step),
            SegmentFit.fontSizePx(listOf(90f, 330f, 160f, 400f), 140f, base, min, step),
            0f,
        )
    }

    @Test
    fun `text width takes the cell, the outer inset and the capsule padding off the row`() {
        val d = Density(2f)
        // 一格：两边都是底槽内边距 4 dp，胶囊内边距 8 + 8 dp
        assertEquals(720f - 16f - 32f, SegmentFit.textWidthPx(720, 1, d), 0f)
        // 两格、四格：首尾格外侧 4 dp、内侧 2 dp
        assertEquals(360f - 12f - 32f, SegmentFit.textWidthPx(720, 2, d), 0f)
        assertEquals(180f - 12f - 32f, SegmentFit.textWidthPx(720, 4, d), 0f)
        // 除不尽：行按权重分宽度时各格差 1 px，取窄的
        assertEquals(233f - 12f - 32f, SegmentFit.textWidthPx(701, 3, d), 0f)
        // 非整数密度：各段内边距各自取整，和 padding 修饰符一样（4 dp = 10.5 → 11，2 dp = 5.25 → 5，8 dp = 21）
        assertEquals(400f - 11f - 5f - 42f, SegmentFit.textWidthPx(800, 2, Density(2.625f)), 0f)
        assertEquals(800f - 11f - 11f - 42f, SegmentFit.textWidthPx(800, 1, Density(2.625f)), 0f)
        // 字体缩放不影响 dp 边距
        assertEquals(SegmentFit.textWidthPx(720, 4, d), SegmentFit.textWidthPx(720, 4, Density(2f, fontScale = 1.5f)), 0f)
    }

    @Test
    fun `runs follow the line break boundaries without trailing spaces`() {
        // 断点是 ICU 断行规则给的（中文环境）：「SHA-256」不在连字符后面断，空格挂在段尾
        assertEquals(listOf("SHA-256", "后"), SegmentFit.runs("SHA-256 后", intArrayOf(0, 8, 9)))
        assertEquals(listOf("EAN-13"), SegmentFit.runs("EAN-13", intArrayOf(0, 6)))
        assertEquals(listOf("WPA /", "WPA2 /", "WPA3"), SegmentFit.runs("WPA / WPA2 / WPA3", intArrayOf(0, 6, 13, 17)))
        assertEquals(listOf("A", "计", "权", "声", "级", "LAF"), SegmentFit.runs("A 计权声级 LAF", intArrayOf(0, 2, 3, 4, 5, 7, 10)))
        // 不换行空格把数和单位连成一段
        assertEquals(listOf("2.4\u00A0GHz"), SegmentFit.runs("2.4\u00A0GHz", intArrayOf(0, 7)))
        // 空标签、全是空白的段
        assertEquals(emptyList<String>(), SegmentFit.runs("", intArrayOf(0)))
        assertEquals(listOf("无"), SegmentFit.runs("无  ", intArrayOf(0, 3)))
        assertEquals(emptyList<String>(), SegmentFit.runs("  ", intArrayOf(0, 2)))
    }

    @Test
    fun `degenerate rows have no text width`() {
        val d = Density(2f)
        assertEquals(0f, SegmentFit.textWidthPx(720, 0, d), 0f)
        assertEquals(0f, SegmentFit.textWidthPx(40, 4, d), 0f)
    }
}
