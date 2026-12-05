package dev.toolbox.feature.trackers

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import dev.toolbox.feature.blescan.translate.AppleKind
import dev.toolbox.feature.blescan.translate.TrackerBattery
import dev.toolbox.feature.blescan.translate.TrackerNetwork
import dev.toolbox.feature.blescan.translate.TrackerSighting
import dev.toolbox.feature.blescan.translate.TrackerState
import dev.toolbox.feature.blescan.translate.trackerTitle
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/**
 * 跟踪器雷达的入口（导航图直接调用，签名固定）。
 *
 * 只在这一页开着时看：不加前台服务、不在后台扫描、不用位置、不存任何记录。扫描进行中保持亮屏。
 */
@Composable
fun TrackersRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel { TrackersViewModel(it.sources.bluetooth?.readings, SystemClock::elapsedRealtimeNanos) }
    // 页面展开完才收集，扫描也就那时才开始
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.NEARBY_DEVICES)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    KeepScreenOn(gate.state.isReady && state.running && state.scanning)
    TrackersScreen(
        state = state,
        permission = gate.state,
        actions = TrackersActions(
            onBack = nav::back,
            onPermissionAction = gate::performNextAction,
            onBluetoothSettings = { openBluetoothSettings(context) },
            onToggleRunning = vm::toggleRunning,
            onFind = nav::openBleFinder,
            onRawData = { nav.openDataSource(DataSourceId.BLUETOOTH) },
        ),
    )
}

/** 页面上的操作。 */
class TrackersActions(
    val onBack: () -> Unit = {},
    val onPermissionAction: () -> Unit = {},
    val onBluetoothSettings: () -> Unit = {},
    val onToggleRunning: () -> Unit = {},
    /** 用「蓝牙寻物」去找这一台（完整地址）。 */
    val onFind: (String) -> Unit = {},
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
 * 跟踪器雷达页面（无状态）。
 *
 * 主读数区：已和主人分开的跟踪器个数、附近一共几个、看了多久。下面两张卡：已和主人分开的（点一行去找它），
 * 其他查找网络设备（在主人身边的、看不出的、离线的苹果设备）。完整地址不上屏，只显示末两段。
 */
@Composable
fun TrackersScreen(
    state: TrackersUiState,
    permission: PermissionUiState,
    actions: TrackersActions,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val kind = bodyKind(state, permission)
    if (kind == BodyKind.LIST) ToggleHaptic(on = state.running, origin = "trackers")
    ToolScaffold(
        title = stringResource(R.string.tool_tracker_radar),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.trackers_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (state.present) ({ BottomActions(state, kind, permission.isReady, actions) }) else null,
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.trackers_info_title),
                closeContentDescription = stringResource(R.string.trackers_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.trackers_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.trackers_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.trackers_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.trackers_info_failure)),
                ),
            )
        },
    ) {
        if (!state.present) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.trackers_status_unsupported))
                Text(stringResource(R.string.trackers_unsupported_text), style = typography.bodyStrong, color = colors.ink)
            }
            NoteBar(stringResource(R.string.trackers_note_limit), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }
        val motion = ToolboxTheme.motion
        AnimatedContent(
            targetState = kind,
            transitionSpec = { motion.contentSwap() },
            label = "trackers-body",
        ) { shown ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                when (shown) {
                    BodyKind.PERMISSION -> PermissionPrompt(
                        state = permission,
                        rationale = stringResource(
                            if (nearbyDevicesNeedLocation(Build.VERSION.SDK_INT)) R.string.trackers_rationale_location else R.string.trackers_rationale,
                        ),
                        onAction = actions.onPermissionAction,
                        containerColor = category.container,
                    )
                    BodyKind.BLUETOOTH_OFF -> StatePanel(stringResource(R.string.trackers_status_off), stringResource(R.string.trackers_off_text))
                    BodyKind.LOCATION_OFF -> StatePanel(stringResource(R.string.trackers_status_blocked), stringResource(R.string.trackers_location_off))
                    BodyKind.NO_PERMISSION -> StatePanel(stringResource(R.string.trackers_status_blocked), stringResource(R.string.trackers_no_permission))
                    BodyKind.LIST -> ListContent(state, actions.onFind)
                }
            }
        }
        NoteBar(stringResource(R.string.trackers_note_usage), label = stringResource(R.string.ui_note_usage))
        NoteBar(stringResource(R.string.trackers_note_limit), label = stringResource(R.string.ui_note_limit))
    }
}

