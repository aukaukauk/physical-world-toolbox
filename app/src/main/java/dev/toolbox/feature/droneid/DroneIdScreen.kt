package dev.toolbox.feature.droneid

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.nearbyDevicesNeedLocation
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/**
 * 无人机识别的入口（导航图直接调用，签名固定）。
 *
 * 只在这一页开着时接收：不进后台、不用手机自己的位置、不存记录。接收进行中保持亮屏。
 */
@Composable
fun DroneIdRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel { c ->
        DroneIdViewModel(
            c.sources.bluetooth?.serviceAdverts(DRONE_ID_SERVICE_UUID16, byteArrayOf(DRONE_ID_APP_CODE.toByte())),
            SystemClock::elapsedRealtimeNanos,
        )
    }
    // 页面展开完才收集，扫描也就那时才开始
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.NEARBY_DEVICES)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    KeepScreenOn(gate.state.isReady && state.running && state.scanning)
    DroneIdScreen(
        state = state,
        permission = gate.state,
        actions = DroneIdActions(
            onBack = nav::back,
            onPermissionAction = gate::performNextAction,
            onBluetoothSettings = { openBluetoothSettings(context) },
            onToggleRunning = vm::toggleRunning,
            onRawData = { nav.openDataSource(DataSourceId.BLUETOOTH) },
        ),
    )
}

/** 页面上的操作。 */
class DroneIdActions(
    val onBack: () -> Unit = {},
    val onPermissionAction: () -> Unit = {},
    val onBluetoothSettings: () -> Unit = {},
    val onToggleRunning: () -> Unit = {},
    val onRawData: () -> Unit = {},
)

/** 打开系统的蓝牙设置页，让用户自己打开蓝牙。不用「请求打开蓝牙」的系统对话框（Android 12 起要连接权限）。 */
private fun openBluetoothSettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}

/**
 * 无人机识别页面（无状态）。
 *
 * 主读数区只有现在收得到几架；下面两格读数是一共记下几架、长距离广播听不听得到。再下面每架无人机一张卡
 * （还收得到的在前、各自按第一次收到的先后），一架也没有时不放占位的话。限制写在说明卡里。
 */
@Composable
fun DroneIdScreen(
    state: DroneIdUiState,
    permission: PermissionUiState,
    actions: DroneIdActions,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val kind = bodyKind(state, permission)
    if (kind == BodyKind.LIST) ToggleHaptic(on = state.running, origin = "droneid")
    ToolScaffold(
        title = stringResource(R.string.tool_drone_id),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.droneid_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (state.present) ({ BottomActions(state, kind, permission.isReady, actions) }) else null,
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.droneid_info_title),
                closeContentDescription = stringResource(R.string.droneid_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.droneid_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.droneid_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.droneid_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.droneid_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.droneid_note_limit)),
                ),
            )
        },
    ) {
        if (!state.present) {
            MessagePanel(stringResource(R.string.droneid_unsupported_text))
            return@ToolScaffold
        }
        val motion = ToolboxTheme.motion
        AnimatedContent(
            targetState = kind,
            transitionSpec = { motion.contentSwap() },
            label = "droneid-body",
        ) { shown ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                when (shown) {
                    BodyKind.PERMISSION -> PermissionPrompt(
                        state = permission,
                        rationale = stringResource(
                            if (nearbyDevicesNeedLocation(Build.VERSION.SDK_INT)) R.string.droneid_rationale_location else R.string.droneid_rationale,
                        ),
                        onAction = actions.onPermissionAction,
                        containerColor = category.container,
                    )
                    BodyKind.BLUETOOTH_OFF -> MessagePanel(stringResource(R.string.droneid_off_text))
                    BodyKind.LOCATION_OFF -> MessagePanel(stringResource(R.string.droneid_location_off))
                    BodyKind.NO_PERMISSION -> MessagePanel(stringResource(R.string.droneid_no_permission))
                    BodyKind.LIST -> ListContent(state)
                }
            }
        }
    }
}

/** 正文是哪一种：同一种之间（每秒的新状态）不做过渡，换了种类才淡入淡出。 */
private enum class BodyKind { PERMISSION, BLUETOOTH_OFF, LOCATION_OFF, NO_PERMISSION, LIST }

