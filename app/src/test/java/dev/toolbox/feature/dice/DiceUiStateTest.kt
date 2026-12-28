package dev.toolbox.feature.dice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiceUiStateTest {
    private fun state(vararg kinds: DieKind) = kinds.fold(DiceUiState()) { s, k -> s.add(k) }

    /** 按顺序给出 0 起的随机数，并记下每次的上界。 */
    private class Rolls(vararg values: Int) : (Int) -> Int {
        private val queue = ArrayDeque(values.toList())
        val bounds = mutableListOf<Int>()
        override fun invoke(bound: Int): Int {
            bounds += bound
            return queue.removeFirst()
        }
    }

    @Test
    fun `result appears only after the throw stops`() {
        val rolls = Rolls(4, 1, 6)
        val thrown = state(DieKind.D6, DieKind.D6, DieKind.D8).changeModifier(4).thrown(null, 1f, rolls)
        assertEquals(listOf(6, 6, 8), rolls.bounds)
        assertEquals(DicePhase.ROLLING, thrown.phase)
        assertNull(thrown.total)
        assertEquals(5 + 2 + 7 + 4, thrown.stopped(1).total)
        // 早一把的「停住了」来晚了不算
        val again = thrown.thrown(null, 1f, Rolls(0, 0, 0))
        assertEquals(DicePhase.ROLLING, again.stopped(1).phase)
        assertEquals(3 + 4, again.stopped(2).total)
    }

    @Test
    fun `held dice keep their number`() {
        var s = state(DieKind.D6, DieKind.D6).thrown(null, 1f, Rolls(5, 0)).stopped(1)
        s = s.toggleHeld(s.dice[0].id)
        assertTrue(s.anyHeld && s.canRoll)
        s = s.thrown(null, 1f, Rolls(2)).stopped(2)
        assertEquals(listOf(6, 3), s.dice.map { it.face })
        // 都留住了就没得掷
        s = s.toggleHeld(s.dice[1].id)
        assertFalse(s.canRoll)
        assertEquals(s, s.thrown(null, 1f, Rolls()))
        assertFalse(s.toggleHeld(s.dice[0].id).dice[0].held)
    }

    @Test
    fun `a new die has no number until it is thrown`() {
        val s = state(DieKind.D20).thrown(null, 1f, Rolls(19)).stopped(1).add(DieKind.D6)
        assertNull(s.total)
        assertFalse(s.toggleHeld(s.dice[1].id).anyHeld)
        assertEquals(20, s.remove(s.dice[1].id).total)
    }

    @Test
    fun `highest and lowest count one die`() {
        val s = state(DieKind.D20, DieKind.D20, DieKind.D20).changeModifier(-2).thrown(null, 1f, Rolls(7, 13, 13)).stopped(1)
        val high = s.copy(pick = DicePick.HIGHEST)
        assertEquals(12, high.total)
        assertEquals(listOf(false, true, false), high.counted)
        val low = s.copy(pick = DicePick.LOWEST)
        assertEquals(6, low.total)
        assertEquals(listOf(true, false, false), low.counted)
        assertEquals(listOf(true, true, true), high.shaking().counted)
    }

    @Test
    fun `the tray has a limit and a percentile die takes two places`() {
        var s = DiceUiState()
        repeat(20) { s = s.add(DieKind.D6) }
        assertEquals(DiceMath.MAX_PIECES, s.dice.size)
        s = s.remove(s.dice[0].id)
        assertFalse(s.canAdd(DieKind.D100))
        assertTrue(s.canAdd(DieKind.D20))
        // 拿掉以后再加，编号不和还在的撞
        s = s.add(DieKind.D20)
        assertEquals(s.dice.size, s.dice.map { it.id }.toSet().size)
    }

    @Test
    fun `shake cancelled halfway keeps the old result`() {
        val s = state(DieKind.D6).thrown(null, 1f, Rolls(3)).stopped(1)
        assertNull(s.shaking().total)
        assertEquals(s, s.shaking().shakeCancelled())
        assertEquals(DicePhase.RESTING, DiceUiState().shaking().phase)
    }

    @Test
    fun `saved dice come back without numbers`() {
        val s = state(DieKind.D8, DieKind.D6, DieKind.D6, DieKind.D100)
        assertEquals("0,2,1,0,0,0,1", s.savedDice())
        val back = DiceUiState.restore(s.savedDice(), 3, DicePick.HIGHEST)
        assertEquals(listOf(DieKind.D6, DieKind.D6, DieKind.D8, DieKind.D100), back.dice.map { it.kind })
        assertTrue(back.dice.all { it.face == null })
        assertEquals(3, back.modifier)
        for (bad in listOf(null, "", "1,2", "a,0,0,0,0,0,0", "-1,0,0,0,0,0,0")) {
            assertEquals(listOf(DieKind.D6, DieKind.D6), DiceUiState.restore(bad, 0, DicePick.SUM).dice.map { it.kind })
        }
        assertEquals(DiceMath.MAX_PIECES, DiceUiState.restore("99,99,0,0,0,0,0", 0, DicePick.SUM).dice.size)
        // 清空了就是空的，不会又变回两颗
        assertTrue(DiceUiState.restore(DiceUiState().savedDice(), 0, DicePick.SUM).dice.isEmpty())
    }
}
