package dev.toolbox.ui.components

import dev.toolbox.core.record.SettingsRecordingPower
import dev.toolbox.core.settings.MemoryAppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RecordStartTest {

    private val settings = MemoryAppSettings()
    private var unrestricted = false
    private val power = SettingsRecordingPower(settings, { unrestricted }, {})
    private val page = RecordStart()
    private var started = 0

    private fun tap() = page.begin(power) { started++ }

    @Test
    fun `a restricted app asks first and only records when told to`() {
        tap()
        assertNotNull(page.waiting)
        assertEquals(0, started)
        page.dismiss()
        page.skip(power, dontRemind = false)
        assertEquals(0, started)
        tap()
        page.skip(power, dontRemind = false)
        page.skip(power, dontRemind = false)
        assertEquals(1, started)
        // 没勾「不再提醒」，下次还问
        tap()
        assertNotNull(page.waiting)
    }

    @Test
    fun `once unrestricted it records at once, and asks again when restricted again`() {
        unrestricted = true
        tap()
        assertNull(page.waiting)
        assertEquals(1, started)
        unrestricted = false
        tap()
        assertNotNull(page.waiting)
        assertEquals(1, started)
    }

    @Test
    fun `do not remind sticks`() {
        tap()
        page.skip(power, dontRemind = true)
        RecordStart().begin(power) { started++ }
        assertEquals(2, started)
    }

    @Test
    fun `without a power check it just records`() {
        page.begin(null) { started++ }
        assertEquals(1, started)
    }
}
