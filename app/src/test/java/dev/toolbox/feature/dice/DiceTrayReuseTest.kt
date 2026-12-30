package dev.toolbox.feature.dice

import androidx.compose.ui.geometry.Offset
import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiceTrayReuseTest {
    @Test
    fun drawAndPickStayStableOnTiesAndRemoval() = runTest {
        val tray = DiceTrayState(1080f, 1580f, 100f, 80f, Random(69))
        val state = DiceUiState(List(12) { TrayDie(it, DieKind.D6) })
        tray.start(state)
        val rng = Random(59)
        repeat(50) {
            for (p in tray.pieces) p.body.y = rng.nextInt(4).toFloat()
            assertEquals(tray.pieces.sortedBy { it.body.y }, tray.drawOrder())
        }
        tray.pieces.forEach { it.body.x = 360f; it.body.y = 500f }
        assertEquals(0, tray.dieAt(Offset(360f, 500f), 80f))
        tray.follow(state.remove(0), false) {}
        assertEquals(1, tray.dieAt(Offset(360f, 500f), 80f))
        assertEquals(null, tray.dieAt(Offset.Zero, 80f))
    }

    @Test
    fun positionsAreKeptForUndoButNotForever() {
        var state = DiceUiState().add(DieKind.D6)
        repeat(DiceUiState.MAX_STEPS + 5) {
            state = state.thrown(0f, 1f).decided { 2 }.stopped(it + 1)
        }
        assertFalse(state.canRestoreThrow(0))
        repeat(DiceUiState.MAX_STEPS) {
            assertTrue(state.canRestoreThrow(state.lastThrow!!.number))
            state = state.undone()
        }
        assertTrue(state.canRestoreDie(0))
        repeat(DiceUiState.MAX_STEPS + 1) {
            state = state.cleared().add(DieKind.D6)
        }
        assertFalse(state.canRestoreDie(0))
        assertTrue(state.canRestoreDie(state.dice.single().id))
    }
}
