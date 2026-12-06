package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.min

class TightLineTest {

    /** 改之前收紧单行读数的算法：高度是 min(目标, 自带行高) 再夹住，文字上下各裁一半。 */
    private fun before(placeable: Int, target: Int, minHeight: Int, maxHeight: Int): TightBox {
        val height = min(target, placeable).coerceIn(minHeight, maxHeight)
        return TightBox(height, -(placeable - height) / 2)
    }

    private val unbounded = Int.MAX_VALUE

    @Test
    fun `an unshrunk reading is the same with or without keeping the height`() {
        // 104 sp 主读数（自带行高约 1.27 倍）、28 sp 读数卡、单数和双数的差，以及被父布局夹住的情况
        val cases = listOf(
            Triple(264, 208, 0 to unbounded),
            Triple(265, 208, 0 to unbounded),
            Triple(71, 62, 0 to unbounded),
            Triple(264, 208, 220 to unbounded),
            Triple(264, 208, 0 to 200),
            Triple(150, 208, 0 to unbounded),
        )
        for ((placeable, target, range) in cases) {
            val (minHeight, maxHeight) = range
            val expected = before(placeable, target, minHeight, maxHeight)
            assertEquals(expected, tightLineBox(placeable, target, target, keep = false, minHeight, maxHeight))
            assertEquals(expected, tightLineBox(placeable, target, target, keep = true, minHeight, maxHeight))
        }
    }

    @Test
    fun `without keeping, a shrunk reading gets the shrunk height as before`() {
        assertEquals(before(230, 182, 0, unbounded), tightLineBox(230, 182, 208, keep = false, 0, unbounded))
        assertEquals(TightBox(182, -24), tightLineBox(230, 182, 208, keep = false, 0, unbounded))
        // 被夹住时也和以前一样
        assertEquals(before(230, 182, 190, unbounded), tightLineBox(230, 182, 208, keep = false, 190, unbounded))
        assertEquals(before(230, 182, 0, 170), tightLineBox(230, 182, 208, keep = false, 0, 170))
    }

    @Test
    fun `keeping the height, a shrunk reading takes the full height and sits at the bottom`() {
        // 缩小以后自带行高 230、收紧到 182，原字号收紧是 208：高 208，收紧后的 182 放在底部
        val box = tightLineBox(230, 182, 208, keep = true, 0, unbounded)
        assertEquals(208, box.height)
        assertEquals((208 - 182) - (230 - 182) / 2, box.y)
        // 收紧后的字形底边正好落在这一行的底边：放置偏移 + 上面裁掉的一半 + 收紧高度 = 行高
        assertEquals(box.height, box.y + (230 - 182) / 2 + 182)
    }

    @Test
    fun `keeping the height still respects the constraints`() {
        assertEquals(TightBox(220, (220 - 182) - (230 - 182) / 2), tightLineBox(230, 182, 208, keep = true, 220, unbounded))
        assertEquals(TightBox(200, (200 - 182) - (230 - 182) / 2), tightLineBox(230, 182, 208, keep = true, 0, 200))
    }

    @Test
    fun `a line shorter than its target keeps its own height, filled up to full when shrunk and kept`() {
        // 行高倍数比字体自带的还大：收紧不了，高度就是自带行高
        assertEquals(TightBox(150, 0), tightLineBox(150, 160, 180, keep = false, 0, unbounded))
        assertEquals(TightBox(150, 0), tightLineBox(150, 160, 160, keep = true, 0, unbounded))
        // 缩小了又要保留：补到原字号的高度，文字贴底
        assertEquals(TightBox(180, 30), tightLineBox(150, 160, 180, keep = true, 0, unbounded))
    }
}