/** 正文是哪一种：同一种之间（每秒的新读数）不做过渡，换了种类才淡入淡出。 */
private enum class BodyKind { PERMISSION, BLUETOOTH_OFF, LOCATION_OFF, NO_PERMISSION, LIST }

private fun bodyKind(state: TrackersUiState, permission: PermissionUiState): BodyKind = when {
    !permission.isReady -> BodyKind.PERMISSION
    state.scan == BleScanState.BLUETOOTH_OFF -> BodyKind.BLUETOOTH_OFF
    // 下面两种权限闸门一般先拦住了；数据源每秒自己再查一遍，防中途变化
    state.scan == BleScanState.LOCATION_OFF -> BodyKind.LOCATION_OFF
    state.scan == BleScanState.NO_PERMISSION -> BodyKind.NO_PERMISSION
    else -> BodyKind.LIST
}

/** 蓝牙关着、被拦住时主读数区的说明（照 NFC 页的样子：状态标签 + 一句话）。 */
@Composable
private fun StatePanel(chip: String, text: String) {
    InstrumentPanel(containerColor = Category.WIRELESS.color.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(chip)
        Text(text, style = ToolboxTheme.typography.bodyStrong, color = ToolboxTheme.colors.ink)
    }
}

// ── 底部操作 ──

@Composable
private fun BottomActions(state: TrackersUiState, kind: BodyKind, ready: Boolean, actions: TrackersActions) {
    val category = Category.WIRELESS.color
    ToolActionRow(
        primary = {
            if (kind == BodyKind.BLUETOOTH_OFF) {
                PrimaryActionButton(
                    text = stringResource(R.string.trackers_open_settings),
                    onClick = actions.onBluetoothSettings,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                PrimaryActionButton(
                    text = stringResource(if (state.running) R.string.trackers_stop else R.string.trackers_resume),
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

// ── 列表 ──

@Composable
private fun ListContent(state: TrackersUiState, onFind: (String) -> Unit) {
    CountPanel(state)
    SeparatedCard(state, onFind)
    if (state.others.isNotEmpty()) OthersCard(state)
}

@Composable
private fun CountPanel(state: TrackersUiState) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(chipText(state.chip))
        val missing = stringResource(R.string.value_missing)
        val count = if (state.showsCount) state.separatedNow.toString() else missing
        val description = stringResource(R.string.trackers_count_description, count)
        HeroReading(
            value = count,
            unit = stringResource(R.string.trackers_unit),
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        Text(
            stringResource(
                R.string.trackers_summary,
                if (state.showsCount) state.nearby.toString() else missing,
                minutesText(state.watchedSeconds),
            ),
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
        )
    }
}

@Composable
private fun chipText(chip: TrackersChip): String = stringResource(
    when (chip) {
        TrackersChip.STARTING -> R.string.trackers_chip_starting
        TrackersChip.SCANNING -> R.string.trackers_chip_scanning
        TrackersChip.STOPPED -> R.string.trackers_chip_stopped
        TrackersChip.WAITING -> R.string.trackers_chip_waiting
        TrackersChip.FAILED -> R.string.trackers_chip_failed
        TrackersChip.BLOCKED -> R.string.trackers_chip_blocked
    },
)

/** 「12 分钟」；不足一分钟写「不到 1 分钟」。 */
@Composable
private fun minutesText(seconds: Int): String {
    val minutes = wholeMinutes(seconds)
    return if (minutes < 1) stringResource(R.string.trackers_under_minute) else stringResource(R.string.trackers_minutes, minutes)
}

@Composable
private fun SeparatedCard(state: TrackersUiState, onFind: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.trackers_separated_title)) {
        val empty = state.separatedEmpty
        if (empty != null) {
            Text(emptyText(empty, state.failureCode), style = typography.note, color = colors.inkSecondary)
        } else {
            state.separatedNotice?.let { Text(emptyText(it, state.failureCode), style = typography.note, color = colors.inkSecondary) }
            RowList(state.separated) { row ->
                TrackerRowView(row, separatedCard = true, live = state.showsCount, onClick = { onFind(row.address) })
            }
        }
    }
}

@Composable
private fun emptyText(reason: TrackersEmpty, failureCode: Int?): String = when (reason) {
    TrackersEmpty.STOPPED -> stringResource(R.string.trackers_empty_stopped)
    TrackersEmpty.STARTING -> stringResource(R.string.trackers_empty_starting)
    TrackersEmpty.WAITING -> stringResource(R.string.trackers_waiting)
    TrackersEmpty.FAILED -> failureCode?.let { stringResource(R.string.trackers_failed_code, it) } ?: stringResource(R.string.trackers_failed)
    TrackersEmpty.NONE -> stringResource(R.string.trackers_separated_empty)
}

@Composable
private fun OthersCard(state: TrackersUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.trackers_others_title)) {
        RowList(state.others) { row -> TrackerRowView(row, separatedCard = false, live = state.showsCount, onClick = null) }
        if (state.othersTotal > state.others.size) {
            Text(
                stringResource(R.string.trackers_others_capped, state.others.size, state.othersTotal),
                style = typography.label,
                color = colors.inkSecondary,
            )
        }
    }
}

/** 行的增删、重排滑动（照蓝牙寻物选设备的列表）。 */
@Composable
private fun RowList(rows: List<TrackerRow>, content: @Composable (TrackerRow) -> Unit) {
    val rowMotion = rememberRowMotion()
    LookaheadScope {
        val lookahead = this.takeIf { rowMotion }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            rows.forEach { row -> key(row.address) { MotionRow(lookahead) { content(row) } } }
        }
    }
}

