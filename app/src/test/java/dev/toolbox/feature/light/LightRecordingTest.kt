package dev.toolbox.feature.light

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LightRecordingTest {

    @Test
    fun `columns have valid unique keys and units`() {
        val keys = LightRecording.COLUMNS.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(keys.all { Regex("[a-z0-9_]+").matches(it) })
        assertEquals(listOf("lx", "EV"), LightRecording.COLUMNS.map { it.unit })
    }

    @Test
    fun `the back sensor is named in the column and keeps the same keys`() {
        val back = LightRecording.columns(LightSide.BACK)
        assertEquals(LightRecording.COLUMNS, LightRecording.columns(LightSide.FRONT))
        assertEquals(LightRecording.COLUMNS.map { it.key to it.unit }, back.map { it.key to it.unit })
        assertTrue(back.first().label.contains("后置"))
    }

    @Test
    fun `a reading fills every column`() {
        val row = DoubleArray(LightRecording.COLUMNS.size) { -1.0 }
        LightRecording.fill(row, 250f)
        assertEquals(250.0, row[0], 1e-9)
        // EV₁₀₀ = log₂(250 / 2.5) = log₂(100)
        assertEquals(Math.log(100.0) / Math.log(2.0), row[1], 1e-6)
    }

    @Test
    fun `zero lux is recorded but has no EV`() {
        val row = DoubleArray(LightRecording.COLUMNS.size)
        LightRecording.fill(row, 0f)
        assertEquals(0.0, row[0], 0.0)
        assertTrue(row[1].isNaN())
    }

    @Test
    fun `a non-finite reading leaves both cells empty`() {
        val row = DoubleArray(LightRecording.COLUMNS.size)
        LightRecording.fill(row, Float.NaN)
        assertTrue(row.all { it.isNaN() })
        LightRecording.fill(row, Float.POSITIVE_INFINITY)
        assertTrue(row.all { it.isNaN() })
    }
}
