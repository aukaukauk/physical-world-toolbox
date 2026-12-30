package dev.toolbox.feature.barcode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeSpotTest {
    private val qr = ModuleGrid(21, 21, BooleanArray(441) { it % 3 == 0 })
    private val line = ModuleGrid(95, 1, BooleanArray(95) { it % 2 == 0 })

    private fun spot(grid: ModuleGrid, left: Float, top: Float, width: Float, height: Float, full: Boolean) =
        CodeSpot.of(grid, BarcodeLayout.place(grid, 4, width, height, alongLongEdge = full), left, top)

    @Test
    fun `a square code sits in the middle of its area`() {
        val s = spot(qr, 10f, 20f, 290f, 290f, full = true)
        assertEquals(CodeSpot(155f, 165f, 210f, 210f, 0f), s)
    }

    @Test
    fun `a line code stands up only on the full screen`() {
        val page = spot(line, 0f, 0f, 1000f, 390f, full = false)
        val full = spot(line, 0f, 0f, 1000f, 2300f, full = true)
        assertEquals(0f, page.turn, 0f)
        assertEquals(90f, full.turn, 0f)
        assertEquals(95 * 9f, page.along, 0f)
        assertEquals(95 * 22f, full.along, 0f)
        assertEquals(1000f, full.across, 0f)
    }

    @Test
    fun `it starts and ends exactly where the two codes are`() {
        val a = spot(line, 60f, 300f, 1000f, 390f, full = false)
        val b = spot(line, 48f, 48f, 1024f, 2340f, full = true)
        assertEquals(a, a.towards(b, 0f, 0f).within(1120f, 720f))
        val end = a.towards(b, 1f, 1f).within(1120f, 2436f)
        assertEquals(b.along, end.along, 1f)
        assertEquals(b.across, end.across, 1f)
    }

    @Test
    fun `half turned it still fits its frame`() {
        val a = spot(line, 60f, 300f, 1000f, 390f, full = false)
        val b = spot(line, 48f, 48f, 1024f, 2340f, full = true)
        for (i in 0..20) {
            val height = 720f + (2436f - 720f) * i / 20
            val s = a.towards(b, i / 20f, i / 20f).within(1120f, height)
            assertTrue(s.across > 0f && s.along > 0f)
            assertEquals(s.along, s.within(1120.5f, height + 0.5f).along, 1e-2f)
        }
    }
}
