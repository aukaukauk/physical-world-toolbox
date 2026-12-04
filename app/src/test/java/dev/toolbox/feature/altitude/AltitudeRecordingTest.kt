package dev.toolbox.feature.altitude

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AltitudeRecordingTest {
    private val keyPattern = Regex("[a-z0-9_]+")

    @Test
    fun columnKeysAreValidAndUnique() {
        val keys = AltitudeRecording.COLUMNS.map { it.key }
        keys.forEach { assertTrue("非法 key: $it", keyPattern.matches(it)) }
        assertEquals(keys.size, keys.toSet().size)
        AltitudeRecording.COLUMNS.forEach { assertTrue(it.label.isNotBlank()) }
    }

    @Test
    fun referenceIsRecordedAsAColumn() {
        val keys = AltitudeRecording.COLUMNS.map { it.key }
        assertTrue("pressure" in keys)
        assertTrue("altitude" in keys)
        assertTrue("reference" in keys)
        assertEquals("hPa", AltitudeRecording.COLUMNS.first { it.key == "reference" }.unit)
        assertEquals("m", AltitudeRecording.COLUMNS.first { it.key == "altitude" }.unit)
    }

    @Test
    fun fillMatchesColumnsAndUsesReference() {
        val row = DoubleArray(AltitudeRecording.COLUMNS.size)
        AltitudeRecording.fill(row, 1000.0, 1013.25, 0.2)
        assertEquals(1000.0, row[0], 0.0)
        assertEquals(BaroMath.altitude(1000.0, 1013.25)!!, row[1], 1e-9)
        assertEquals(1013.25, row[2], 0.0)
        assertEquals(0.2, row[3], 0.0)

        // 校准改了参考气压：同一个气压换算出的海拔跟着变，参考气压一列也变
        AltitudeRecording.fill(row, 1000.0, 1020.0, 0.2)
        assertEquals(BaroMath.altitude(1000.0, 1020.0)!!, row[1], 1e-9)
        assertEquals(1020.0, row[2], 0.0)
        assertTrue(row[1] > BaroMath.altitude(1000.0, 1013.25)!!)
    }

    @Test
    fun missingValuesAreNaN() {
        val row = DoubleArray(AltitudeRecording.COLUMNS.size) { 7.0 }
        AltitudeRecording.fill(row, 1000.0, 1013.25, null)
        assertTrue(row[3].isNaN())

        AltitudeRecording.fill(row, Double.NaN, 1013.25, Double.POSITIVE_INFINITY)
        assertTrue(row[0].isNaN())
        assertTrue(row[1].isNaN())
        assertEquals(1013.25, row[2], 0.0)
        assertTrue(row[3].isNaN())
    }

    @Test
    fun rowsAreAtMostAboutOneHundredPerSecond() {
        assertTrue(AltitudeRecording.due(null, 0))
        assertFalse(AltitudeRecording.due(0, 0))
        assertFalse(AltitudeRecording.due(0, AltitudeRecording.MIN_ROW_INTERVAL_NANOS - 1))
        assertTrue(AltitudeRecording.due(0, AltitudeRecording.MIN_ROW_INTERVAL_NANOS))
        // 时间倒退（重新订阅）：照记
        assertTrue(AltitudeRecording.due(5_000_000_000, 1_000))

        // 1 kHz 的读数一秒最多记 100 行
        var last: Long? = null
        var rows = 0
        for (i in 0 until 1000) {
            val t = i * 1_000_000L
            if (AltitudeRecording.due(last, t)) {
                last = t
                rows++
            }
        }
        assertEquals(100, rows)
    }
}
