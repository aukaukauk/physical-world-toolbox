package dev.toolbox.feature.inputtest

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyTrackerTest {

    @Test
    fun `three down one up one down`() {
        val k = KeyTracker()
        k.down(KeyEvent.KEYCODE_A, 30, "A")
        k.down(KeyEvent.KEYCODE_S, 31, "S")
        k.down(KeyEvent.KEYCODE_D, 32, "D")
        k.up(KeyEvent.KEYCODE_S, 31)
        k.down(KeyEvent.KEYCODE_F, 33, "F")
        assertEquals(listOf("A", "D", "F"), k.pressed.map { it.name })
        assertEquals(3, k.maxSimultaneous)
        assertEquals(4, k.seen.size)
    }

    @Test
    fun `a repeated down does not count twice`() {
        val k = KeyTracker()
        k.down(KeyEvent.KEYCODE_A, 30, "A")
        k.down(KeyEvent.KEYCODE_A, 30, "A")
        assertEquals(1, k.pressed.size)
        assertEquals(1, k.maxSimultaneous)
        assertEquals(1, k.log.size)
    }

    @Test
    fun `unknown key codes are told apart by scan code`() {
        val k = KeyTracker()
        k.down(KeyEvent.KEYCODE_UNKNOWN, 120, "")
        k.down(KeyEvent.KEYCODE_UNKNOWN, 121, "")
        assertEquals(2, k.pressed.size)
        k.up(KeyEvent.KEYCODE_UNKNOWN, 120)
        assertEquals(listOf(121), k.pressed.map { it.scanCode })
    }

    @Test
    fun `keys without a scan code are told apart by key code`() {
        val k = KeyTracker()
        k.down(KeyEvent.KEYCODE_DPAD_LEFT, 0, "DPAD_LEFT")
        k.down(KeyEvent.KEYCODE_DPAD_UP, 0, "DPAD_UP")
        assertEquals(2, k.pressed.size)
        assertTrue(k.isPressed(KeyEvent.KEYCODE_DPAD_UP))
        k.up(KeyEvent.KEYCODE_DPAD_UP, 0)
        assertFalse(k.isPressed(KeyEvent.KEYCODE_DPAD_UP))
        assertTrue(k.wasSeen(KeyEvent.KEYCODE_DPAD_UP))
    }

    @Test
    fun `an up without a down is not logged`() {
        val k = KeyTracker()
        k.up(KeyEvent.KEYCODE_A, 30)
        assertTrue(k.log.isEmpty())
    }

    @Test
    fun `the log keeps the last twelve events newest first`() {
        val k = KeyTracker()
        repeat(10) { i ->
            k.down(KeyEvent.KEYCODE_A + i, 30 + i, "K$i")
            k.up(KeyEvent.KEYCODE_A + i, 30 + i)
        }
        val log = k.log
        assertEquals(12, log.size)
        assertEquals(KeyLogEntry(down = false, key = KeyRecord(KeyEvent.KEYCODE_A + 9, 39, "K9")), log.first())
        assertEquals(KeyLogEntry(down = true, key = KeyRecord(KeyEvent.KEYCODE_A + 4, 34, "K4")), log.last())
    }

    @Test
    fun `a press remembers the keys that were already held`() {
        val k = KeyTracker()
        k.down(KeyEvent.KEYCODE_CTRL_LEFT, 29, "CTRL_LEFT")
        k.down(KeyEvent.KEYCODE_SHIFT_LEFT, 42, "SHIFT_LEFT")
        k.down(KeyEvent.KEYCODE_A, 30, "A")
        k.up(KeyEvent.KEYCODE_A, 30)
        assertTrue(k.log[0].held.isEmpty())
        assertEquals(listOf("CTRL_LEFT", "SHIFT_LEFT"), k.log[1].held.map { it.name })
        assertTrue(k.log.last().held.isEmpty())
    }

    @Test
    fun `unknown key codes do not light the drawing`() {
        val k = KeyTracker()
        k.down(KeyEvent.KEYCODE_UNKNOWN, 120, "")
        k.down(KeyEvent.KEYCODE_A, 30, "A")
        k.down(KeyEvent.KEYCODE_B, 48, "B")
        k.up(KeyEvent.KEYCODE_B, 48)
        val view = InputTestSession.keysView(k, emptyList())
        assertEquals(setOf(KeyEvent.KEYCODE_A), view.pressedCodes)
        assertEquals(setOf(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_B), view.seenCodes)
        assertEquals(2, view.pressedCount)
    }

    @Test
    fun `clearing pressed keys keeps the maximum`() {
        val k = KeyTracker()
        k.down(KeyEvent.KEYCODE_A, 30, "A")
        k.down(KeyEvent.KEYCODE_S, 31, "S")
        k.clearPressed()
        assertEquals(0, k.pressed.size)
        assertEquals(2, k.maxSimultaneous)
        assertEquals(2, k.seen.size)
        // 松开事件到了也不再记一笔
        k.up(KeyEvent.KEYCODE_A, 30)
        assertEquals(2, k.log.size)
    }

    @Test
    fun `clearing the history keeps keys that are still held`() {
        val k = KeyTracker()
        k.down(KeyEvent.KEYCODE_A, 30, "A")
        k.down(KeyEvent.KEYCODE_S, 31, "S")
        k.up(KeyEvent.KEYCODE_S, 31)
        k.clearHistory()
        assertEquals(listOf("A"), k.seen.map { it.name })
        assertEquals(1, k.maxSimultaneous)
        assertTrue(k.log.isEmpty())
        assertTrue(k.isPressed(KeyEvent.KEYCODE_A))
    }

    @Test
    fun `every key of a full size keyboard is kept`() {
        val k = KeyTracker()
        // 108 键键盘：每个键一个扫描码
        repeat(108) { i ->
            k.down(KeyEvent.KEYCODE_UNKNOWN, 1 + i, "")
            k.up(KeyEvent.KEYCODE_UNKNOWN, 1 + i)
        }
        assertEquals(108, k.seen.size)
        assertEquals(108, InputTestSession.keysView(k, emptyList()).chips.size)
        assertEquals(108, InputTestSession.keysView(k, emptyList()).seenCount)
    }

    @Test
    fun `seen keys stop at the limit`() {
        val k = KeyTracker(maxSeen = 5)
        repeat(8) { i ->
            k.down(KeyEvent.KEYCODE_A + i, 30 + i, "K$i")
            k.up(KeyEvent.KEYCODE_A + i, 30 + i)
        }
        assertEquals(5, k.seen.size)
    }

    @Test
    fun `recent keys are newest first without repeats`() {
        val t = KeyTracker()
        for (code in listOf(1, 2, 1, 3)) {
            t.down(code, 0, "K$code")
            t.up(code, 0)
        }
        assertEquals(listOf(3, 1, 2), t.recent.map { it.code })
        for (code in 10..40) {
            t.down(code, 0, "K$code")
            t.up(code, 0)
        }
        assertEquals(KeyTracker.RECENT_SIZE, t.recent.size)
        t.down(50, 0, "K50")
        t.clearHistory()
        assertEquals(listOf(50), t.recent.map { it.code })
    }
}
