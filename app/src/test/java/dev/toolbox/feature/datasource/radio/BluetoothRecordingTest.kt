package dev.toolbox.feature.datasource.radio

import dev.toolbox.core.measure.median
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleManufacturerData
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.BleServiceData
import dev.toolbox.core.source.bluetooth.COMPANY_APPLE
import dev.toolbox.core.source.bluetooth.EDDYSTONE_UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothRecordingTest {

    private val keyPattern = Regex("[a-z0-9_]+")

    private fun row(snapshot: BleScanSnapshot): Map<String, Double> {
        val out = DoubleArray(BluetoothRecording.COLUMNS.size) { 99.0 }
        BluetoothRecording.fill(snapshot, out)
        return BluetoothRecording.COLUMNS.map { it.key }.zip(out.toList()).toMap()
    }

    private fun device(
        address: String,
        rssi: Float,
        last: Int? = null,
        name: String? = null,
        connectable: Boolean = false,
        ad: BleAdData? = null,
    ) = BleDevice(address, name, rssi, connectable, 0L, lastRssiDbm = last, advertising = ad)

    private val iBeacon = BleAdData(
        manufacturerData = listOf(
            BleManufacturerData(COMPANY_APPLE, BleBytes(byteArrayOf(0x02, 0x15) + ByteArray(16) { it.toByte() } + byteArrayOf(0, 1, 0, 2, -59))),
        ),
    )

    private val eddystone = BleAdData(serviceData = listOf(BleServiceData(EDDYSTONE_UUID, BleBytes(byteArrayOf(0x10, 0x00)))))

    @Test
    fun columnKeysAreValidAndUnique() {
        val keys = BluetoothRecording.COLUMNS.map { it.key }
        assertTrue(keys.all { keyPattern.matches(it) })
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun noColumnCarriesDeviceIdentity() {
        val text = BluetoothRecording.COLUMNS.joinToString { it.key + it.label }
        assertFalse(text.contains("address") || text.contains("地址"))
    }

    @Test
    fun scanningRowSummarisesRawRssi() {
        val devices = listOf(
            device("AA:00", rssi = -50f, last = -44, name = "手环", connectable = true, ad = iBeacon),
            device("AA:01", rssi = -60f, last = -66, ad = eddystone),
            device("AA:02", rssi = -70f, last = -71, connectable = true),
            device("AA:03", rssi = -80f), // 没有原始值：退回平滑值
        )
        val r = row(BleScanSnapshot(BleScanState.SCANNING, devices, 0L))
        assertEquals(BluetoothRecording.STATE_SCANNING, r.getValue("scan_state"), 0.0)
        assertEquals(4.0, r.getValue("devices"), 0.0)
        assertEquals(2.0, r.getValue("connectable"), 0.0)
        assertEquals(1.0, r.getValue("named"), 0.0)
        assertEquals(1.0, r.getValue("ibeacon"), 0.0)
        assertEquals(1.0, r.getValue("eddystone"), 0.0)
        assertEquals(-44.0, r.getValue("rssi_max"), 0.0)
        // −80、−71、−66、−44 → 中间两个的平均
        assertEquals(-68.5, r.getValue("rssi_median"), 1e-9)
    }

    @Test
    fun emptyScanIsZeroDevicesWithBlankRssi() {
        val r = row(BleScanSnapshot(BleScanState.SCANNING, emptyList(), 0L))
        assertEquals(0.0, r.getValue("devices"), 0.0)
        assertEquals(0.0, r.getValue("ibeacon"), 0.0)
        assertTrue(r.getValue("rssi_max").isNaN())
        assertTrue(r.getValue("rssi_median").isNaN())
    }

    @Test
    fun notScanningLeavesCountsBlankAndNamesTheState() {
        for ((state, code) in listOf(
            BleScanState.BLUETOOTH_OFF to BluetoothRecording.STATE_BLUETOOTH_OFF,
            BleScanState.WAITING to BluetoothRecording.STATE_WAITING,
            BleScanState.FAILED to BluetoothRecording.STATE_FAILED,
        )) {
            val r = row(BleScanSnapshot(state, emptyList(), 0L))
            assertEquals(code, r.getValue("scan_state"), 0.0)
            r.filterKeys { it != "scan_state" }.values.forEach { assertTrue("$state", it.isNaN()) }
        }
    }

    /** 熄屏后系统停了扫描：不能记成「0 台」。 */
    @Test
    fun aScanPausedByTheSystemIsNotAnEmptyRoom() {
        val r = row(BleScanSnapshot(BleScanState.SCANNING, listOf(device("AA:00", rssi = -50f)), 0L, paused = true))
        assertEquals(BluetoothRecording.STATE_PAUSED, r.getValue("scan_state"), 0.0)
        r.filterKeys { it != "scan_state" }.values.forEach { assertTrue(it.isNaN()) }
    }

    @Test
    fun permissionAndLocationLossStopTheRecording() {
        assertTrue(BluetoothRecording.stopsRecording(BleScanState.NO_PERMISSION))
        assertTrue(BluetoothRecording.stopsRecording(BleScanState.LOCATION_OFF))
        assertFalse(BluetoothRecording.stopsRecording(BleScanState.BLUETOOTH_OFF))
        assertFalse(BluetoothRecording.stopsRecording(BleScanState.WAITING))
        assertFalse(BluetoothRecording.stopsRecording(BleScanState.SCANNING))
    }

    @Test
    fun canOnlyStartWhileScanningOrAboutToRetry() {
        assertTrue(BluetoothRecording.canStart(BleScanState.SCANNING))
        assertTrue(BluetoothRecording.canStart(BleScanState.WAITING))
        assertTrue(BluetoothRecording.canStart(BleScanState.FAILED))
        assertFalse(BluetoothRecording.canStart(BleScanState.BLUETOOTH_OFF))
        assertFalse(BluetoothRecording.canStart(BleScanState.NO_PERMISSION))
        assertFalse(BluetoothRecording.canStart(BleScanState.LOCATION_OFF))
        assertFalse(BluetoothRecording.canStart(null))
    }

    @Test
    fun medianOfOddAndEven() {
        assertEquals(2.0, median(listOf(1.0, 2.0, 9.0))!!, 0.0)
        assertEquals(1.5, median(listOf(1.0, 2.0))!!, 0.0)
    }
}
