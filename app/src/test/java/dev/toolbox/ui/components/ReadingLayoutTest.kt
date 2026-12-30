package dev.toolbox.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingLayoutTest {

    @Test
    fun `angle units hug the number`() {
        assertTrue(ReadingUnits.attachesToNumber("°"))
        assertTrue(ReadingUnits.attachesToNumber("′"))
        assertTrue(ReadingUnits.attachesToNumber("″"))
    }

    @Test
    fun `spaced units keep their gap`() {
        listOf("°C", "m/s²", "lx", "hPa", "μT", "dBFS", "%", "K", "Hz").forEach {
            assertFalse(it, ReadingUnits.attachesToNumber(it))
        }
    }
}
