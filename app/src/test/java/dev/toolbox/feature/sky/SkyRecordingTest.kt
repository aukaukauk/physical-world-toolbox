package dev.toolbox.feature.sky

import android.location.GnssStatus
import dev.toolbox.core.source.gnss.GnssSnapshot
import dev.toolbox.core.source.gnss.Satellite
import dev.toolbox.core.source.gnss.constellationOf
import dev.toolbox.core.source.location.LocationFix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkyRecordingTest {

    private val keyPattern = Regex("[a-z0-9_]+")

    private fun sat(type: Int, svid: Int, cn0: Float, used: Boolean = true, carrier: Float? = null) =
        Satellite(constellationOf(type), svid, cn0, 45f, 90f, used, carrier, type)

    private fun row(snapshot: GnssSnapshot?, fix: LocationFix? = null): Map<String, Double> {
        val out = DoubleArray(SkyRecording.COLUMNS.size)
        SkyRecording.fill(snapshot, fix, out)
        return SkyRecording.COLUMNS.map { it.key }.zip(out.toList()).toMap()
    }

    @Test
    fun columnKeysAreValidAndUnique() {
        val keys = SkyRecording.COLUMNS.map { it.key }
        assertTrue(keys.all { keyPattern.matches(it) })
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun summaryCountsLikeThePage() {
        val snapshot = GnssSnapshot(
            listOf(
                sat(GnssStatus.CONSTELLATION_GPS, 1, 40f, carrier = 1.575e9f),
                sat(GnssStatus.CONSTELLATION_GPS, 1, 34f, carrier = 1.176e9f), // 同一颗星的 L5，合并
                sat(GnssStatus.CONSTELLATION_GPS, 2, 20f, used = false),
                sat(GnssStatus.CONSTELLATION_BEIDOU, 7, 30f),
                sat(GnssStatus.CONSTELLATION_QZSS, 193, 28f, used = false),
                sat(GnssStatus.CONSTELLATION_GLONASS, 5, 0f), // 收不到信号，不算可见
            ),
            timestampNanos = 20_000_000_000L,
        )
        val r = row(snapshot, LocationFix(0.0, 0.0, null, 4.5f, "gps", 0L, 19_000_000_000L))
        assertEquals(4.0, r.getValue("visible"), 0.0)
        assertEquals(2.0, r.getValue("used"), 0.0)
        assertEquals((40.0 + 20 + 30 + 28) / 4, r.getValue("cn0_mean"), 1e-9)
        assertEquals(40.0, r.getValue("cn0_max"), 0.0)
        assertEquals(2.0, r.getValue("gps"), 0.0)
        assertEquals(1.0, r.getValue("beidou"), 0.0)
        assertEquals(0.0, r.getValue("galileo"), 0.0)
        assertEquals(0.0, r.getValue("glonass"), 0.0)
        assertEquals(1.0, r.getValue("other"), 0.0)
        assertEquals(4.5, r.getValue("accuracy_m"), 0.0)
    }

    @Test
    fun staleFixLeavesAccuracyEmpty() {
        val snapshot = GnssSnapshot(listOf(sat(GnssStatus.CONSTELLATION_GPS, 1, 40f)), 60_000_000_000L)
        val r = row(snapshot, LocationFix(0.0, 0.0, null, 4.5f, "gps", 0L, 10_000_000_000L))
        assertTrue(r.getValue("accuracy_m").isNaN())
        assertTrue(row(snapshot, null).getValue("accuracy_m").isNaN())
    }

    @Test
    fun emptySnapshotIsZeroSatellitesWithoutCn0() {
        val r = row(GnssSnapshot(emptyList(), 1L))
        assertEquals(0.0, r.getValue("visible"), 0.0)
        assertEquals(0.0, r.getValue("gps"), 0.0)
        assertTrue(r.getValue("cn0_mean").isNaN())
        assertTrue(r.getValue("cn0_max").isNaN())
    }

    @Test
    fun noSnapshotIsAnEmptyRowNotZero() {
        assertTrue(row(null).values.all { it.isNaN() })
    }

    @Test
    fun emptyRowOnlyAfterStatusStops() {
        assertTrue(SkyRecording.needsEmptyRow(null, 5_000_000_000L))
        assertFalse(SkyRecording.needsEmptyRow(4_000_000_000L, 5_000_000_000L))
        assertTrue(SkyRecording.needsEmptyRow(2_000_000_000L, 5_000_000_000L))
    }
}
