package dev.toolbox.feature.datasource.radio

import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.macTail
import dev.toolbox.feature.datasource.LaterAction
import dev.toolbox.feature.datasource.SourceFormat
import dev.toolbox.feature.datasource.ToolChip
import kotlin.math.roundToInt

/** 表格最多显示几台（按信号从强到弱的前几台）。 */
const val BT_TABLE_ROWS = 9

/**
 * 表格的一行，文字都已格式化。
 *
 * @property key 完整地址，只用作行的键（换序时行跟着设备走），不上屏。
 * @property name 广播名称；没有广播名称为 null，界面写「未命名」。
 * @property addressTail 地址末两段（「3A:9F」），界面前面加「…」。
 * @property rssi 「−48」。
 */
data class BtRow(
    val key: String,
    val name: String?,
    val addressTail: String,
    val rssi: String,
)

/**
 * 蓝牙数据源页的状态。纯数据，预览可以直接构造。
 *
 * @property present 本机有没有低功耗蓝牙。
 * @property scan 扫描状态；还没收到第一份快照（刚进页面、没有权限）为 null。
 * @property total 附近设备（最近 10 秒内有广播的）台数。
 * @property connectable 其中发过可连接广播的台数。
 * @property strongestDbm 最强的 RSSI（取整）；没有设备为 null。
 * @property rows 表格里的前 [BT_TABLE_ROWS] 台。
 * @property tool 底部按钮链到的工具（蓝牙扫描）。
 */
data class BluetoothDetailUiState(
    val present: Boolean = true,
    val scan: BleScanState? = null,
    val failureCode: Int? = null,
    val total: Int = 0,
    val connectable: Int = 0,
    val strongestDbm: Int? = null,
    val rows: List<BtRow> = emptyList(),
    val tool: ToolChip? = null,
    val laterHint: LaterAction? = null,
)

/** 一台设备 → 一行。 */
fun btRow(device: BleDevice): BtRow = BtRow(
    key = device.address,
    name = device.name,
    addressTail = macTail(device.address),
    rssi = rssiText(device.rssiDbm),
)

/** RSSI 取整，用正式负号（「−48」）。 */
fun rssiText(dbm: Float): String = SourceFormat.number(dbm.roundToInt().toFloat(), 0)

/**
 * 一份扫描快照 → 页面状态。设备已经按信号排好（[dev.toolbox.core.source.bluetooth.rankByRssi]），
 * 这里只取前 [BT_TABLE_ROWS] 台、数一数可连接的。快照为 null（还没开始）时只保留 [base] 里的东西。
 */
fun bluetoothDetailState(base: BluetoothDetailUiState, snapshot: BleScanSnapshot?): BluetoothDetailUiState {
    if (snapshot == null) {
        return base.copy(scan = null, failureCode = null, total = 0, connectable = 0, strongestDbm = null, rows = emptyList())
    }
    val devices = snapshot.devices
    return base.copy(
        scan = snapshot.state,
        failureCode = snapshot.failureCode,
        total = devices.size,
        connectable = devices.count { it.connectable },
        strongestDbm = devices.maxOfOrNull { it.rssiDbm }?.roundToInt(),
        rows = devices.take(BT_TABLE_ROWS).map(::btRow),
    )
}
