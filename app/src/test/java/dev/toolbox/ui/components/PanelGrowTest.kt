package dev.toolbox.ui.components

import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelGrowTest {
    private val full = Size(1120f, 2436f)

    @Test
    fun `panel is whole at the start and content is whole at the end`() {
        assertEquals(1f, PanelGrow.panelAlpha(0f), 0f)
        assertEquals(0f, PanelGrow.contentAlpha(0f), 0f)
        assertEquals(0f, PanelGrow.panelAlpha(1f), 0f)
        assertEquals(1f, PanelGrow.contentAlpha(1f), 0f)
    }

    @Test
    fun `panel and content hardly overlap and never leave a long gap`() {
        for (i in 0..100) {
            val p = i / 100f
            val both = minOf(PanelGrow.panelAlpha(p), PanelGrow.contentAlpha(p))
            assertTrue("$p: $both", both < 0.15f)
        }
        // 中间不会两样都没有
        for (i in 0..100) assertTrue(maxOf(PanelGrow.panelAlpha(i / 100f), PanelGrow.contentAlpha(i / 100f)) > 0f)
    }

    @Test
    fun `corner starts as the panel's and ends as the screen's`() {
        val almost = Size(1100f, full.height - 96f)
        assertEquals(108f, PanelGrow.radius(108f, 180f, 0f, Size(1000f, 700f), full, 192f), 0f)
        assertEquals(144f, PanelGrow.radius(108f, 180f, 0.5f, Size(1050f, 1500f), full, 192f), 0.01f)
        assertEquals(180f, PanelGrow.radius(108f, 180f, 1f, full, full, 192f), 0f)
        // 屏幕是直角：快铺满时才变直，铺满时正好是直角
        assertEquals(108f, PanelGrow.radius(108f, 0f, 0f, Size(1000f, 700f), full, 192f), 0f)
        assertEquals(54f, PanelGrow.radius(108f, 0f, 0.9f, almost, full, 192f), 0.01f)
        assertEquals(0f, PanelGrow.radius(108f, 0f, 1f, full, full, 192f), 0f)
    }

    @Test
    fun `content fits the frame and never exceeds the full size`() {
        assertEquals(0.5f, PanelGrow.contentScale(Size(560f, 2000f), full), 0f)
        assertEquals(0.5f, PanelGrow.contentScale(Size(1100f, 1218f), full), 0f)
        assertEquals(1f, PanelGrow.contentScale(Size(1200f, 2500f), full), 0f)
        assertEquals(1f, PanelGrow.contentScale(Size.Zero, Size.Zero), 0f)
    }

    @Test
    fun `横过来的内容里，手机的顶边在左，右边在上`() {
        assertEquals(-1f to 0f, physicalToSideways(0f, 1f))
        assertEquals(0f to 1f, physicalToSideways(1f, 0f).let { (x, y) -> x + 0f to y })
    }
}
