package dev.toolbox.feature.colortemp

import dev.toolbox.core.source.SensorUnavailable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorTempRecordingTest {

    private val columns = ColorTempRecording.COLUMNS

    @Test
    fun columnKeysAreValidAndUnique() {
        val keys = columns.map { it.key }
        assertEquals(listOf("cct", "duv", "lux", "method"), keys)
        keys.forEach { assertTrue(it, it.matches(Regex("[a-z0-9_]+"))) }
        assertEquals(keys.size, keys.toSet().size)
        assertEquals("K", columns[0].unit)
        assertEquals("lx", columns[2].unit)
        // 编码表写在列名里
        assertTrue(columns[3].label.contains("1 =") && columns[3].label.contains("2 ="))
    }

    @Test
    fun fillMapsAnEstimateToOneRow() {
        val row = DoubleArray(columns.size)
        ColorTempRecording.fill(row, 5240.0, 0.0031, 318f, CctMethod.AWB_NEUTRAL)
        assertEquals(5240.0, row[0], 0.0)
        assertEquals(0.0031, row[1], 0.0)
        assertEquals(318.0, row[2], 0.0)
        assertEquals(ColorTempRecording.METHOD_AWB_NEUTRAL, row[3], 0.0)

        ColorTempRecording.fill(row, 2700.0, -0.001, 12.5f, CctMethod.DAYLIGHT_PRESET)
        assertEquals(ColorTempRecording.METHOD_DAYLIGHT_PRESET, row[3], 0.0)
        assertEquals(12.5, row[2], 0.0)
    }

    @Test
    fun missingLuxIsNaNNotZeroOrPrevious() {
        val row = DoubleArray(columns.size)
        ColorTempRecording.fill(row, 5000.0, 0.0, 300f, CctMethod.AWB_NEUTRAL)
        ColorTempRecording.fill(row, 5000.0, 0.0, null, CctMethod.AWB_NEUTRAL)
        assertTrue(row[2].isNaN())
        ColorTempRecording.fill(row, 5000.0, 0.0, Float.NaN, CctMethod.AWB_NEUTRAL)
        assertTrue(row[2].isNaN())
    }

    @Test
    fun nonFiniteEstimatesAndUnknownMethodAreNaN() {
        val row = DoubleArray(columns.size)
        ColorTempRecording.fill(row, Double.POSITIVE_INFINITY, Double.NaN, 1f, null)
        assertTrue(row[0].isNaN())
        assertTrue(row[1].isNaN())
        assertTrue(row[3].isNaN())
        assertTrue(ColorTempRecording.methodCode(CctMethod.UNSUPPORTED).isNaN())
    }

    @Test
    fun canRecordOnlyWithAnOpenCameraThatCanEstimate() {
        assertFalse(ColorTempUiState().canRecord)
        assertFalse(ColorTempUiState(method = CctMethod.AWB_NEUTRAL, cameraOpen = false).canRecord)
        assertFalse(ColorTempUiState(method = CctMethod.UNSUPPORTED, cameraOpen = true).canRecord)
        assertFalse(ColorTempUiState(method = null, cameraOpen = true).canRecord)
        assertTrue(ColorTempUiState(method = CctMethod.AWB_NEUTRAL, cameraOpen = true).canRecord)
        assertTrue(ColorTempUiState(method = CctMethod.DAYLIGHT_PRESET, cameraOpen = true).canRecord)
        // 用传感器时不看相机
        assertTrue(ColorTempUiState(method = CctMethod.SENSOR).canRecord)
        assertFalse(ColorTempUiState(method = CctMethod.SENSOR, trouble = SensorUnavailable.REGISTER_FAILED).canRecord)
    }
}
