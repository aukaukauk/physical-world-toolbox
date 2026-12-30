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
    fun `corner starts as the panel's and is square when full`() {
        assertEquals(108f, PanelGrow.radius(108f, Size(1000f, 700f), full, 192f), 0f)
        assertEquals(54f, PanelGrow.radius(108f, Size(1100f, full.height - 96f), full, 192f), 0.01f)
        assertEquals(0f, PanelGrow.radius(108f, full, full, 192f), 0f)
    }

    @Test
    fun `content fits the frame and never exceeds the full size`() {
        assertEquals(0.5f, PanelGrow.contentScale(Size(560f, 2000f), full), 0f)
        assertEquals(0.5f, PanelGrow.contentScale(Size(1100f, 1218f), full), 0f)
        assertEquals(1f, PanelGrow.contentScale(Size(1200f, 2500f), full), 0f)
        assertEquals(1f, PanelGrow.contentScale(Size.Zero, Size.Zero), 0f)
    }
}
