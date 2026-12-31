package dev.toolbox.feature.records

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.source.HardwareInventory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewRecordingTest {

    @Test
    fun `the choices go from every reading to the slowest`() {
        assertTrue(RecordInterval.entries.zipWithNext().all { (a, b) -> a.millis < b.millis })
    }

    @Test
    fun `sensors run five times as fast as rows are written, but at least once a second`() {
        assertNull(NewRecording.periodMicros(RecordInterval.ALL))
        assertEquals(100_000, NewRecording.periodMicros(RecordInterval.HALF_SECOND))
        assertEquals(200_000, NewRecording.periodMicros(RecordInterval.SECOND))
        assertEquals(400_000, NewRecording.periodMicros(RecordInterval.TWO_SECONDS))
        for (interval in RecordInterval.entries.filter { it.millis >= 5_000 }) assertEquals(1_000_000, NewRecording.periodMicros(interval))
    }

    @Test
    fun `every group holds what this phone has, sensors last`() {
        val groups = NewRecording.groups(HardwareInventory.EVERYTHING)
        assertEquals(listOf("LIGHT_COLOR", "SOUND", "MOTION", "POSITION", "WIRELESS", "DEVICE", null), groups.map { it.category?.name })
        val ids = groups.flatMap { it.choices }.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        // 色温要后置色温传感器、激光测距要它自己的传感器，这份清单里都没有
        val tools = groups.flatMap { it.choices }.mapNotNull { it.tool }
        assertEquals(18, tools.size)
        assertFalse(ToolId.COLOR_TEMPERATURE in tools || ToolId.LASER_DISTANCE in tools)

        val poor = NewRecording.groups(HardwareInventory(setOf(Hardware.LIGHT)))
        assertEquals(listOf(Category.LIGHT_COLOR, null), poor.map { it.category }.filter { it != Category.DEVICE && it != Category.WIRELESS })
        assertFalse(poor.flatMap { it.choices }.any { it.tool == ToolId.GPS || it.tool == ToolId.SOUND_LEVEL })
    }

    @Test
    fun `tools that need a permission ask for it`() {
        val asks = NewRecording.groups(HardwareInventory.EVERYTHING).flatMap { it.choices }.filter { it.permission != null }.groupBy { it.permission }
        assertEquals(
            setOf(AppPermission.MICROPHONE, AppPermission.LOCATION_PRECISE, AppPermission.ACTIVITY_RECOGNITION, AppPermission.NEARBY_DEVICES), asks.keys,
        )
        assertEquals(3, asks[AppPermission.MICROPHONE]!!.size)
    }

    @Test
    fun `long selections are cut short in the name`() {
        val many = "%1\$s等 %2\$d 项"
        assertEquals("甲、乙、丙、丁", NewRecording.name(listOf("甲", "乙", "丙", "丁"), many))
        assertEquals("甲、乙、丙等 5 项", NewRecording.name(listOf("甲", "乙", "丙", "丁", "戊"), many))
    }

    @Test
    fun `记得稀时少读几次，最慢十秒一次`() {
        assertEquals(250L, NewRecording.pollMillis(RecordInterval.ALL, 250))
        assertEquals(250L, NewRecording.pollMillis(RecordInterval.SECOND, 250))
        assertEquals(2_000L, NewRecording.pollMillis(RecordInterval.TEN_SECONDS, 250))
        assertEquals(10_000L, NewRecording.pollMillis(RecordInterval.TEN_MINUTES, 250))
    }
}
