package dev.toolbox.feature.datasource.radio

import android.location.GnssMeasurement
import android.location.GnssStatus
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.gnss.AdrState
import dev.toolbox.core.source.gnss.GnssAgc
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssObservation
import dev.toolbox.core.source.gnss.GnssRawStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioDetailModelTest {

    // ── 蓝牙 ──

    private fun device(i: Int, rssi: Float, connectable: Boolean = false, name: String? = null) =
        BleDevice("AA:BB:CC:DD:EE:%02X".format(i), name, rssi, connectable, 0L)

    @Test
    fun `bluetooth state keeps the strongest nine and counts the rest`() {
        val devices = (0 until 14).map { i ->
            device(i, -40f - i * 3, connectable = i % 2 == 0, name = if (i < 3) "d$i" else null)
        }
        val state = bluetoothDetailState(BluetoothDetailUiState(), BleScanSnapshot(BleScanState.SCANNING, devices, 0L))
        assertEquals(BleScanState.SCANNING, state.scan)
        assertEquals(14, state.total)
        assertEquals(7, state.connectable)
        assertEquals(-40, state.strongestDbm)
        assertEquals(BT_TABLE_ROWS, state.rows.size)
        val first = state.rows.first()
        assertEquals("AA:BB:CC:DD:EE:00", first.key)
        assertEquals("EE:00", first.addressTail)
        assertEquals("d0", first.name)
        assertEquals("−40", first.rssi)
        assertNull(state.rows.last().name)
    }

    @Test
    fun `rssi rounds and uses a real minus sign`() {
        assertEquals("−48", rssiText(-47.6f))
        assertEquals("−48", rssiText(-48.4f))
        assertEquals("0", rssiText(-0.2f))
    }

    @Test
    fun `bluetooth state without a snapshot or with bluetooth off is empty`() {
        val base = BluetoothDetailUiState(present = true, total = 3, rows = listOf(BtRow("k", null, "EE:00", "−50")))
        val none = bluetoothDetailState(base, null)
        assertNull(none.scan)
        assertEquals(0, none.total)
        assertTrue(none.rows.isEmpty())
        val off = bluetoothDetailState(base, BleScanSnapshot(BleScanState.BLUETOOTH_OFF, emptyList(), 0L))
        assertEquals(BleScanState.BLUETOOTH_OFF, off.scan)
        assertNull(off.strongestDbm)
        assertEquals(0, off.connectable)
        val failed = bluetoothDetailState(base, BleScanSnapshot(BleScanState.FAILED, emptyList(), 0L, failureCode = 2))
        assertEquals(2, failed.failureCode)
    }

    // ── GNSS 原始观测量 ──

    private val gps = GnssStatus.CONSTELLATION_GPS
    private val gal = GnssStatus.CONSTELLATION_GALILEO
    private val bds = GnssStatus.CONSTELLATION_BEIDOU
    private val valid = GnssMeasurement.ADR_STATE_VALID

    private fun obs(type: Int, svid: Int, mhz: Double, cn0: Double, rate: Double = 0.0, adr: Int = 0) =
        GnssObservation(type, svid, mhz * 1e6, cn0, rate, adr)

    @Test
    fun `gnss state sorts by cn0, keeps ten rows and counts dual frequency`() {
        val observations = (1..12).map { obs(gps, it, 1575.42, cn0 = 20.0 + it) } +
            obs(gps, 12, 1176.45, cn0 = 30.0) +
            obs(gal, 7, 1575.42, cn0 = 45.5, rate = 501.2, adr = valid) +
            obs(gal, 7, 1176.45, cn0 = 10.0)
        val snapshot = GnssMeasurementSnapshot(
            GnssRawStatus.RUNNING, observations, listOf(GnssAgc(gps, 1575.42e6, -2.14)), 0L,
        )
        val state = gnssMeasurementsDetailState(GnssMeasurementsDetailUiState(), snapshot)
        assertEquals(GnssRawStatus.RUNNING, state.status)
        assertEquals(15, state.total)
        assertEquals(2, state.dualFrequency)
        assertEquals(-2.14, state.agcDb!!, 1e-9)
        assertEquals(GNSS_TABLE_ROWS, state.rows.size)
        val top = state.rows.first()
        assertEquals("E07", top.satellite)
        assertEquals("E1", top.band)
        assertEquals("45.5", top.cn0)
        assertEquals("+501.2", top.rate)
        assertEquals(AdrState.VALID, top.adr)
        assertEquals(listOf(gps, gal), state.constellations)
        assertEquals(state.rows.map { it.key }.distinct(), state.rows.map { it.key })
    }

    @Test
    fun `duplicate rows for one band keep the stronger one`() {
        val observations = listOf(
            obs(bds, 23, 1561.098, cn0 = 40.0),
            obs(bds, 23, 1561.098, cn0 = 42.0, rate = -12.0),
        )
        val state = gnssMeasurementsDetailState(
            GnssMeasurementsDetailUiState(),
            GnssMeasurementSnapshot(GnssRawStatus.RUNNING, observations, emptyList(), 0L),
        )
        assertEquals(2, state.total)
        assertEquals(1, state.rows.size)
        assertEquals("42.0", state.rows.single().cn0)
        assertEquals("−12.0", state.rows.single().rate)
        assertEquals("C23", state.rows.single().satellite)
        assertNull(state.agcDb)
    }

    @Test
    fun `gnss state without a snapshot or not supported is empty`() {
        val none = gnssMeasurementsDetailState(GnssMeasurementsDetailUiState(total = 5), null)
        assertNull(none.status)
        assertEquals(0, none.total)
        val unsupported = gnssMeasurementsDetailState(
            GnssMeasurementsDetailUiState(),
            GnssMeasurementSnapshot(GnssRawStatus.NOT_SUPPORTED, emptyList(), emptyList(), 0L),
        )
        assertEquals(GnssRawStatus.NOT_SUPPORTED, unsupported.status)
        assertTrue(unsupported.rows.isEmpty())
        assertTrue(unsupported.constellations.isEmpty())
    }

    @Test
    fun `agc is written with one decimal and a real minus sign`() {
        assertEquals("−2.1", agcText(-2.14))
        assertEquals("0.0", agcText(-0.01))
        assertEquals("3.5", agcText(3.5))
    }
}
