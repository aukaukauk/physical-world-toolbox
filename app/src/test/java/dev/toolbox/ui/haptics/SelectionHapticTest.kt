package dev.toolbox.ui.haptics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionHapticTest {

    @Test
    fun tapThenAcceptedSelectionFires() {
        val h = SelectionHaptic()
        h.noteTap(2, 0)
        assertTrue(h.consume(2))
    }

    @Test
    fun tappingTheSelectedOneDoesNotFire() {
        val h = SelectionHaptic()
        h.noteTap(1, 1)
        assertFalse(h.consume(1))
    }

    @Test
    fun selectionChangedWithoutATapDoesNotFire() {
        assertFalse(SelectionHaptic().consume(1))
    }

    @Test
    fun forgetDropsThePendingTap() {
        // 拖动选中块松手落位：拖动途中已经振过，选中项随后变成落位的格时不再振
        val h = SelectionHaptic()
        h.noteTap(1, 0)
        h.forget()
        assertFalse(h.consume(1))
    }

    @Test
    fun forgetAlsoClearsARejectedTap() {
        // 点了第 2 格被页面拒绝（选中项没变，记下的点击一直留着），后来拖到第 2 格落位：不补振
        val h = SelectionHaptic()
        h.noteTap(2, 0)
        h.forget()
        assertFalse(h.consume(2))
    }
}
