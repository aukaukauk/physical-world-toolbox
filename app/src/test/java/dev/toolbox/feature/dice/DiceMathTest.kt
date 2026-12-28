package dev.toolbox.feature.dice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiceMathTest {
    @Test
    fun `rolling covers every face once per random value`() {
        for (kind in DieKind.entries) {
            assertEquals((1..kind.sides).toList(), (0 until kind.sides).map { v -> DiceMath.roll(kind) { v } })
        }
    }

    @Test
    fun `every face of a die reads differently`() {
        for (kind in DieKind.entries) assertEquals(kind.sides, (1..kind.sides).map { DiceMath.mark(kind, it) }.toSet().size)
        assertEquals("100", DiceMath.mark(DieKind.D100, 100))
    }

    @Test
    fun `six and nine are told apart where both exist`() {
        assertEquals("6.", DiceMath.mark(DieKind.D20, 6))
        assertEquals("9.", DiceMath.mark(DieKind.D10, 9))
        assertEquals("6", DiceMath.mark(DieKind.D8, 6))
        assertEquals("16", DiceMath.mark(DieKind.D20, 16))
    }

    @Test
    fun `formula lists dice by size`() {
        val dice = listOf(DieKind.D8, DieKind.D6, DieKind.D100, DieKind.D6)
        assertEquals("2d6 + d8 + d100 + 4", DiceMath.formula(dice, 4))
        assertEquals("d20 \u2212 2", DiceMath.formula(listOf(DieKind.D20), -2))
        assertEquals("d20", DiceMath.formula(listOf(DieKind.D20), 0))
        assertEquals("", DiceMath.formula(emptyList(), 5))
    }

    @Test
    fun `totals and signs`() {
        assertNull(DiceMath.total(emptyList(), DicePick.SUM, 3))
        assertEquals(-6, DiceMath.total(listOf(4), DicePick.SUM, -10))
        assertEquals("\u22126", DiceMath.formatTotal(-6))
        assertEquals(listOf("+4", "0", "\u22122"), listOf(4, 0, -2).map(DiceMath::formatModifier))
    }

    @Test
    fun `shaking harder throws harder up to a limit`() {
        assertEquals(1f, DiceMath.strength(ShakeDetector.SHAKE_ON), 1e-4f)
        assertEquals(DiceMath.MAX_STRENGTH, DiceMath.strength(80f), 1e-4f)
        assertTrue(DiceMath.strength(12f) in 1.1f..1.4f)
    }
}
