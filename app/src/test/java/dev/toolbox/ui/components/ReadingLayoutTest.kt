package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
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
        listOf("°C", "m/s²", "lux", "hPa", "μT", "dBFS", "%", "K", "Hz").forEach {
            assertFalse(it, ReadingUnits.attachesToNumber(it))
        }
    }

    @Test
    fun `axis value column only grows`() {
        assertEquals(120, axisValueWidth(0, listOf(90, 120, 100)))
        // 位数变少了，宽度不缩
        assertEquals(120, axisValueWidth(120, listOf(80, 85, 90)))
        assertEquals(150, axisValueWidth(120, listOf(150)))
        assertEquals(40, axisValueWidth(40, emptyList()))
    }
}
