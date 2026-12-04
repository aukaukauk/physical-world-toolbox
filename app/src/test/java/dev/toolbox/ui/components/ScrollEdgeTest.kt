package dev.toolbox.ui.components

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollEdgeTest {

    private val ramp = 36f

    @Test
    fun `nothing is drawn at rest or while stretching past the top`() {
        assertEquals(0f, ScrollEdge.strength(0f, ramp))
        assertEquals(0f, ScrollEdge.strength(-20f, ramp))
    }

    @Test
    fun `the band eases in over the ramp and then stays full`() {
        assertEquals(0.5f, ScrollEdge.strength(18f, ramp), 1e-6f)
        assertEquals(1f, ScrollEdge.strength(36f, ramp))
        assertEquals(1f, ScrollEdge.strength(500f, ramp))
        // 懒加载列表滚过第一项以后按无穷远算
        assertEquals(1f, ScrollEdge.strength(Float.POSITIVE_INFINITY, ramp))
        var last = 0f
        for (px in 0..40) {
            val s = ScrollEdge.strength(px.toFloat(), ramp)
            assertTrue("浓度随滚动距离只增不减", s >= last)
            last = s
        }
    }

    @Test
    fun `a zero ramp switches on at the first pixel`() {
        assertEquals(0f, ScrollEdge.strength(0f, 0f))
        assertEquals(1f, ScrollEdge.strength(1f, 0f))
    }

    @Test
    fun `the band is solid at the edge and clear at its far end`() {
        assertEquals(1f, ScrollEdge.opacityAt(0f))
        assertEquals(0f, ScrollEdge.opacityAt(1f))
        assertEquals(0.5f, ScrollEdge.opacityAt(0.5f), 1e-6f)
        // 两头平缓：离两端 1/8 处和端点相差不到一成
        assertTrue(ScrollEdge.opacityAt(0.125f) > 0.9f)
        assertTrue(ScrollEdge.opacityAt(0.875f) < 0.1f)
        var last = 1f
        for (i in 0..100) {
            val o = ScrollEdge.opacityAt(i / 100f)
            assertTrue("越往下越透明", o <= last)
            last = o
        }
    }

    @Test
    fun `gradient stops keep the colour and only change its opacity`() {
        val background = Color(0xFFF2F4F7)
        val stops = ScrollEdge.colorStops(background)
        assertEquals(0f, stops.first().first)
        assertEquals(1f, stops.last().first)
        assertEquals(1f, stops.first().second.alpha, 1e-3f)
        assertEquals(0f, stops.last().second.alpha, 1e-3f)
        stops.forEach { (_, c) ->
            assertEquals(background.red, c.red, 1e-3f)
            assertEquals(background.green, c.green, 1e-3f)
            assertEquals(background.blue, c.blue, 1e-3f)
        }
    }
}
