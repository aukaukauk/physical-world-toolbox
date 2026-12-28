package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NumberPadStateTest {
    private val committed = mutableListOf<String>()

    private fun opened() = NumberPadState().apply { open("hz", NumberEntry("440")) { committed += it.text } }

    @Test
    fun `finishing hands over what was typed, once`() {
        val pad = opened()
        pad.type { it.digit(1).digit(2) }
        pad.finish()
        assertFalse(pad.isOpen)
        pad.finish()
        assertEquals(listOf("12"), committed)
    }

    @Test
    fun `finishing untouched or cancelling changes nothing`() {
        opened().finish()
        opened().apply { type { it.digit(1) } }.close()
        assertEquals(emptyList<String>(), committed)
    }
}
