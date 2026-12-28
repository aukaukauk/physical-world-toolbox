package dev.toolbox.feature.datasource.radio

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.nearbyDevicesNeedLocation
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.feature.datasource.HeadPanel
import dev.toolbox.feature.datasource.PartCards
import dev.toolbox.feature.datasource.PartValue
import dev.toolbox.feature.datasource.SourcePage
import dev.toolbox.feature.datasource.StatusPanel
import dev.toolbox.feature.datasource.referenceRow
import dev.toolbox.feature.datasource.toolChips
import dev.toolbox.ui.SourceGauge
import dev.toolbox.ui.color
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 名称、地址尾、类型、RSSI 四列（稿里 1fr / 62 / 52 / 64 px）。 */
private val BT_COLUMNS = listOf(
    TableColumn(2f, alignEnd = false),
    TableColumn(1f, alignEnd = true),
    TableColumn(0.85f, alignEnd = true),
    TableColumn(1.05f, alignEnd = true),
)

/** 蓝牙数据源页入口。 */
@Composable
internal fun BluetoothDetailRoute(nav: AppNavigator) {
    val vm = appViewModel(key = "bluetooth") {
        BluetoothDetailViewModel(it.sources.bluetooth, it.catalog, it.hardware, records = { it.records }, appScope = it.appScope)
    }
    // 页面展开完才收集，扫描也就那时才开始
    val state by vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、切到后台：录制停止并保存（扫描这时也停了）
    StopRecordingWhenHidden(vm.recorder)
    val title = stringResource(DataSourceId.BLUETOOTH.title)
    val gate = rememberPermissionGate(AppPermission.NEARBY_DEVICES)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    val context = LocalContext.current
    BluetoothDetailScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onTool = nav::openTool,
        onBluetoothSettings = { openBluetoothSettings(context) },
        onRecord = { vm.toggleRecording(title) },
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

/**
 * 打开系统的蓝牙设置页，让用户自己打开蓝牙。不用「请求打开蓝牙」的系统对话框：Android 12 起它要 `BLUETOOTH_CONNECT`，
 * 这一页不申请那个权限。
 */
private fun openBluetoothSettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}

