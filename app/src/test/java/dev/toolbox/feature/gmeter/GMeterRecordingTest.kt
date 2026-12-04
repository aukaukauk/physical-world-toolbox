package dev.toolbox.feature.gmeter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GMeterRecordingTest {

    private val keyPattern = Regex("[a-z0-9_]+")

    @Test
    fun columnKeysAreValidAndUnique() {
        val keys = GMeterRecording.COLUMNS.map { it.key }
        assertTrue(keys.all { keyPattern.matches(it) })
        assertEquals(keys.size, keys.toSet().size)
        assertTrue(GMeterRecording.COLUMNS.all { it.label.isNotBlank() })
    }

    @Test
    fun rowMapsAxesToTheirColumnsInG() {
        val row = DoubleArray(GMeterRecording.COLUMNS.size)
        val g = GMeterMath.STANDARD_GRAVITY
        // x 向右 0.5 g、y 朝顶边 −0.25 g、z 出屏幕 1 g
        GMeterRecording.fill(floatArrayOf(0.5f * g, -0.25f * g, g), maximumRange = 8 * g, out = row)
        val byKey = GMeterRecording.COLUMNS.map { it.key }.zip(row.toList()).toMap()
        assertEquals(-0.25, byKey.getValue("longitudinal_g"), 1e-6)
        assertEquals(0.5, byKey.getValue("lateral_g"), 1e-6)
        assertEquals(1.0, byKey.getValue("vertical_g"), 1e-6)
        assertEquals(Math.sqrt(0.25 + 0.0625 + 1.0), byKey.getValue("total_g"), 1e-5)
        assertEquals(0.0, byKey.getValue("saturated"), 0.0)
    }

    @Test
    fun saturationIsFlaggedAndUnknownRangeIsEmpty() {
        val row = DoubleArray(GMeterRecording.COLUMNS.size)
        val reading = floatArrayOf(39.5f, 0f, 0f)
        GMeterRecording.fill(reading, maximumRange = 39.2f, out = row)
        assertEquals(1.0, row[4], 0.0)
        GMeterRecording.fill(reading, maximumRange = 0f, out = row)
        assertTrue(row[4].isNaN())
        // 其余各格照常有值
        assertTrue(row.take(4).all { it.isFinite() })
    }

    @Test
    fun invalidReadingGivesAnEmptyRow() {
        val row = DoubleArray(GMeterRecording.COLUMNS.size) { 7.0 }
        GMeterRecording.fill(floatArrayOf(1f, Float.NaN, 2f), maximumRange = 39.2f, out = row)
        assertTrue(row.all { it.isNaN() })
        row.fill(7.0)
        GMeterRecording.fill(floatArrayOf(1f, 2f), maximumRange = 39.2f, out = row)
        assertTrue(row.all { it.isNaN() })
    }
}
