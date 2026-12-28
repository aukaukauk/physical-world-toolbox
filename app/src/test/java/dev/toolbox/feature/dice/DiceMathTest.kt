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
    fun `percentile dice show tens and ones`() {
        fun shown(face: Int) = (0..1).map { DiceMath.mark(DieKind.D100, it, DiceMath.pieceNumber(DieKind.D100, face, it)) }
        assertEquals(listOf("00", "0"), shown(100))
        assertEquals(listOf("00", "7"), shown(7))
        assertEquals(listOf("40", "2"), shown(42))
        assertEquals(listOf("90", "0"), shown(90))
        // 一百种组合各不相同
        assertEquals(100, (1..100).map(::shown).toSet().size)
    }

    @Test
    fun `six and nine are told apart where both exist`() {
        assertEquals("6.", DiceMath.mark(DieKind.D20, 0, 6))
        assertEquals("9.", DiceMath.mark(DieKind.D10, 0, 9))
        assertEquals("6", DiceMath.mark(DieKind.D8, 0, 6))
        assertEquals("16", DiceMath.mark(DieKind.D20, 0, 16))
    }

    @Test
    fun `formula lists dice by size`() {
        val dice = listOf(DieKind.D8, DieKind.D6, DieKind.D100, DieKind.D6)
        assertEquals("2d6 + d8 + d% + 4", DiceMath.formula(dice, 4))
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