/**
 * 一行：名称（「一直在附近」的后面带标签）、副行（地址尾 · 在附近多久 · 消失了多久 · 状态 · 电量）、右边信号。
 * [onClick] 为 null 时不可点。[live] 为 false（扫描正被系统拦着）时信号和「一直在附近」都是上一份的，不显示。
 */
@Composable
private fun TrackerRowView(row: TrackerRow, separatedCard: Boolean, live: Boolean, onClick: (() -> Unit)?) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val name = trackerTitle(row.sighting)
    val lingering = stringResource(R.string.trackers_lingering).takeIf { live && row.lingering }
    val caption = rowCaption(row, separatedCard)
    val rssi = row.rssiDbm?.takeIf { live }?.let { stringResource(R.string.trackers_dbm, trackerDbm(it)) }
    val description = listOfNotNull(name, lingering, caption, rssi).joinToString("，")
    val divider = colors.background
    val clickModifier = if (onClick != null) {
        Modifier.pressable(onClickLabel = stringResource(R.string.trackers_row_action), onClick = onClick)
    } else {
        Modifier
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .then(clickModifier)
            .semantics { contentDescription = description }
            .padding(top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clearAndSetSemantics {},
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    name,
                    style = typography.bodyStrong,
                    color = if (row.present) colors.ink else colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (lingering != null) Tag(lingering, compact = true)
            }
            Text(caption, style = typography.label, color = colors.inkSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        NumericText(
            rssi ?: stringResource(R.string.value_missing),
            style = typography.numericLabel,
            color = colors.ink,
            textAlign = TextAlign.End,
            autoShrink = false,
            modifier = Modifier
                .widthIn(min = 64.dp)
                .clearAndSetSemantics {},
        )
    }
}

@Composable
private fun rowCaption(row: TrackerRow, separatedCard: Boolean): String {
    val tail = stringResource(R.string.trackers_address_tail, row.tail)
    val nearby = stringResource(R.string.trackers_nearby_for, minutesText(row.nearbySeconds))
    val gone = row.goneSeconds?.let {
        val minutes = wholeMinutes(it)
        if (minutes < 1) stringResource(R.string.trackers_gone_just) else stringResource(R.string.trackers_gone_minutes, minutes)
    }
    // 第一张卡里都是「已和主人分开」，不用再写；第二张卡写出状态，认错类型时也看得出来
    val status = if (separatedCard) null else stateText(row.sighting)
    val battery = row.sighting.battery?.let { stringArrayResource(R.array.trackers_battery)[it.ordinal] }
    return listOfNotNull(tail, nearby, gone, status, battery).joinToString(" · ")
}

@Composable
private fun stateText(s: TrackerSighting): String = stringResource(
    when {
        s.appleKind == AppleKind.DEVICE -> R.string.trackers_apple_device
        s.state == TrackerState.SEPARATED -> R.string.trackers_state_separated
        s.state == TrackerState.NEAR_OWNER -> R.string.trackers_state_near_owner
        else -> R.string.trackers_state_unknown
    },
)

