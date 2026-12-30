package dev.toolbox.feature.home

import org.junit.Assert.assertEquals
import org.junit.Test

class TabReadingsTest {

    private var active = true
    private var live = ""
    private val readings = TabReadings("—", { active }, { it.isNotEmpty() }) { live }

    @Test
    fun `follows the live reading while shown`() {
        assertEquals("—", readings())
        live = "1"
        assertEquals("1", readings())
        live = "2"
        assertEquals("2", readings())
    }

    @Test
    fun `hidden tab keeps the last reading and does not read the live one`() {
        live = "1"
        readings()
        active = false
        live = "2"
        assertEquals("1", readings())
    }

    @Test
    fun `coming back keeps the old reading until a new one arrives`() {
        live = "1"
        readings()
        active = false
        readings()
        active = true
        live = ""
        assertEquals("1", readings())
        live = "3"
        assertEquals("3", readings())
    }
}
