package dev.toolbox.feature.settings

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.feature.home.LiveTile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsModelTest {

    private val everything = HardwareInventory.EVERYTHING
    private val noIr = HardwareInventory(everything.present - Hardware.CONSUMER_IR)

    private fun ids(state: VisibleToolsUiState) = state.groups.flatMap { it.tools }.map { it.tool.id }

    @Test
    fun `the first page counts the tools that show`() {
        val prefs = AppPreferences(hiddenTools = setOf(ToolId.DICE))
        val state = SettingsUiState.of(prefs, ToolCatalog, noIr, LiveTile.entries)
        assertEquals(ToolCatalog.all.size, state.totalTools)
        // 红外发射、红外快门缺硬件，骰子是自己关的
        assertEquals(ToolCatalog.all.size - 3, state.shownTools)
    }

    @Test
    fun `every tool but the hardware check can be switched`() {
        val state = VisibleToolsUiState.of(AppPreferences(), ToolCatalog, everything)
        assertEquals(ToolCatalog.all.map { it.id }.toSet() - ToolId.HARDWARE_CHECK, ids(state).toSet())
        assertEquals(ids(state).size, ids(state).toSet().size)
        assertEquals(Category.entries, state.groups.map { it.category })
        assertEquals(0, state.unsupported)
    }

    @Test
    fun `unsupported tools are listed only when they show`() {
        val hidden = VisibleToolsUiState.of(AppPreferences(), ToolCatalog, noIr)
        assertEquals(2, hidden.unsupported)
        assertFalse(ToolId.IR_REMOTE in ids(hidden))
        assertTrue(ToolId.IR_REMOTE in ids(VisibleToolsUiState.of(AppPreferences(showUnsupported = true), ToolCatalog, noIr)))
    }

    @Test
    fun `a hidden tool stays in the list with its switch off`() {
        val state = VisibleToolsUiState.of(AppPreferences(hiddenTools = setOf(ToolId.DICE)), ToolCatalog, everything)
        assertEquals(listOf(ToolId.DICE), state.groups.flatMap { it.tools }.filter { !it.shown }.map { it.tool.id })
    }

    @Test
    fun `the first screen of tools is the top of the whole list`() {
        val state = VisibleToolsUiState.of(AppPreferences(), ToolCatalog, everything)
        val all = ids(state)
        for (rows in listOf(1, 7, 19, all.size - 1)) {
            val first = state.firstGroups(rows)
            assertEquals(all.take(rows), first.flatMap { it.tools }.map { it.tool.id })
            assertTrue(first.none { it.tools.isEmpty() })
        }
        assertEquals(state.groups, state.firstGroups(all.size))
        assertEquals(state.groups, state.firstGroups(1_000))
    }

    @Test
    fun `the first screen of a licence ends with a whole paragraph`() {
        val text = listOf("aaaa", "bb", "cccccc", "d")
        assertEquals(listOf("aaaa"), LicenseLayout.first(text, 1))
        assertEquals(listOf("aaaa"), LicenseLayout.first(text, 4))
        assertEquals(listOf("aaaa", "bb"), LicenseLayout.first(text, 5))
        assertEquals(text, LicenseLayout.first(text, 13))
        assertEquals(text, LicenseLayout.first(text, 100))
        assertTrue(LicenseLayout.first(emptyList(), 100).isEmpty())
    }

    @Test
    fun `licence text is joined into paragraphs`() {
        val text = "TITLE\r\n-----\r\n\r\nfirst line\r\n  second line\r\n\r\n\r\nnext"
        assertEquals(listOf("TITLE", "first line second line", "next"), LicenseLayout.paragraphs(text))
    }

    @Test
    fun `the bundled licences are complete`() {
        fun raw(name: String) = File("src/main/res/raw/$name.txt").readText()
        assertTrue("END OF TERMS AND CONDITIONS" in raw("license_apache"))
        assertTrue("NOTICES FOR BARCODE4J" in raw("license_zxing") && "END OF TERMS AND CONDITIONS" in raw("license_zxing"))
        assertTrue("SIL OPEN FONT LICENSE Version 1.1" in raw("license_ofl"))
        assertTrue(raw("license_unicode").trim().endsWith("authorization of the copyright holder."))
    }
}
