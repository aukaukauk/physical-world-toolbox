package dev.toolbox.feature.speed

import dev.toolbox.core.source.location.GnssLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedRecordingTest {

    private val keyPattern = Regex("[a-z0-9_]+")

    private fun fix(
        speed: Float? = 11.8f,
        speedAccuracy: Float? = 0.3f,
        bearing: Float? = 92.5f,
        accuracy: Float? = 3.5f,
    ) = GnssLocation(
        latitude = 39.9123456,
        longitude = 116.3912345,
        accuracyMeters = accuracy,
        altitudeMeters = null,
        verticalAccuracyMeters = null,
        mslAltitudeMeters = null,
        mslAltitudeAccuracyMeters = null,
        speedMetersPerSecond = speed,
        speedAccuracyMetersPerSecond = speedAccuracy,
        bearingDegrees = bearing,
        bearingAccuracyDegrees = null,
        provider = "gps",
        timeMillis = 0L,
        timestampNanos = 5_000_000_000L,
    )

    @Test
    fun columnKeysAreValidAndUnique() {
        val keys = SpeedRecording.COLUMNS.map { it.key }
        assertTrue(keys.all { keyPattern.matches(it) })
        assertEquals(keys.size, keys.toSet().size)
        // 速度固定按 m/s 录，单位写在列上
        assertEquals("m/s", SpeedRecording.COLUMNS.first { it.key == "speed_mps" }.unit)
    }

    @Test
    fun fixMapsToColumns() {
        val row = DoubleArray(SpeedRecording.COLUMNS.size)
        SpeedRecording.fill(fix(), verticalMps = -0.2, out = row)
        assertEquals(11.8, row[0], 1e-6)
        assertEquals(0.3, row[1], 1e-6)
        assertEquals(92.5, row[2], 1e-6)
        assertEquals(39.9123456, row[3], 0.0)
        assertEquals(116.3912345, row[4], 0.0)
        assertEquals(3.5, row[5], 1e-6)
        assertEquals(-0.2, row[6], 0.0)
    }

    @Test
    fun missingFieldsAreEmptyNotZero() {
        val row = DoubleArray(SpeedRecording.COLUMNS.size)
        SpeedRecording.fill(fix(speed = null, speedAccuracy = null, bearing = null, accuracy = null), null, row)
        assertTrue(row[0].isNaN())
        assertTrue(row[1].isNaN())
        assertTrue(row[2].isNaN())
        assertTrue(row[5].isNaN())
        assertTrue(row[6].isNaN())
        // 位置照常有
        assertEquals(39.9123456, row[3], 0.0)
    }

    @Test
    fun noFixLeavesLocationCellsEmptyButKeepsBarometer() {
        val row = DoubleArray(SpeedRecording.COLUMNS.size) { 1.0 }
        SpeedRecording.fill(null, verticalMps = 0.4, out = row)
        assertTrue(row.take(6).all { it.isNaN() })
        assertEquals(0.4, row[6], 0.0)
        SpeedRecording.fill(null, verticalMps = Double.NaN, out = row)
        assertTrue(row.all { it.isNaN() })
    }

    @Test
    fun emptyRowOnlyAfterTheSignalIsGone() {
        assertTrue(SpeedRecording.needsEmptyRow(null, 10_000_000_000L))
        assertFalse(SpeedRecording.needsEmptyRow(9_000_000_000L, 10_000_000_000L))
        assertFalse(SpeedRecording.needsEmptyRow(8_000_000_000L, 10_000_000_000L))
        assertTrue(SpeedRecording.needsEmptyRow(7_999_999_999L, 10_000_000_000L))
    }
}