private fun bodyKind(state: DroneIdUiState, permission: PermissionUiState): BodyKind = when {
    !permission.isReady -> BodyKind.PERMISSION
    state.scan == BleScanState.BLUETOOTH_OFF -> BodyKind.BLUETOOTH_OFF
    // 下面两种权限闸门一般先拦住了；数据源每秒自己再查一遍，防中途变化
    state.scan == BleScanState.LOCATION_OFF -> BodyKind.LOCATION_OFF
    state.scan == BleScanState.NO_PERMISSION -> BodyKind.NO_PERMISSION
    else -> BodyKind.LIST
}

/** 本机不支持、蓝牙关着、被拦住时代替主读数区：只有一句原因。 */
@Composable
private fun MessagePanel(text: String) {
    InstrumentPanel(containerColor = Category.WIRELESS.color.container) {
        Text(text, style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
    }
}

// ── 底部操作 ──

@Composable
private fun BottomActions(state: DroneIdUiState, kind: BodyKind, ready: Boolean, actions: DroneIdActions) {
    val category = Category.WIRELESS.color
    ToolActionRow(
        primary = {
            if (kind == BodyKind.BLUETOOTH_OFF) {
                PrimaryActionButton(
                    text = stringResource(R.string.droneid_open_settings),
                    onClick = actions.onBluetoothSettings,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                PrimaryActionButton(
                    text = stringResource(if (state.running) R.string.droneid_stop else R.string.droneid_resume),
                    onClick = actions.onToggleRunning,
                    modifier = Modifier.fillMaxWidth(),
                    active = !state.running,
                    activeContainerColor = category.container,
                    activeContentColor = ToolboxTheme.colors.ink,
                    enabled = ready && state.canToggle,
                )
            }
        },
        secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onClick = actions.onRawData) },
    )
}

// ── 读数区和卡片 ──

@Composable
private fun ListContent(state: DroneIdUiState) {
    CountPanel(state)
    SummaryCards(state)
    // 一架也没有时不放占位的话
    state.drones.forEach { row -> key(row.key) { DroneCard(row) } }
}

