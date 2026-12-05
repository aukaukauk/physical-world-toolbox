package dev.toolbox.feature.mains

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MainsRecordingTest {

    private val keyPattern = Regex("[a-z0-9_]+")

    @Test
    fun `column keys are valid and unique`() {
        val keys = MainsRecording.COLUMNS.map { it.key }
        assertTrue(keys.all { keyPattern.matches(it) })
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(MainsRecording.COLUMNS.all { it.label.isNotBlank() })
    }

    @Test
    fun `an estimate fills every column`() {
        val row = DoubleArray(MainsRecording.COLUMNS.size)
        MainsRecording.fill(MainsEstimate(49.987, MainsQuality.GOOD, listOf(2, 4, 6), 27.5, 3), 50, row)
        val byKey = MainsRecording.COLUMNS.map { it.key }.zip(row.toList()).toMap()
        assertEquals(49.987, byKey.getValue("mains_hz"), 0.0)
        assertEquals(27.5, byKey.getValue("snr_db"), 0.0)
        assertEquals(3.0, byKey.getValue("lines"), 0.0)
        assertEquals(50.0, byKey.getValue("nominal_hz"), 0.0)
    }

    @Test
    fun `a second without an estimate leaves the frequency empty`() {
        val row = DoubleArray(MainsRecording.COLUMNS.size) { 7.0 }
        MainsRecording.fill(null, 60, row)
        assertTrue(row[0].isNaN())
        assertTrue(row[1].isNaN())
        assertEquals(0.0, row[2], 0.0)
        assertEquals(60.0, row[3], 0.0)
    }
}
