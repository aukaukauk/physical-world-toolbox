package dev.toolbox.feature.datasource.radio

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.median
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.eddystoneFrameOf
import dev.toolbox.core.source.bluetooth.iBeaconOf
import dev.toolbox.core.tr

/**
 * 蓝牙数据源页录什么：数据源每秒一份扫描快照，每份记一行摘要，不录每台设备。
 * 设备的地址、名称是别人设备的标识，记录里一样也不写，只写台数和信号强度。
 *
 * RSSI 用每台设备最近一条广播的原始值（[BleDevice.lastRssiDbm]），不是表格里平滑过的值。
 *
 * 扫描状态：
 * - 扫描中：各列照常；一台也没有时台数是 0，RSSI 两格留空。
 * - 蓝牙关着、等系统的扫描次数限制、系统拒绝扫描：这几种会自己恢复（打开蓝牙、等够时间就重新开始），
 *   录制不停，[COLUMNS] 第一列写明状态，台数和 RSSI 都留空（没在扫不等于周围没有设备）。
 * - 熄屏后系统停掉扫描（[BleScanSnapshot.paused]），亮屏自己恢复：也一样写明状态、其余留空。
 * - 没有权限、（Android 11 及以下）系统定位关着：要用户去设置里改，录制停止（数据源中断）。见 [stopsRecording]。
 */
internal object BluetoothRecording {
    val SOURCE_KEY: String = DataSourceId.BLUETOOTH.key.encode()

    /** 扫描状态一列里的数，写进列名，打开 CSV 就看得懂。 */
    const val STATE_SCANNING = 0.0
    const val STATE_BLUETOOTH_OFF = 1.0
    const val STATE_WAITING = 2.0
    const val STATE_FAILED = 3.0
    const val STATE_PAUSED = 4.0

    val COLUMNS: List<RecordColumn> get() = listOf(
        RecordColumn("scan_state", tr("扫描状态（0 扫描中 / 1 蓝牙已关闭 / 2 已达系统扫描次数限制 / 3 系统拒绝扫描，稍后重试 / 4 熄屏，系统暂停扫描）", "Scan state (0 scanning / 1 Bluetooth off / 2 system scan limit reached / 3 scan refused by the system, retrying / 4 screen off, scan paused by the system)"), null),
        RecordColumn("devices", tr("附近 BLE 设备数（最近 10 秒内收到过广播的）", "Nearby BLE devices (advertising received in the last 10 s)"), tr("台", "devices")),
        RecordColumn("connectable", tr("其中发过可连接广播的设备数", "Devices with connectable advertising"), tr("台", "devices")),
        RecordColumn("named", tr("其中广播了设备名称的设备数", "Devices advertising a name"), tr("台", "devices")),
        RecordColumn("ibeacon", tr("其中广播 iBeacon 的设备数", "Devices advertising iBeacon"), tr("台", "devices")),
        RecordColumn("eddystone", tr("其中广播 Eddystone 的设备数", "Devices advertising Eddystone"), tr("台", "devices")),
        RecordColumn("rssi_max", tr("最强 RSSI（各设备最近一条广播的原始值）", "Strongest RSSI (raw value of each device’s latest advertisement)"), "dBm"),
        RecordColumn("rssi_median", tr("RSSI 中位数（各设备最近一条广播的原始值）", "Median RSSI (raw value of each device’s latest advertisement)"), "dBm"),
    )

    /** 这些状态下录制停止（数据源中断）：要用户自己去改设置，不会自己恢复。 */
    fun stopsRecording(state: BleScanState): Boolean =
        state == BleScanState.NO_PERMISSION || state == BleScanState.LOCATION_OFF

    /** 这些状态下不能开始录：没有权限、定位关着、蓝牙关着（页面这时显示原因而不是表格）。 */
    fun canStart(state: BleScanState?): Boolean =
        state == BleScanState.SCANNING || state == BleScanState.WAITING || state == BleScanState.FAILED

    /** 把 [snapshot] 填进 [out]（长度等于 [COLUMNS]）。只对不让录制停下的状态调用（见 [stopsRecording]）。 */
    fun fill(snapshot: BleScanSnapshot, out: DoubleArray) {
        out.fill(Double.NaN)
        out[0] = when (snapshot.state) {
            BleScanState.SCANNING -> if (snapshot.paused) STATE_PAUSED else STATE_SCANNING
            BleScanState.BLUETOOTH_OFF -> STATE_BLUETOOTH_OFF
            BleScanState.WAITING -> STATE_WAITING
            BleScanState.FAILED -> STATE_FAILED
            BleScanState.NO_PERMISSION, BleScanState.LOCATION_OFF -> Double.NaN
        }
        if (snapshot.state != BleScanState.SCANNING || snapshot.paused) return
        val devices = snapshot.devices
        out[1] = devices.size.toDouble()
        out[2] = devices.count { it.connectable }.toDouble()
        out[3] = devices.count { it.name != null }.toDouble()
        out[4] = devices.count(::isIBeacon).toDouble()
        out[5] = devices.count(::isEddystone).toDouble()
        val rssi = devices.map(::rawRssi).filter { it.isFinite() }
        out[6] = rssi.maxOrNull() ?: Double.NaN
        out[7] = median(rssi) ?: Double.NaN
    }

    /** 最近一条广播的原始 RSSI；数据源没给时退回平滑值。 */
    private fun rawRssi(d: BleDevice): Double = d.lastRssiDbm?.toDouble() ?: d.rssiDbm.toDouble()

    private fun isIBeacon(d: BleDevice): Boolean =
        d.advertising?.manufacturerData?.any { iBeaconOf(it) != null } == true

    private fun isEddystone(d: BleDevice): Boolean =
        d.advertising?.serviceData?.any { eddystoneFrameOf(it) != null } == true
}