/**
 * 蓝牙数据源页：附近设备、可连接、最强 dBm、按信号排序的设备表、
 * 录制和「蓝牙扫描」。
 *
 * 没有权限时读数区换成权限提示（进入页面不自己弹系统对话框）；蓝牙关着时说明原因、给「打开蓝牙设置」，
 * 打开后自动开始扫描。设备的完整地址不上屏，只显示末两段。
 *
 * 录制的是每秒一行的摘要（台数、RSSI 等，见 [BluetoothRecording]），不写任何设备的地址和名称。
 * 蓝牙关着、还没开始扫描时不能开始录。
 *
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 */
@Composable
fun BluetoothDetailScreen(
    state: BluetoothDetailUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
    onBluetoothSettings: () -> Unit,
    onRecord: () -> Unit,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
) {
    val ready = state.present && permission.isReady
    val title = stringResource(DataSourceId.BLUETOOTH.title)
    SourcePage(
        title = title,
        onBack = onBack,
        category = Category.WIRELESS,
        info = listOf(referenceRow(stringResource(R.string.source_bluetooth_reference))),
        bottomBar = if (ready) {
            {
                RadioActionBar(
                    recording = recording,
                    onRecord = onRecord,
                    onOpenRecord = onOpenRecord,
                    onDismissRecording = onDismissRecording,
                    enabled = BluetoothRecording.canStart(state.scan),
                    tool = state.tool,
                    onTool = onTool,
                )
            }
        } else {
            null
        },
    ) {
        val rationale = stringResource(
            if (nearbyDevicesNeedLocation(Build.VERSION.SDK_INT)) R.string.bt_rationale_location else R.string.bt_rationale,
        )
        when {
            !state.present -> StatusPanel(stringResource(R.string.datasource_blocked_title), stringResource(R.string.bt_absent))
            // 权限提示占读数区的位置，用分类色底
            !permission.isReady -> PermissionPrompt(
                state = permission,
                rationale = rationale,
                onAction = onPermissionAction,
                containerColor = Category.WIRELESS.color.container,
            )
            state.scan == BleScanState.BLUETOOTH_OFF -> StatusPanel(
                title = stringResource(R.string.bt_off_title),
                text = stringResource(R.string.bt_off_text),
            ) {
                PrimaryActionButton(
                    text = stringResource(R.string.bt_open_settings),
                    onClick = onBluetoothSettings,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            // 下面两种闸门一般先拦住了；数据源每秒自己再查一遍，防中途变化
            state.scan == BleScanState.LOCATION_OFF -> StatusPanel(
                stringResource(R.string.datasource_blocked_title),
                stringResource(R.string.permission_location_off),
            )
            state.scan == BleScanState.NO_PERMISSION -> StatusPanel(stringResource(R.string.datasource_blocked_title), rationale)
            else -> {
                BluetoothHead(state, title)
                BluetoothTable(state)
            }
        }
    }
}

@Composable
private fun BluetoothHead(state: BluetoothDetailUiState, title: String) {
    val missing = stringResource(R.string.value_missing)
    val scanning = state.scan == BleScanState.SCANNING
    HeadPanel(
        title = title,
        category = Category.WIRELESS,
        gauge = SourceGauge.BLUETOOTH,
        value = { if (scanning) state.total.toString() else missing },
        unit = stringResource(R.string.bt_nearby),
        gaugeValues = { null },
    )
    PartCards(
        listOf(
            PartValue(stringResource(R.string.bt_connectable), null) { if (scanning) state.connectable.toString() else missing },
            PartValue(stringResource(R.string.bt_strongest), null) {
                state.strongestDbm?.takeIf { scanning }?.let { rssiText(it.toFloat()) } ?: missing
            },
        ),
    )
}

@Composable
private fun BluetoothTable(state: BluetoothDetailUiState) {
    val headers = listOf(
        stringResource(R.string.bt_col_name),
        stringResource(R.string.bt_col_address),
        stringResource(R.string.bt_col_type),
        stringResource(R.string.bt_col_rssi),
    )
    val emptyText = when {
        state.rows.isNotEmpty() -> null
        state.scan == BleScanState.WAITING -> stringResource(R.string.bt_waiting)
        state.scan == BleScanState.FAILED ->
            state.failureCode?.let { stringResource(R.string.bt_failed_code, it) } ?: stringResource(R.string.bt_failed)
        state.scan == BleScanState.SCANNING -> stringResource(R.string.bt_empty)
        else -> stringResource(R.string.bt_starting)
    }
    val footer = if (state.rows.isEmpty()) null else stringResource(R.string.bt_footer, state.rows.size, state.total)
    val unnamed = stringResource(R.string.bt_unnamed)
    val ble = stringResource(R.string.bt_type_ble)
    SignalTable(BT_COLUMNS, headers, footer, emptyText) {
        state.rows.forEach { row ->
            // 键是完整地址：重新排序时行跟着设备走，不是同一个位置换内容
            key(row.key) {
                val name = row.name ?: unnamed
                val tail = stringResource(R.string.bt_address_tail, row.addressTail)
                TableRow(BT_COLUMNS, rowDescription(headers, listOf(name, tail, ble, row.rssi))) { i ->
                    when (i) {
                        0 -> TextCell(name, color = if (row.name == null) ToolboxTheme.colors.inkSecondary else ToolboxTheme.colors.ink)
                        1 -> SmallCell(tail, color = ToolboxTheme.colors.inkSecondary, numeric = true)
                        2 -> TagCell(ble)
                        else -> NumberCell(row.rssi)
                    }
                }
            }
        }
    }
}

// ── 预览 ──

private val previewTool = toolChips(listOf(ToolCatalog[ToolId.BLE_SCAN])) { true }.first()

private val previewRows = listOf(
    Triple("耳机（左）", "3A:9F", "−48"),
    Triple("手环", "C1:07", "−55"),
    Triple("温湿度计", "8E:22", "−61"),
    Triple(null, "5B:D4", "−66"),
    Triple("电视", "0F:A8", "−70"),
    Triple(null, "E7:31", "−74"),
    Triple("一个名字很长很长的蓝牙键盘", "92:6C", "−77"),
    Triple(null, "4D:B0", "−83"),
    Triple("音箱", "7A:15", "−88"),
).map { (name, tail, rssi) -> BtRow("00:00:00:00:$tail", name, tail, rssi) }

@Composable
private fun BtPreview(
    state: BluetoothDetailUiState,
    status: PermissionStatus = PermissionStatus.Granted,
    recording: RecorderState = RecorderState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        BluetoothDetailScreen(
            state = state.copy(tool = previewTool),
            permission = PermissionUiState(AppPermission.NEARBY_DEVICES, status),
            onPermissionAction = {},
            onBack = {},
            onTool = {},
            onBluetoothSettings = {},
            onRecord = {},
            recording = recording,
        )
    }
}

@Preview(name = "数据源 · 蓝牙（扫描中）", widthDp = 390, heightDp = 900)
@Composable
private fun BtScanningPreview() = BtPreview(
    BluetoothDetailUiState(scan = BleScanState.SCANNING, total = 14, connectable = 9, strongestDbm = -48, rows = previewRows),
)

@Preview(name = "数据源 · 蓝牙（窄屏大字）", widthDp = 360, heightDp = 1300, fontScale = 1.3f)
@Composable
private fun BtLargeFontPreview() = BtPreview(
    BluetoothDetailUiState(
        scan = BleScanState.SCANNING, total = 14, connectable = 9, strongestDbm = -48, rows = previewRows,
    ),
    recording = RecorderState.Recording("p", 83_000_000_000, 83, 9_216),
)

@Preview(name = "数据源 · 蓝牙（还没有设备）", widthDp = 390, heightDp = 800)
@Composable
private fun BtEmptyPreview() = BtPreview(BluetoothDetailUiState(scan = BleScanState.SCANNING))

@Preview(name = "数据源 · 蓝牙（蓝牙关着）", widthDp = 390, heightDp = 800)
@Composable
private fun BtOffPreview() = BtPreview(BluetoothDetailUiState(scan = BleScanState.BLUETOOTH_OFF))

@Preview(name = "数据源 · 蓝牙（未授权）", widthDp = 390, heightDp = 800)
@Composable
private fun BtPromptPreview() = BtPreview(BluetoothDetailUiState(), PermissionStatus.NotRequested)