/** 主读数区：只有现在收得到的架数。在听、停了还是被系统拦着看底部按钮和下面的提示，读屏替「—」念出状态。 */
@Composable
private fun CountPanel(state: DroneIdUiState) {
    val category = Category.WIRELESS.color
    InstrumentPanel(containerColor = category.container) {
        val count = if (state.showsCount) state.heardNow.toString() else stringResource(R.string.value_missing)
        // 没有读数时不读「—」，读状态；停下时说清是停下那一刻的数
        val description = when {
            !state.showsCount -> chipText(state.chip)
            !state.running -> stringResource(R.string.droneid_count_description_stopped, count)
            else -> stringResource(R.string.droneid_count_description, count)
        }
        HeroReading(
            value = count,
            unit = stringResource(R.string.droneid_unit),
            style = ToolboxTheme.typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
    }
}

/**
 * 两格读数：一共记下几架（含信号断了的）、蓝牙 5 长距离广播听不听得到（听得到才写「在听」，这台手机收不了写「不支持」）。
 * 等扫描额度、系统没能开始（都会自动重试）时下面展开一条深色提示说明原因；平时不放说明文字。
 */
@Composable
private fun SummaryCards(state: DroneIdUiState) {
    val missing = stringResource(R.string.value_missing)
    val notice = when (state.line) {
        DroneLine.WAITING -> stringResource(R.string.droneid_line_waiting)
        DroneLine.FAILED -> state.failureCode?.let { stringResource(R.string.droneid_line_failed_code, it) }
            ?: stringResource(R.string.droneid_line_failed)
        else -> null
    }
    // 收起的过渡期间接着画原来那句
    val shownNotice = rememberLastNonNull(notice)
    Column {
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.droneid_card_recorded),
                value = if (state.showsCount) stringResource(R.string.droneid_count_value, state.drones.size) else missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.droneid_card_long_range),
                value = when (state.line) {
                    DroneLine.LONG_RANGE -> stringResource(R.string.droneid_long_range_on)
                    DroneLine.LEGACY_ONLY -> stringResource(R.string.droneid_long_range_off)
                    else -> missing
                },
                size = ReadingCardSize.Small,
                numeric = false,
            )
        }
        ExpandingBelow(visible = notice != null, gap = ToolboxDimens.SectionGapCompact) {
            NoteBar(
                text = shownNotice.orEmpty(),
                tone = NoteTone.Caution,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
private fun chipText(chip: DroneChip): String = stringResource(
    when (chip) {
        DroneChip.STARTING -> R.string.droneid_chip_starting
        DroneChip.LISTENING -> R.string.droneid_chip_listening
        DroneChip.STOPPED -> R.string.droneid_chip_stopped
        DroneChip.WAITING -> R.string.droneid_chip_waiting
        DroneChip.FAILED -> R.string.droneid_chip_failed
        DroneChip.BLOCKED -> R.string.droneid_chip_blocked
    },
)

/**
 * 一架无人机：标题是编号（它本身就是数据），右边是「信号断了」和收到它的广播种类，下面一格格字段，没收到的写「—」。
 * 操作者编号、说明文字两项没报时整项不出。
 */
@Composable
private fun DroneCard(row: DroneRow) {
    val title = row.basicId?.id ?: stringResource(R.string.droneid_no_id)
    val stale = stringResource(R.string.droneid_tag_stale).takeIf { row.stale }
    val kind = stringResource(if (row.longRange) R.string.droneid_tag_long_range else R.string.droneid_tag_legacy)
    val tags = listOfNotNull(stale, kind).joinToString("，")
    ControlCard(
        title = title,
        trailing = {
            Row(
                modifier = Modifier.clearAndSetSemantics { contentDescription = tags },
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (stale != null) Tag(stale, compact = true)
                Tag(kind, compact = true)
            }
        },
    ) {
        KeyValueGrid(droneFields(row))
    }
}

@Composable
private fun droneFields(row: DroneRow): List<KeyValue> {
    val missing = stringResource(R.string.value_missing)
    val statuses = stringArrayResource(R.array.droneid_statuses)
    val uaTypes = stringArrayResource(R.array.droneid_ua_types)
    val location = row.location
    val system = row.system
    val status = location?.status?.let { statuses.getOrNull(it) } ?: missing
    val uaType = row.basicId?.uaType?.let { uaTypes.getOrNull(it) } ?: missing
    val heightKey = stringResource(
        when (location?.heightAboveGround) {
            true -> R.string.droneid_key_height_ground
            false -> R.string.droneid_key_height_takeoff
            null -> R.string.droneid_key_height
        },
    )
    val operatorKey = stringResource(
        when (system?.operatorLocationType) {
            0 -> R.string.droneid_key_operator_takeoff
            1 -> R.string.droneid_key_operator_live
            2 -> R.string.droneid_key_operator_fixed
            else -> R.string.droneid_key_operator
        },
    )
    // 宽项单独占一行，会让前面没排满的那一行提前结束：先排宽的位置，三个一行的小项正好两行，再排操作者位置和后面三个小项。
    // 椭球高、升降速度不显示
    return listOfNotNull(
        KeyValue(stringResource(R.string.droneid_key_position), formatDronePosition(location?.latitude, location?.longitude) ?: missing, wide = true),
        KeyValue(heightKey, formatDroneMeters(location?.height) ?: missing),
        KeyValue(stringResource(R.string.droneid_key_speed), formatDroneSpeed(location?.speedHorizontal) ?: missing),
        KeyValue(stringResource(R.string.droneid_key_direction), formatDroneDirection(location?.directionDeg) ?: missing),
        KeyValue(stringResource(R.string.droneid_key_status), status),
        KeyValue(stringResource(R.string.droneid_key_ua_type), uaType),
        KeyValue(stringResource(R.string.droneid_key_rssi), formatDroneRssi(row.rssiDbm)),
        KeyValue(operatorKey, formatDronePosition(system?.operatorLatitude, system?.operatorLongitude) ?: missing, wide = true),
        KeyValue(stringResource(R.string.droneid_key_operator_distance), formatDroneDistance(row.operatorDistanceMeters) ?: missing),
        KeyValue(stringResource(R.string.droneid_key_heard), stringResource(R.string.droneid_seconds_ago, row.secondsAgo)),
        row.operatorId?.id?.let { KeyValue(stringResource(R.string.droneid_key_operator_id), it, wide = true) },
        row.selfId?.text?.let { KeyValue(stringResource(R.string.droneid_key_self_id), it, wide = true) },
    )
}

// ── 预览 ──

private val grantedPreview = PermissionUiState(AppPermission.NEARBY_DEVICES, PermissionStatus.Granted)

private val fullDrone = DroneRow(
    key = "60:60:1F:12:34:56",
    basicId = DroneMessage.BasicId(idType = 1, uaType = 2, id = "1581F5FKD229N00A"),
    location = DroneMessage.Location(
        status = 2, heightAboveGround = false, directionDeg = 215.0, speedHorizontal = 10.0, speedVertical = 2.0,
        latitude = 31.2304, longitude = 121.4737, altitudeBaro = 100.0, altitudeGeo = 110.0, height = 50.0, timestampSeconds = 1234.5,
    ),
    selfId = DroneMessage.SelfId(0, "Survey flight"),
    system = DroneMessage.System(0, 31.2300, 121.4730, 20.0, 250_000_000L),
    operatorId = DroneMessage.OperatorId(0, "CHN87astrdge12k8"),
    rssiDbm = -78,
    secondsAgo = 1,
    longRange = true,
)

private val idOnlyDrone = DroneRow(
    key = "7A:01:22:9C:40:11",
    basicId = DroneMessage.BasicId(idType = 1, uaType = 0, id = "MFR1C123456789ABC"),
    rssiDbm = -91,
    secondsAgo = 14,
    stale = true,
)

private val previewState = DroneIdUiState(scan = BleScanState.SCANNING, longRange = true, drones = listOf(fullDrone, idOnlyDrone))

@Composable
private fun DroneIdPreview(state: DroneIdUiState, permission: PermissionUiState = grantedPreview) {
    ToolboxTheme(reducedMotion = true) {
        DroneIdScreen(state, permission, DroneIdActions())
    }
}

@Preview(name = "无人机识别 · 一架完整、一架只有编号", widthDp = 390, heightDp = 1500)
@Composable
private fun DroneIdListPreview() = DroneIdPreview(previewState)

@Preview(name = "无人机识别 · 空", widthDp = 390, heightDp = 844)
@Composable
private fun DroneIdEmptyPreview() = DroneIdPreview(DroneIdUiState(scan = BleScanState.SCANNING))

@Preview(name = "无人机识别 · 正在开始", widthDp = 390, heightDp = 844)
@Composable
private fun DroneIdStartingPreview() = DroneIdPreview(DroneIdUiState())

@Preview(name = "无人机识别 · 没能开始", widthDp = 390, heightDp = 844)
@Composable
private fun DroneIdFailedPreview() = DroneIdPreview(DroneIdUiState(scan = BleScanState.FAILED, failureCode = 2))

@Preview(name = "无人机识别 · 蓝牙关着", widthDp = 390, heightDp = 844)
@Composable
private fun DroneIdOffPreview() = DroneIdPreview(DroneIdUiState(scan = BleScanState.BLUETOOTH_OFF))

@Preview(name = "无人机识别 · 没权限", widthDp = 390, heightDp = 844)
@Composable
private fun DroneIdPromptPreview() = DroneIdPreview(
    DroneIdUiState(),
    PermissionUiState(AppPermission.NEARBY_DEVICES, PermissionStatus.NotRequested),
)

@Preview(name = "无人机识别 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun DroneIdAbsentPreview() = DroneIdPreview(DroneIdUiState(present = false))

@Preview(name = "无人机识别 · 窄屏大字", widthDp = 360, heightDp = 2400, fontScale = 1.5f)
@Composable
private fun DroneIdLargeFontPreview() = DroneIdPreview(previewState.copy(running = false))
