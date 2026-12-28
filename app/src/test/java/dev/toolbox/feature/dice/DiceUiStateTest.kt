package dev.toolbox.feature.dice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiceUiStateTest {
    private fun state(vararg kinds: DieKind) = kinds.fold(DiceUiState()) { s, k -> s.add(k) }

    /** 掷出去，点数马上就定了。 */
    private fun DiceUiState.thrown(angle: Float?, strength: Float, rolls: Rolls) = thrown(angle, strength).decided(rolls)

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
    fun `a throw cannot stop before its numbers are known`() {
        val s = state(DieKind.D6, DieKind.D8).thrown(null, 1f, Rolls(2, 3)).stopped(1)
        val waiting = s.thrown(null, 1f)
        assertEquals(listOf(3, 4), waiting.dice.map { it.face })
        assertEquals(waiting, waiting.stopped(2))
        val done = waiting.decided(Rolls(5, 7))
        assertEquals(6 + 8, done.stopped(2).total)
        // 定过的不再变
        assertEquals(done, done.decided(Rolls()))
        assertEquals(s, s.decided(Rolls()))
        // 没等到就撤回：回到上一把，迟来的随机数不管用
        assertEquals(s.dice, waiting.undone().decided(Rolls()).dice)
    }

    @Test
    fun `changes while the numbers are still coming`() {
        val waiting = state(DieKind.D6, DieKind.D8).thrown(null, 1f)
        // 滚着的时候加的那颗不算在这一把里
        val added = waiting.add(DieKind.D20).decided(Rolls(1, 2))
        assertEquals(listOf(2, 3, null), added.dice.map { it.face })
        assertEquals(5, added.undone().total)
        // 定之前撤回「加」：接着滚
        val back = waiting.add(DieKind.D20).undone()
        assertEquals(DicePhase.ROLLING, back.phase)
        assertEquals(5, back.decided(Rolls(1, 2)).stopped(1).total)
        // 清空又撤回来：点数照样是这一把的
        assertEquals(5, waiting.cleared().decided(Rolls(1, 2)).undone().total)
        // 摇了一下又断了：接着等
        assertEquals(waiting, waiting.shaking().shakeCancelled())
    }

    @Test
    fun `undo never lands on a throw that was given up`() {
        val s = state(DieKind.D6).thrown(null, 1f, Rolls(3)).stopped(1)
        // 第 2 把没等到点数：加了一颗，又掷了第 3 把
        var back = s.thrown(null, 1f).add(DieKind.D8).thrown(null, 1f, Rolls(0, 0)).stopped(3)
        while (back.canUndo) {
            back = back.undone()
            assertEquals(DicePhase.RESTING, back.phase)
            assertTrue(back.lastThrow?.decided != false)
        }
        var shaken = s.thrown(null, 1f).shaking().thrown(null, 1f, Rolls(0)).stopped(3)
        shaken = shaken.undone()
        assertEquals(4, shaken.total)
        assertEquals(1, shaken.lastThrow?.number)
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
    fun `the tray has a limit`() {
        var s = DiceUiState()
        repeat(20) { s = s.add(DieKind.D6) }
        assertEquals(DiceMath.MAX_DICE, s.dice.size)
        assertFalse(s.canAdd)
        s = s.remove(s.dice[0].id)
        assertTrue(s.canAdd)
        // 拿掉以后再加，编号不和还在的撞
        s = s.add(DieKind.D100)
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
    fun `undo walks back through throws and changes`() {
        val first = state(DieKind.D6, DieKind.D6).thrown(null, 1f, Rolls(4, 1)).stopped(1)
        val second = first.thrown(null, 1f, Rolls(0, 0)).stopped(2)
        val more = second.add(DieKind.D20)
        assertEquals(listOf(1, 1), more.undone().dice.map { it.face })
        val back = more.undone().undone()
        assertEquals(first.dice, back.dice)
        assertEquals(7, back.total)
        assertEquals(1, back.lastThrow?.number)
        // 撤回以后再掷是新的一把，不和撤掉的第 2 把混
        assertEquals(3, back.thrown(null, 1f, Rolls(2, 2)).lastThrow?.number)
        // 一直退到什么都没有，再退也没事
        val empty = back.undone().undone().undone()
        assertTrue(empty.dice.isEmpty())
        assertFalse(empty.canUndo)
        assertEquals(empty, empty.undone())
    }

    @Test
    fun `undo brings back a cleared tray with its number`() {
        val s = state(DieKind.D8).changeModifier(5).thrown(null, 1f, Rolls(6)).stopped(1)
        val back = s.cleared().undone()
        assertEquals(12, back.total)
        assertEquals(5, back.modifier)
        // 平时加减的数不跟着撤
        assertEquals(6, s.add(DieKind.D4).changeModifier(1).undone().modifier)
        // 没什么可清的时候不算一步
        assertFalse(DiceUiState().cleared().canUndo)
    }

    @Test
    fun `undo while rolling stops at the last seen result`() {
        val s = state(DieKind.D6).thrown(null, 1f, Rolls(3)).stopped(1)
        val again = s.thrown(null, 1f, Rolls(0)).thrown(null, 1f, Rolls(1))
        val back = again.undone()
        assertEquals(DicePhase.RESTING, back.phase)
        assertEquals(4, back.total)
        assertEquals(back, back.stopped(3))
    }

    @Test
    fun `holding is not a step`() {
        var s = state(DieKind.D6).thrown(null, 1f, Rolls(3)).stopped(1).add(DieKind.D6)
        s = s.toggleHeld(s.dice[0].id).undone()
        assertEquals(1, s.dice.size)
        assertTrue(s.dice[0].held)
    }

    @Test
    fun `the page opens with nothing to undo`() {
        assertFalse(DiceUiState.restore("0,3,0,0,0,0,0", 2, DicePick.SUM).canUndo)
        var s = DiceUiState()
        repeat(DiceUiState.MAX_STEPS + 20) { s = s.add(DieKind.D6).let { t -> t.remove(t.dice[0].id) } }
        repeat(DiceUiState.MAX_STEPS) { s = s.undone() }
        assertFalse(s.canUndo)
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
        assertEquals(DiceMath.MAX_DICE, DiceUiState.restore("99,99,0,0,0,0,0", 0, DicePick.SUM).dice.size)
        // 清空了就是空的，不会又变回两颗
        assertTrue(DiceUiState.restore(DiceUiState().savedDice(), 0, DicePick.SUM).dice.isEmpty())
    }
}
