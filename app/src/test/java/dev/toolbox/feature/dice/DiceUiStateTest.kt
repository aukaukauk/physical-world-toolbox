package dev.toolbox.feature.dice

import dev.toolbox.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DiceUiStateTest {

    @Test
    fun `status label follows the phase and the sensor`() {
        assertEquals(R.string.dice_status_idle, DiceUiState().statusLabel())
        assertEquals(R.string.dice_status_tap, DiceUiState(sensorFailed = true).statusLabel())
        assertEquals(R.string.dice_status_shaking, DiceUiState(phase = DicePhase.SHAKING).statusLabel())
        assertEquals(R.string.dice_status_tumbling, DiceUiState(phase = DicePhase.TUMBLING).statusLabel())
        assertEquals(R.string.dice_status_result, DiceUiState(phase = DicePhase.SETTLED, faces = listOf(3)).statusLabel())
        assertEquals(
            R.string.dice_status_result,
            DiceUiState(phase = DicePhase.SETTLED, faces = listOf(3), sensorFailed = true).statusLabel(),
        )
    }

    @Test
    fun `note explains what to do and then shows the result`() {
        assertEquals(DiceNote.Text(R.string.dice_hint_idle), DiceUiState().note())
        assertEquals(DiceNote.Text(R.string.dice_hint_tap_only), DiceUiState(sensorFailed = true).note())
        assertEquals(DiceNote.Text(R.string.dice_hint_idle), DiceUiState(phase = DicePhase.SHAKING).note())
        assertEquals(DiceNote.Text(R.string.dice_hint_tumbling), DiceUiState(phase = DicePhase.TUMBLING).note())
        assertEquals(
            DiceNote.Terms("4 + 2 + 6"),
            DiceUiState(count = 3, phase = DicePhase.SETTLED, faces = listOf(4, 2, 6)).note(),
        )
        assertEquals(DiceNote.KindName(DieKind.D6), DiceUiState(phase = DicePhase.SETTLED, faces = listOf(5)).note())
        assertEquals(
            DiceNote.KindName(DieKind.COIN),
            DiceUiState(kind = DieKind.COIN, phase = DicePhase.SETTLED, faces = listOf(2)).note(),
        )
    }

    @Test
    fun `coin faces map to heads and tails`() {
        assertEquals(R.string.dice_heads, DiceUiState.coinFace(1))
        assertEquals(R.string.dice_tails, DiceUiState.coinFace(2))
    }

    @Test
    fun `history value shows heads and tails for a coin and the sum for dice`() {
        assertEquals(DiceValue.Face(R.string.dice_heads), DiceRoll(1, DieKind.COIN, listOf(1)).historyValue())
        assertEquals(DiceValue.Face(R.string.dice_tails), DiceRoll(2, DieKind.COIN, listOf(2)).historyValue())
        assertEquals(DiceValue.Number("6"), DiceRoll(3, DieKind.D6, listOf(4, 2)).historyValue())
        assertEquals(DiceValue.Number("17"), DiceRoll(4, DieKind.D20, listOf(17)).historyValue())
        assertNull(DiceRoll(5, DieKind.COIN, emptyList()).historyValue())
        assertNull(DiceRoll(6, DieKind.D6, emptyList()).historyValue())
        // 各自的点数只在几个骰子时写在标签下面
        assertEquals("4 + 2", DiceRoll(3, DieKind.D6, listOf(4, 2)).historyDetail())
        assertNull(DiceRoll(4, DieKind.D20, listOf(17)).historyDetail())
        assertNull(DiceRoll(1, DieKind.COIN, listOf(1)).historyDetail())
        assertNull(DiceRoll(6, DieKind.D6, emptyList()).historyDetail())
    }

    @Test
    fun `history value of many dice is only the total so it never gets cut off`() {
        // 六个 D100 的明细写成一行要三十多个字符，历史行右边放不下，只写总和
        val roll = DiceRoll(12, DieKind.D100, listOf(37, 82, 5, 91, 64, 100))
        assertEquals(DiceValue.Number("379"), roll.historyValue())
        assertEquals("37 + 82 + 5 + 91 + 64 + 100", roll.historyDetail())
    }

    private fun ui(session: DiceSession) = DiceUiState.from(session, available = true, sensorFailed = false)

    @Test
    fun `every result is spoken with its own number even when the faces repeat`() {
        val first = DiceSession(kind = DieKind.COIN).settled(listOf(1))
        val second = first.tumbling(null, null).settled(listOf(1))
        assertEquals(ui(first).faces, ui(second).faces)
        assertEquals(1, ui(first).spokenNumber())
        assertEquals(2, ui(second).spokenNumber())
    }

    @Test
    fun `spoken number is there only while a result is shown and drops when cleared`() {
        val settled = DiceSession().settled(listOf(3)).settled(listOf(5))
        assertEquals(2, ui(settled).spokenNumber())
        // 清空后读数区还是这个结果，但已掷归零了，不再说它是第几次
        val cleared = ui(settled.cleared())
        assertEquals(DicePhase.SETTLED, cleared.phase)
        assertEquals(listOf(5), cleared.faces)
        assertNull(cleared.spokenNumber())
        assertNull(ui(settled.shaking()).spokenNumber())
        assertNull(ui(settled.tumbling(null, 600L)).spokenNumber())
        assertNull(ui(settled.withKind(DieKind.D20)).spokenNumber())
        assertNull(ui(settled.withCount(2)).spokenNumber())
        assertNull(ui(DiceSession()).spokenNumber())
        // 清空以后再出的结果从 1 数起，和历史编号一样
        assertEquals(1, ui(settled.cleared().settled(listOf(4))).spokenNumber())
    }

    @Test
    fun `the first result after clearing one roll is spoken differently from the kept one`() {
        // 只掷了一次就清空，下一次又是第 1 次；同一面朝上时念的话也得不一样，读屏才会念
        val kept = ui(DiceSession(kind = DieKind.COIN).settled(listOf(1)).cleared())
        val next = ui(DiceSession(kind = DieKind.COIN).settled(listOf(1)).cleared().settled(listOf(1)))
        assertEquals(kept.faces, next.faces)
        assertEquals(DicePhase.SETTLED, kept.phase)
        assertEquals(DicePhase.SETTLED, next.phase)
        assertNull(kept.spokenNumber())
        assertEquals(1, next.spokenNumber())
    }

    @Test
    fun `count stepper is locked for a coin and stops at the ends`() {
        val coin = DiceUiState(kind = DieKind.COIN, count = 4)
        assertEquals(1, coin.shownCount)
        assertFalse(coin.canDecreaseCount)
        assertFalse(coin.canIncreaseCount)
        val one = DiceUiState(count = 1)
        assertFalse(one.canDecreaseCount)
        assertTrue(one.canIncreaseCount)
        val six = DiceUiState(count = 6)
        assertTrue(six.canDecreaseCount)
        assertFalse(six.canIncreaseCount)
    }

    @Test
    fun `rolling covers shaking and tumbling only`() {
        assertFalse(DiceUiState().rolling)
        assertTrue(DiceUiState(phase = DicePhase.SHAKING).rolling)
        assertTrue(DiceUiState(phase = DicePhase.TUMBLING).rolling)
        assertFalse(DiceUiState(phase = DicePhase.SETTLED).rolling)
    }

    @Test
    fun `settling records history newest first and counts rolls`() {
        val first = DiceSession(count = 2).tumbling(8f, 1080L).settled(listOf(4, 2))
        assertEquals(DicePhase.SETTLED, first.phase)
        assertEquals(listOf(4, 2), first.faces)
        assertEquals(listOf(DiceRoll(1, DieKind.D6, listOf(4, 2))), first.history)
        assertEquals(1, first.rollCount)
        assertEquals(8f, first.intensity)
        assertEquals(1080L, first.tumbleMillis)
        val second = first.withKind(DieKind.D20).settled(listOf(17))
        assertEquals(listOf(2, 1), second.history.map { it.number })
        assertEquals(DieKind.D20, second.history.first().kind)
    }

    @Test
    fun `history keeps the newest fifty`() {
        var s = DiceSession()
        repeat(60) { s = s.settled(listOf(it % 6 + 1)) }
        assertEquals(DiceSession.MAX_HISTORY, s.history.size)
        assertEquals(60, s.history.first().number)
        assertEquals(11, s.history.last().number)
        assertEquals(60, s.rollCount)
    }

    @Test
    fun `clearing empties history and resets the count`() {
        val s = DiceSession().settled(listOf(3)).settled(listOf(5)).cleared()
        assertEquals(emptyList<DiceRoll>(), s.history)
        assertEquals(0, s.rollCount)
        assertEquals(1, s.settled(listOf(2)).history.single().number)
    }

    @Test
    fun `changing kind or count goes back to idle and a coin keeps one`() {
        val settled = DiceSession(count = 3).settled(listOf(1, 2, 3))
        val d20 = settled.withKind(DieKind.D20)
        assertEquals(DicePhase.IDLE, d20.phase)
        assertNull(d20.faces)
        assertEquals(3, d20.effectiveCount)
        assertSame(settled, settled.withKind(DieKind.D6))

        val coin = settled.withKind(DieKind.COIN)
        assertEquals(1, coin.effectiveCount)
        assertSame(coin, coin.withCount(5))
        assertEquals(3, coin.withKind(DieKind.D6).effectiveCount)

        val more = settled.withCount(4)
        assertEquals(DicePhase.IDLE, more.phase)
        assertEquals(4, more.count)
        assertSame(settled, settled.withCount(3))
        assertEquals(6, DiceSession(count = 6).withCount(7).count)
        assertEquals(1, DiceSession(count = 1).withCount(0).count)
    }

    @Test
    fun `ui state copies the session`() {
        val session = DiceSession(kind = DieKind.D8, count = 2).tumbling(5f, 720L).showing(listOf(3, 8))
        val ui = DiceUiState.from(session, available = true, sensorFailed = true)
        assertEquals(DieKind.D8, ui.kind)
        assertEquals(2, ui.count)
        assertEquals(DicePhase.TUMBLING, ui.phase)
        assertEquals(listOf(3, 8), ui.faces)
        assertEquals(5f, ui.intensity)
        assertEquals(720L, ui.tumbleMillis)
        assertTrue(ui.sensorFailed)
        assertTrue(ui.available)
    }
}
