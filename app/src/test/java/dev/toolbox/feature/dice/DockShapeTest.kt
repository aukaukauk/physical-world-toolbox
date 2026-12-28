package dev.toolbox.feature.dice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DockShapeTest {
    @Test
    fun `every die takes up the same area`() {
        for (kind in DieKind.entries) {
            val side = if (kind == DieKind.D4) 95f else 100f
            assertEquals(kind.name, side * side, DockShape.area(DockShape.corners(kind, 100f, 0f)), 2f)
        }
    }

    @Test
    fun `icons are centred and fit their cell`() {
        for (kind in DieKind.entries) {
            val points = DockShape.corners(kind, 31f, 0f)
            assertEquals(kind.name, 0f, points.minOf { it.first } + points.maxOf { it.first }, 0.01f)
            assertEquals(kind.name, 0f, points.minOf { it.second } + points.maxOf { it.second }, 0.01f)
            assertTrue(kind.name, points.maxOf { it.first } < 24f && points.maxOf { it.second } < 24f)
        }
    }

    @Test
    fun `rounding pulls every side in by the radius`() {
        val sharp = DockShape.corners(DieKind.D6, 30f, 0f).maxOf { it.first }
        val round = DockShape.corners(DieKind.D6, 30f, 3f).maxOf { it.first }
        assertEquals(3f, sharp - round, 0.01f)
    }
}