// ── 预览 ──

private val grantedPreview = PermissionUiState(AppPermission.NEARBY_DEVICES, PermissionStatus.Granted)

private val previewState = TrackersUiState(
    scan = BleScanState.SCANNING,
    separatedNow = 2,
    nearby = 5,
    watchedSeconds = 14 * 60 + 20,
    separated = listOf(
        TrackerRow(
            "D2:01:55:7B:3A:9F", "3A:9F",
            TrackerSighting(TrackerNetwork.APPLE_FIND_MY, TrackerState.SEPARATED, AppleKind.AIRTAG, TrackerBattery.LOW),
            rssiDbm = -63, nearbySeconds = 12 * 60 + 5, lingering = true,
        ),
        TrackerRow(
            "E4:7A:10:22:C0:41", "C0:41",
            TrackerSighting(TrackerNetwork.SAMSUNG_SMARTTAG, TrackerState.SEPARATED),
            rssiDbm = -81, nearbySeconds = 3 * 60 + 40,
        ),
        TrackerRow(
            "F1:08:9C:44:5E:07", "5E:07",
            TrackerSighting(TrackerNetwork.GOOGLE_FIND_HUB, TrackerState.SEPARATED),
            rssiDbm = null, nearbySeconds = 2 * 60, goneSeconds = 3 * 60 + 10,
        ),
    ),
    others = listOf(
        TrackerRow(
            "C8:47:8C:11:20:B2", "20:B2",
            TrackerSighting(TrackerNetwork.APPLE_FIND_MY, TrackerState.NEAR_OWNER, AppleKind.AIRPODS, TrackerBattery.FULL),
            rssiDbm = -58, nearbySeconds = 9 * 60,
        ),
        TrackerRow(
            "C9:12:6A:0D:77:E3", "77:E3",
            TrackerSighting(TrackerNetwork.APPLE_FIND_MY, TrackerState.SEPARATED, AppleKind.DEVICE, TrackerBattery.FULL),
            rssiDbm = -72, nearbySeconds = 6 * 60,
        ),
        TrackerRow(
            "D0:33:41:8E:12:6C", "12:6C",
            TrackerSighting(TrackerNetwork.TILE, TrackerState.UNKNOWN),
            rssiDbm = -88, nearbySeconds = 40,
        ),
    ),
    othersTotal = 3,
)

@Composable
private fun TrackersPreview(state: TrackersUiState, permission: PermissionUiState = grantedPreview) {
    ToolboxTheme(reducedMotion = true) {
        TrackersScreen(state, permission, TrackersActions())
    }
}

@Preview(name = "跟踪器雷达 · 有分开的", widthDp = 390, heightDp = 1500)
@Composable
private fun TrackersListPreview() = TrackersPreview(previewState)

@Preview(name = "跟踪器雷达 · 全空", widthDp = 390, heightDp = 1100)
@Composable
private fun TrackersEmptyPreview() = TrackersPreview(TrackersUiState(scan = BleScanState.SCANNING, watchedSeconds = 95))

@Preview(name = "跟踪器雷达 · 等待额度", widthDp = 390, heightDp = 1100)
@Composable
private fun TrackersWaitingPreview() = TrackersPreview(TrackersUiState(scan = BleScanState.WAITING))

@Preview(name = "跟踪器雷达 · 蓝牙关着", widthDp = 390, heightDp = 1000)
@Composable
private fun TrackersOffPreview() = TrackersPreview(TrackersUiState(scan = BleScanState.BLUETOOTH_OFF))

@Preview(name = "跟踪器雷达 · 没权限", widthDp = 390, heightDp = 1000)
@Composable
private fun TrackersPromptPreview() = TrackersPreview(
    TrackersUiState(),
    PermissionUiState(AppPermission.NEARBY_DEVICES, PermissionStatus.NotRequested),
)

@Preview(name = "跟踪器雷达 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun TrackersAbsentPreview() = TrackersPreview(TrackersUiState(present = false))

@Preview(name = "跟踪器雷达 · 窄屏大字", widthDp = 360, heightDp = 2200, fontScale = 1.5f)
@Composable
private fun TrackersLargeFontPreview() = TrackersPreview(previewState.copy(running = false))
