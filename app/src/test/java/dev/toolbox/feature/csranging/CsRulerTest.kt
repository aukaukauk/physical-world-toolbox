package dev.toolbox.feature.csranging

import org.junit.Assert.assertEquals
import org.junit.Test

class CsRulerTest {

    @Test
    fun `ruler grows as soon as the reading does not fit`() {
        assertEquals(5, rulerMax(5, 2.4))
        assertEquals(5, rulerMax(5, 5.0))
        assertEquals(10, rulerMax(5, 5.1))
        assertEquals(50, rulerMax(5, 31.0))
        assertEquals(200, rulerMax(100, 900.0))
    }

    @Test
    fun `ruler shrinks only when the reading is well inside the smaller step`() {
        assertEquals(10, rulerMax(10, 4.9))
        assertEquals(10, rulerMax(10, 4.1))
        assertEquals(5, rulerMax(10, 4.0))
        assertEquals(5, rulerMax(200, -0.2))
        assertEquals(20, rulerMax(50, 9.0))
    }

    @Test
    fun `ruler stays without a usable reading`() {
        assertEquals(20, rulerMax(20, null))
        assertEquals(20, rulerMax(20, Double.NaN))
    }

    @Test
    fun `labels are whole meters`() {
        assertEquals(listOf("0", "1", "2", "3", "4", "5"), (0..RULER_DIVISIONS).map { rulerLabel(5, it) })
        assertEquals("40", rulerLabel(200, 1))
    }
}
