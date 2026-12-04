package dev.toolbox.feature.datasource.radio

import android.location.GnssMeasurement
import android.location.GnssStatus
import dev.toolbox.core.source.gnss.GnssAgc
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssObservation
import dev.toolbox.core.source.gnss.GnssRawStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GnssMeasurementsRecordingTest {

    private val keyPattern = Regex("[a-z0-9_]+")
    private val gps = GnssStatus.CONSTELLATION_GPS
    private val bds = GnssStatus.CONSTELLATION_BEIDOU
    private val gal = GnssStatus.CONSTELLATION_GALILEO
    private val glo = GnssStatus.CONSTELLATION_GLONASS
    private val qzss = GnssStatus.CONSTELLATION_QZSS
    private val ok = GnssMeasurement.ADR_STATE_VALID
    private val slip = GnssMeasurement.ADR_STATE_VALID or GnssMeasurement.ADR_STATE_CYCLE_SLIP
    private val reset = GnssMeasurement.ADR_STATE_RESET
    private val l1 = 1575.42e6
    private val l5 = 1176.45e6

    private fun row(snapshot: GnssMeasurementSnapshot?): Map<String, Double> {
        val out = DoubleArray(GnssMeasurementsRecording.COLUMNS.size) { 99.0 }
        GnssMeasurementsRecording.fill(snapshot, out)
        return GnssMeasurementsRecording.COLUMNS.map { it.key }.zip(out.toList()).toMap()
    }

    private fun epoch(observations: List<GnssObservation>, agc: List<GnssAgc> = emptyList()) =
        GnssMeasurementSnapshot(GnssRawStatus.RUNNING, observations, agc, 0L)

    @Test
    fun columnKeysAreValidAndUnique() {
        val keys = GnssMeasurementsRecording.COLUMNS.map { it.key }
        assertTrue(keys.all { keyPattern.matches(it) })
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun epochSummary() {
        val r = row(
            epoch(
                listOf(
                    GnssObservation(gps, 12, l1, 46.0, -312.4, ok),
                    GnssObservation(gps, 12, l5, 44.0, -312.4, ok), // 同一颗星的 L5：双频
                    GnssObservation(bds, 23, 1561.098e6, 40.0, 188.9, slip),
                    GnssObservation(gal, 7, l1, 38.0, 501.2, 0),
                    GnssObservation(glo, 9, 1602.5625e6, 30.0, -420.6, reset),
                    GnssObservation(qzss, 194, l1, 22.0, 12.0, 0),
                ),
                agc = listOf(GnssAgc(gps, l1, -2.0), GnssAgc(gal, l1, -4.0), GnssAgc(gps, l5, 1.5)),
            ),
        )
        assertEquals(6.0, r.getValue("observations"), 0.0)
        assertEquals(5.0, r.getValue("satellites"), 0.0)
        assertEquals(2.0, r.getValue("gps"), 0.0)
        assertEquals(1.0, r.getValue("beidou"), 0.0)
        assertEquals(1.0, r.getValue("galileo"), 0.0)
        assertEquals(1.0, r.getValue("glonass"), 0.0)
        assertEquals(1.0, r.getValue("other"), 0.0)
        assertEquals(1.0, r.getValue("dual_frequency"), 0.0)
        assertEquals(220.0 / 6, r.getValue("cn0_mean"), 1e-9)
        assertEquals(46.0, r.getValue("cn0_max"), 0.0)
        assertEquals(2.0, r.getValue("adr_valid"), 0.0)
        assertEquals(2.0, r.getValue("adr_broken"), 0.0)
        // GPS 优先
        assertEquals(-2.0, r.getValue("agc_l1"), 0.0)
        assertEquals(1.5, r.getValue("agc_l5"), 0.0)
    }

    @Test
    fun emptyEpochIsZeroWithBlankCn0() {
        val r = row(epoch(emptyList()))
        assertEquals(0.0, r.getValue("observations"), 0.0)
        assertEquals(0.0, r.getValue("gps"), 0.0)
        assertEquals(0.0, r.getValue("other"), 0.0)
        assertTrue(r.getValue("cn0_mean").isNaN())
        assertTrue(r.getValue("cn0_max").isNaN())
        assertTrue(r.getValue("agc_l1").isNaN())
        assertTrue(r.getValue("agc_l5").isNaN())
    }

    @Test
    fun missingEpochIsAllBlank() {
        assertTrue(row(null).values.all { it.isNaN() })
    }

    @Test
    fun agcFallsBackToPerObservationValuesBeforeAndroid13() {
        val obs = listOf(
            GnssObservation(gal, 7, l5, 40.0, 0.0, 0, agcDb = 0.5),
            GnssObservation(bds, 30, l5, 40.0, 0.0, 0, agcDb = 1.5),
            GnssObservation(gps, 5, l1, 40.0, 0.0, 0, agcDb = -3.0),
        )
        assertEquals(1.0, GnssMeasurementsRecording.agcL5Db(emptyList(), obs)!!, 1e-9)
        assertEquals(-3.0, row(epoch(obs)).getValue("agc_l1"), 0.0)
        assertNull(GnssMeasurementsRecording.agcL5Db(emptyList(), obs.drop(2)))
    }

    @Test
    fun epochTimeFallsBackToArrivalWhenImplausible() {
        val now = 100_000_000_000L
        assertEquals(now - 300_000_000L, GnssMeasurementsRecording.epochTimestamp(now - 300_000_000L, now))
        assertEquals(now, GnssMeasurementsRecording.epochTimestamp(now - 60_000_000_000L, now)) // 太早
        assertEquals(now, GnssMeasurementsRecording.epochTimestamp(now + 1_000L, now)) // 在收到之后
    }

    @Test
    fun gapRowsAfterTwoSecondsWithoutAnEpoch() {
        assertTrue(GnssMeasurementsRecording.needsEmptyRow(null, 0L))
        assertFalse(GnssMeasurementsRecording.needsEmptyRow(1_000_000_000L, 2_500_000_000L))
        assertTrue(GnssMeasurementsRecording.needsEmptyRow(1_000_000_000L, 3_500_000_000L))
    }
}
