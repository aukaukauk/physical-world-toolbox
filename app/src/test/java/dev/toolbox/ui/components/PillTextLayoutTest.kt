package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PillTextLayoutTest {

    @Test
    fun `a single line keeps the full width`() {
        assertEquals(300, PillTextLayout.width(300) { floatArrayOf(180.4f) })
    }

    @Test
    fun `wrapped text shrinks to its widest line`() {
        // 「相机正被占用，/ 手电暂时不能用」：平均分行后两行都只有一半宽
        val asked = mutableListOf<Int>()
        val width = PillTextLayout.width(455) {
            asked += it
            floatArrayOf(216.2f, 216.0f)
        }
        assertEquals(217, width)
        assertEquals(listOf(455, 217), asked)
    }

    @Test
    fun `the widest line counts even when it is not the first`() {
        assertEquals(161, PillTextLayout.width(300) { floatArrayOf(120f, 160.5f, 90f) })
    }

    @Test
    fun `a narrower width that breaks differently shrinks again`() {
        // 宽的时候断在两个汉字之间（194 / 120），收到 194 以后改断在空格处（144 / 160），再收到 160 就不变了
        val breaks = { width: Int -> if (width > 194) floatArrayOf(194f, 120f) else floatArrayOf(144f, 160f) }
        val asked = mutableListOf<Int>()
        val width = PillTextLayout.width(306) {
            asked += it
            breaks(it)
        }
        assertEquals(160, width)
        assertEquals(listOf(306, 194, 160), asked)
    }

    @Test
    fun `shrinking stops after a few passes and every line still fits`() {
        // 每收窄一次最宽的一行都少 1 px 的分行器：不会一直排下去；返回的是最后真排过的宽度，那次的各行都放得下
        val asked = mutableListOf<Int>()
        val width = PillTextLayout.width(200) {
            asked += it
            floatArrayOf(it - 1f, 50f)
        }
        assertTrue(asked.size <= 4)
        assertEquals(asked.last(), width)
        assertTrue(width < 200)
    }

    @Test
    fun `never wider than the room it was given`() {
        // 排版结果比给的宽度还宽（一个字本身就放不下）时不放大
        assertEquals(100, PillTextLayout.width(100) { floatArrayOf(130f, 40f) })
    }
}
