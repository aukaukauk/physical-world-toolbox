package dev.toolbox.core.settings

import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.source.HardwareInventory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppPreferencesTest {

    private val everything = HardwareInventory.EVERYTHING
    private val noIr = HardwareInventory(everything.present - Hardware.CONSUMER_IR)
    private val remote = ToolCatalog[ToolId.IR_REMOTE]

    @Test
    fun `a tool shows when the phone can run it and the user kept it`() {
        assertTrue(AppPreferences().shows(remote, everything))
        assertFalse(AppPreferences().shows(remote, noIr))
        assertTrue(AppPreferences(showUnsupported = true).shows(remote, noIr))
        assertFalse(AppPreferences(showUnsupported = true).withTool(ToolId.IR_REMOTE, false).shows(remote, everything))
    }

    @Test
    fun `turning a tool off and on again leaves nothing behind`() {
        val off = AppPreferences().withTool(ToolId.DICE, false)
        assertEquals(setOf(ToolId.DICE), off.hiddenTools)
        assertEquals(AppPreferences(), off.withTool(ToolId.DICE, true))
    }

    @Test
    fun `the hardware check cannot be turned off`() {
        assertEquals(AppPreferences(), AppPreferences().withTool(ToolId.HARDWARE_CHECK, false))
    }

    @Test
    fun `updates reach the flow`() {
        val settings = MemoryAppSettings()
        settings.update { it.copy(highContrast = true) }
        settings.update { it.copy(haptics = false) }
        settings.update { it.copy(reducedMotion = true) }
        settings.update { it.copy(rememberOptions = false) }
        assertEquals(AppPreferences(highContrast = true, haptics = false, reducedMotion = true, rememberOptions = false), settings.preferences.value)
    }
}
