package dev.toolbox.feature.blescan

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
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
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleManufacturerData
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.BleServiceData
import dev.toolbox.core.source.bluetooth.EddystoneFrame
import dev.toolbox.core.source.bluetooth.bleUuid16
import dev.toolbox.core.source.bluetooth.macTail
import dev.toolbox.feature.blescan.translate.BleKindGroup
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartCard
import dev.toolbox.ui.components.ChartLegend
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ScrollingOptionGroup
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.roundToInt

/** 蓝牙扫描入口。签名固定，导航图直接调用。 */
@Composable
fun BleScanRoute(nav: AppNavigator) {
    val vm = appViewModel { BleScanViewModel(it.sources.bluetooth) }
    // 页面展开完才收集，扫描也就那时才开始
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.NEARBY_DEVICES)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    val context = LocalContext.current
    // 详情模式下返回键先回到列表
    BackHandler(enabled = state.detail != null) { vm.select(null) }
    BleScanScreen(
        state = state,
        permission = gate.state,
        actions = BleScanActions(
            onPermissionAction = gate::performNextAction,
            onBack = { if (state.detail != null) vm.select(null) else nav.back() },
            onToggleRunning = vm::toggleRunning,
            onRawData = { nav.openDataSource(DataSourceId.BLUETOOTH) },
            onBluetoothSettings = { openBluetoothSettings(context) },
            onQuery = vm::setQuery,
            onSort = vm::setSort,
            onMinRssi = vm::setMinRssi,
            onConnectableOnly = vm::setConnectableOnly,
            onGroup = vm::setGroup,
            onSelect = vm::select,
            onOpenGatt = nav::openGattDevice,
            onOpenFinder = nav::openBleFinder,
        ),
    )
}

/** 页面上的操作。 */
class BleScanActions(
    val onPermissionAction: () -> Unit = {},
    val onBack: () -> Unit = {},
    val onToggleRunning: () -> Unit = {},
    val onRawData: () -> Unit = {},
    val onBluetoothSettings: () -> Unit = {},
    val onQuery: (String) -> Unit = {},
    val onSort: (BleSort) -> Unit = {},
    val onMinRssi: (Int?) -> Unit = {},
    val onConnectableOnly: (Boolean) -> Unit = {},
    /** 「种类」筛选；null 为全部。 */
    val onGroup: (BleKindGroup?) -> Unit = {},
    val onSelect: (String?) -> Unit = {},
    /** 用 GATT 浏览器连这台设备（完整地址）。 */
    val onOpenGatt: (String) -> Unit = {},
    /** 用蓝牙寻物找这台设备（完整地址）。 */
    val onOpenFinder: (String) -> Unit = {},
)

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
 * 蓝牙扫描页面（无状态）。
 *
 * 列表模式：台数和最强信号、搜索 / 排序 / 筛选、完整的设备表（点一行进详情）。
 * 详情模式：这台设备最近 60 秒的信号、广播次数和间隔、发射功率、厂商数据、服务。顶栏返回和系统返回键先回到列表。
 * 没有权限时读数区换成权限提示；蓝牙关着时说明原因、给「打开蓝牙设置」。设备的完整地址不上屏，只显示末两段。
 */
@Composable
fun BleScanScreen(
    state: BleScanUiState,
    permission: PermissionUiState,
    actions: BleScanActions,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val ready = state.present && permission.isReady
    ToolScaffold(
        title = stringResource(R.string.tool_ble_scan),
        onBack = actions.onBack,
        backContentDescription = stringResource(if (state.detail != null) R.string.blescan_back_to_list else R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.blescan_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.running) R.string.blescan_stop else R.string.blescan_resume),
                        onClick = actions.onToggleRunning,
                        modifier = Modifier.fillMaxWidth(),
                        active = !state.running,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = ready && state.canToggle,
                    )
                },
                secondary = { SecondaryActionButton(stringResource(R.string.blescan_raw), onClick = actions.onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.blescan_info_title),
                closeContentDescription = stringResource(R.string.blescan_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.blescan_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.blescan_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.blescan_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.blescan_info_failure)),
                ),
            )
        },
    ) {
        val detail = state.detail
        val motion = ToolboxTheme.motion
        // 详情退出的过渡期间 state.detail 已经是 null，退出的那一份画最后一次的详情
        val shownDetail = rememberLastNonNull(detail)
        // 从详情回到列表时，刚才点的那一行要在视野里
        var returnTo by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(detail?.device?.address) { detail?.device?.address?.let { returnTo = it } }
        AnimatedContent(
            targetState = bodyKind(state, permission),
            transitionSpec = {
                when {
                    initialState == BodyKind.LIST && targetState == BodyKind.DETAIL -> drill(motion, forward = true)
                    initialState == BodyKind.DETAIL && targetState == BodyKind.LIST -> drill(motion, forward = false)
                    else -> motion.contentSwap()
                }
            },
            label = "ble-body",
        ) { kind ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                when (kind) {
                    BodyKind.ABSENT -> MessagePanel(stringResource(R.string.blescan_absent_title), stringResource(R.string.blescan_absent_text))
                    BodyKind.PERMISSION -> PermissionPrompt(
                        state = permission,
                        rationale = stringResource(
                            if (nearbyDevicesNeedLocation(Build.VERSION.SDK_INT)) R.string.blescan_rationale_location else R.string.blescan_rationale,
                        ),
                        onAction = actions.onPermissionAction,
                        containerColor = category.container,
                    )
                    BodyKind.BLUETOOTH_OFF -> MessagePanel(
                        stringResource(R.string.blescan_off_title),
                        stringResource(R.string.blescan_off_text),
                    ) {
                        PrimaryActionButton(
                            text = stringResource(R.string.blescan_open_settings),
                            onClick = actions.onBluetoothSettings,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    // 下面两种权限闸门一般先拦住了；数据源每秒自己再查一遍，防中途变化
                    BodyKind.LOCATION_OFF -> MessagePanel(
                        stringResource(R.string.blescan_blocked_title),
                        stringResource(R.string.blescan_location_off),
                    )
                    BodyKind.NO_PERMISSION -> MessagePanel(
                        stringResource(R.string.blescan_blocked_title),
                        stringResource(R.string.blescan_rationale),
                    )
                    BodyKind.DETAIL -> shownDetail?.let { DetailContent(it, state.running, actions.onOpenGatt, actions.onOpenFinder) }
                    BodyKind.LIST -> ListContent(state, actions, returnTo) { returnTo = null }
                }
            }
        }
        // 「最多列 100 台」只在列表时有；进详情时收起。和下一块的间距放在收起的那一块里，收到最后不跳
        Column {
            AnimatedVisibility(visible = detail == null, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                Box(Modifier.padding(bottom = ToolboxDimens.SectionGapCompact)) {
                    NoteBar(stringResource(R.string.blescan_note_limit), label = stringResource(R.string.ui_note_limit))
                }
            }
            NoteBar(stringResource(R.string.blescan_note_reference), label = stringResource(R.string.ui_note_reference))
        }
    }
}

/** 正文是哪一种：同一种之间（每秒的新读数）不做过渡，换了种类才淡入淡出或滑动。 */
private enum class BodyKind { ABSENT, PERMISSION, BLUETOOTH_OFF, LOCATION_OFF, NO_PERMISSION, DETAIL, LIST }

private fun bodyKind(state: BleScanUiState, permission: PermissionUiState): BodyKind = when {
    !state.present -> BodyKind.ABSENT
    !permission.isReady -> BodyKind.PERMISSION
    state.scan == BleScanState.BLUETOOTH_OFF -> BodyKind.BLUETOOTH_OFF
    state.scan == BleScanState.LOCATION_OFF -> BodyKind.LOCATION_OFF
    state.scan == BleScanState.NO_PERMISSION -> BodyKind.NO_PERMISSION
    state.detail != null -> BodyKind.DETAIL
    else -> BodyKind.LIST
}

/**
 * 列表 ↔ 详情：在 [ToolboxMotion.contentSwap] 的先淡出、再淡入上加一段横向位移，进详情时新内容从右边过来，
 * 回列表时反过来。高度直接换成新内容的（不做高度过渡）：列表最多 100 行，和详情差得多，
 * 高度慢慢变的话滚动范围也跟着慢慢变，回到列表时没法马上把刚才那一行滚进视野。
 */
private fun drill(motion: ToolboxMotion, forward: Boolean): ContentTransform {
    val swap = motion.contentSwap()
    if (motion.reduced) return swap
    val spec = motion.layoutChange(IntOffset.VisibilityThreshold)
    val sign = if (forward) 1 else -1
    return ContentTransform(
        targetContentEnter = slideInHorizontally(spec) { sign * it / DRILL_SHIFT_DIVISOR } + swap.targetContentEnter,
        initialContentExit = slideOutHorizontally(spec) { -sign * it / DRILL_SHIFT_DIVISOR } + swap.initialContentExit,
        sizeTransform = SizeTransform(clip = false) { _, _ -> snap() },
    )
}

/** 列表 ↔ 详情横向位移的距离：内容宽度的十分之一，只是给一个方向感。 */
private const val DRILL_SHIFT_DIVISOR = 10

/** 主读数区位置上的一段说明（本机没有蓝牙、蓝牙关着、被拦住），可以带一个按钮。 */
@Composable
private fun MessagePanel(title: String, text: String, action: (@Composable () -> Unit)? = null) {
    val category = Category.WIRELESS.color
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = ToolboxTheme.typography.displayTitle, color = ToolboxTheme.colors.ink)
        Text(text, style = ToolboxTheme.typography.bodyStrong, color = category.onContainerSecondary)
        action?.invoke()
    }
}

// ── 列表模式 ──

/**
 * @param returnTo 刚从详情回来时那台设备的地址：它这一行出现后滚进视野（已经在视野里就不动），然后调 [onReturned]。
 */
@Composable
private fun ListContent(state: BleScanUiState, actions: BleScanActions, returnTo: String?, onReturned: () -> Unit) {
    CountPanel(state)
    FilterCard(state, actions)
    DeviceCard(state, actions.onSelect, returnTo)
    // 行在第一次组合时记下要不要滚进视野；之后清掉，那台设备以后消失又出现时不会再滚
    val latest by rememberUpdatedState(onReturned)
    LaunchedEffect(Unit) {
        withFrameNanos { }
        latest()
    }
}

@Composable
private fun CountPanel(state: BleScanUiState) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
    val scanning = state.scan == BleScanState.SCANNING
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(statusChip(state)))
        val count = if (scanning || !state.running) state.total.toString() else stringResource(R.string.value_missing)
        val unit = stringResource(R.string.blescan_unit_devices)
        val description = stringResource(R.string.blescan_count_description, count)
        HeroReading(
            value = count,
            unit = unit,
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        val strongest = state.strongestDbm?.let { stringResource(R.string.blescan_strongest, signed(it)) }
        val duration = stringResource(R.string.blescan_scanned, durationText(state.scannedSeconds))
        Text(
            listOfNotNull(strongest, duration).joinToString(" · "),
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
        )
    }
}

@StringRes
private fun statusChip(state: BleScanUiState): Int = when {
    !state.running -> R.string.blescan_chip_stopped
    state.scan == null -> R.string.blescan_chip_starting
    state.scan == BleScanState.SCANNING -> R.string.blescan_chip_scanning
    state.scan == BleScanState.WAITING -> R.string.blescan_chip_waiting
    state.scan == BleScanState.FAILED -> R.string.blescan_chip_failed
    else -> R.string.blescan_chip_blocked
}

@Composable
private fun durationText(seconds: Int): String =
    if (seconds < 60) {
        stringResource(R.string.blescan_seconds, seconds)
    } else {
        stringResource(R.string.blescan_minutes_seconds, seconds / 60, seconds % 60)
    }

/** 搜索、排序、信号门槛、只看可连接。 */
@Composable
private fun FilterCard(state: BleScanUiState, actions: BleScanActions) {
    val filter = state.filter
    ControlCard(title = stringResource(R.string.blescan_filter_title)) {
        SearchField(filter.query, actions.onQuery)
        LabeledOptions(
            label = stringResource(R.string.blescan_sort_label),
            labels = listOf(
                stringResource(R.string.blescan_sort_signal),
                stringResource(R.string.blescan_sort_name),
                stringResource(R.string.blescan_sort_recent),
            ),
            selectedIndex = state.sort.ordinal,
            onSelect = { actions.onSort(BleSort.entries[it]) },
        )
        LabeledOptions(
            label = stringResource(R.string.blescan_signal_label),
            labels = BLE_SIGNAL_THRESHOLDS.map { t ->
                if (t == null) stringResource(R.string.blescan_all) else stringResource(R.string.blescan_signal_at_least, signed(t))
            },
            selectedIndex = BLE_SIGNAL_THRESHOLDS.indexOf(filter.minRssiDbm).coerceAtLeast(0),
            onSelect = { actions.onMinRssi(BLE_SIGNAL_THRESHOLDS[it]) },
        )
        LabeledOptions(
            label = stringResource(R.string.blescan_type_label),
            labels = listOf(stringResource(R.string.blescan_all), stringResource(R.string.blescan_connectable_only)),
            selectedIndex = if (filter.connectableOnly) 1 else 0,
            onSelect = { actions.onConnectableOnly(it == 1) },
        )
        // 四五档放不下一排等宽格子，用按文字宽度排、能横向滚动的那种
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.blescan_tr_group_label), style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary)
            ScrollingOptionGroup(
                labels = BLE_KIND_GROUPS.map { stringResource(groupRes(it) ?: R.string.blescan_all) },
                selectedIndex = BLE_KIND_GROUPS.indexOf(filter.group).coerceAtLeast(0),
                onSelect = { actions.onGroup(BLE_KIND_GROUPS[it]) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun LabeledOptions(label: String, labels: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary)
        OptionGroup(labels = labels, selectedIndex = selectedIndex, onSelect = onSelect, modifier = Modifier.fillMaxWidth())
    }
}

/** 搜索框：边输入边筛选。 */
@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = rememberTextFieldState(query)
    val latest by rememberUpdatedState(onQuery)
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { latest(it) }
    }
    val description = stringResource(R.string.blescan_search_description)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .clip(ToolboxTheme.shapes.card)
            .background(colors.track)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (field.text.isEmpty()) {
            Text(stringResource(R.string.blescan_search_hint), style = typography.bodyStrong, color = colors.inkSecondary)
        }
        BasicTextField(
            state = field,
            textStyle = typography.bodyStrong.copy(color = colors.ink),
            lineLimits = TextFieldLineLimits.SingleLine,
            cursorBrush = SolidColor(colors.ink),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = description },
        )
    }
}

@Composable
private fun DeviceCard(state: BleScanUiState, onSelect: (String) -> Unit, returnTo: String?) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val rowMotion = rememberRowMotion()
    WhiteCard {
        Header(stringResource(R.string.blescan_list_title), stringResource(R.string.blescan_list_caption))
        val empty = when (state.emptyReason) {
            null -> null
            BleEmpty.STOPPED -> stringResource(R.string.blescan_empty_stopped)
            BleEmpty.WAITING -> stringResource(R.string.blescan_waiting)
            BleEmpty.FAILED ->
                state.failureCode?.let { stringResource(R.string.blescan_failed_code, it) } ?: stringResource(R.string.blescan_failed)
            BleEmpty.STARTING -> stringResource(R.string.blescan_starting)
            BleEmpty.BROADCAST_UNSUPPORTED -> stringResource(R.string.blescan_aura_unsupported)
            BleEmpty.NO_BROADCAST -> stringResource(R.string.blescan_aura_empty)
            BleEmpty.NO_MATCH -> stringResource(R.string.blescan_no_match)
            BleEmpty.NOTHING_YET -> stringResource(R.string.blescan_empty)
        }
        if (empty != null) {
            Text(empty, style = typography.note, color = colors.inkSecondary)
        } else {
            val unnamed = stringResource(R.string.blescan_unnamed)
            // 排序带回差（BLE_SORT_HYSTERESIS_DB），行不会每秒换位置；偶尔真的换了、或者上面的行增删时，行滑到新位置。
            // 新出现的设备淡入；消失的直接拿走
            LookaheadScope {
                val lookahead = this.takeIf { rowMotion }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    state.rows.forEach { row ->
                        // 键是完整地址：重新排序时行跟着设备走
                        key(row.key) {
                            MotionRow(lookahead) {
                                DeviceRow(row, unnamed, bringIntoView = row.key == returnTo) { onSelect(row.key) }
                            }
                        }
                    }
                }
            }
            val footer = if (state.matched > state.rows.size) {
                stringResource(R.string.blescan_footer_capped, state.rows.size, state.matched, state.total)
            } else {
                stringResource(R.string.blescan_footer, state.matched, state.total)
            }
            Text(footer, style = typography.label, color = colors.inkSecondary)
        }
    }
}

/**
 * @param bringIntoView 第一次出现时把这一行滚进视野（刚从它的详情回来）。只看第一次组合时的值。
 */
@Composable
private fun DeviceRow(row: BleRow, unnamed: String, bringIntoView: Boolean, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val name = row.name ?: unnamed
    val tail = stringResource(R.string.blescan_address_tail, row.tail)
    val connectable = stringResource(if (row.connectable) R.string.blescan_connectable else R.string.blescan_not_connectable)
    val facts = row.facts.map { rowFactText(it) }
    val caption = (listOfNotNull(tail, row.brand) + facts + connectable).joinToString(" · ")
    val rssi = signed(row.rssiDbm)
    val description = stringResource(R.string.blescan_row_description, name, rssi, caption)
    val divider = colors.background
    val requester = remember { BringIntoViewRequester() }
    val scrollHere = remember { bringIntoView }
    if (scrollHere) {
        LaunchedEffect(requester) {
            // 等这一行排好版（有了位置）再请求；已经在视野里时不会滚
            withFrameNanos { }
            requester.bringIntoView()
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(requester)
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .pressable(onClickLabel = stringResource(R.string.blescan_row_action), onClick = onClick)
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
            Text(
                name,
                style = typography.bodyStrong,
                color = if (row.name == null) colors.inkSecondary else colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(caption, style = typography.label, color = colors.inkSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        SignalBar(row.fraction, Modifier.clearAndSetSemantics {})
        NumericText(
            rssi,
            style = typography.numericLabel,
            color = colors.ink,
            textAlign = TextAlign.End,
            autoShrink = false,
            modifier = Modifier
                .widthIn(min = 44.dp)
                .clearAndSetSemantics {},
        )
    }
}

/**
 * 信号条：96 × 8、圆角 4，深色部分的长度是 [fraction]（同设计稿）。
 * 每秒的新长度用 [ToolboxMotion.readingSettle]（130 ms，不回弹）过渡过去，在绘制阶段读，只重画不重组。
 */
@Composable
private fun SignalBar(fraction: Float, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val track = colors.track
    val ink = colors.ink
    val length = animateFloatAsState(fraction, ToolboxTheme.motion.readingSettle(), label = "ble-signal")
    Box(
        modifier
            .width(96.dp)
            .height(8.dp)
            .drawBehind {
                val radius = CornerRadius(size.height / 2)
                drawRoundRect(track, cornerRadius = radius)
                drawRoundRect(ink, size = Size(size.width * length.value.coerceIn(0f, 1f), size.height), cornerRadius = radius)
            },
    )
}

// ── 详情模式 ──

@Composable
private fun DetailContent(detail: BleDetail, running: Boolean, onOpenGatt: (String) -> Unit, onOpenFinder: (String) -> Unit) {
    DetailPanel(detail, running)
    TranslationCard(detail.translations)
    HistoryCard(detail)
    FactsGrid(detail)
    GattEntry(detail.device, onOpenGatt)
    FinderEntry(detail.device, onOpenFinder)
    val manufacturers = detail.manufacturers
    val services = detail.services
    WhiteCard {
        Header(stringResource(R.string.blescan_manufacturer_title), null)
        if (manufacturers.isEmpty()) {
            EmptyLine(stringResource(R.string.blescan_manufacturer_none))
        } else {
            manufacturers.forEach { ManufacturerView(it) }
        }
    }
    WhiteCard {
        Header(stringResource(R.string.blescan_services_title), null)
        if (services.isEmpty()) {
            EmptyLine(stringResource(R.string.blescan_services_none))
        } else {
            services.forEach { ServiceView(it) }
        }
    }
}

/** 进入 GATT 浏览器：可连接的设备给按钮；不可连接的只写一句原因。 */
@Composable
private fun GattEntry(device: BleDevice, onOpenGatt: (String) -> Unit) {
    WhiteCard {
        Header(stringResource(R.string.gatt_entry_title), null)
        if (device.connectable) {
            EmptyLine(stringResource(R.string.gatt_entry_connectable))
            SecondaryActionButton(
                text = stringResource(R.string.gatt_entry_button),
                onClick = { onOpenGatt(device.address) },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            EmptyLine(stringResource(R.string.gatt_entry_not_connectable))
        }
    }
}

/** 进入蓝牙寻物：带着这台设备的地址直接开始找。 */
@Composable
private fun FinderEntry(device: BleDevice, onOpenFinder: (String) -> Unit) {
    WhiteCard {
        Header(stringResource(R.string.blefinder_entry_title), null)
        EmptyLine(stringResource(R.string.blefinder_entry_text))
        SecondaryActionButton(
            text = stringResource(R.string.blefinder_entry_button),
            onClick = { onOpenFinder(device.address) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun DetailPanel(detail: BleDetail, running: Boolean) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
    val device = detail.device
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val chip = when {
            !running -> stringResource(R.string.blescan_chip_stopped)
            !detail.inRange -> stringResource(R.string.blescan_chip_gone, detail.silentSeconds)
            else -> stringResource(R.string.blescan_chip_tracking)
        }
        StatusChip(chip)
        val value = if (detail.inRange) signed(device.rssiDbm.roundToInt()) else stringResource(R.string.value_missing)
        val description = stringResource(R.string.blescan_detail_description, value)
        HeroReading(
            value = value,
            unit = stringResource(R.string.unit_dbm),
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        val name = device.name ?: stringResource(R.string.blescan_unnamed)
        val tail = stringResource(R.string.blescan_address_tail, macTail(device.address))
        Text(
            listOfNotNull(name, tail, brandOf(device)).joinToString(" · "),
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
        )
    }
}

@Composable
private fun HistoryCard(detail: BleDetail) {
    val points = detail.history
    val buffer = remember { TimeSeriesBuffer(capacity = HISTORY_CAPACITY) }
    LaunchedEffect(points) {
        buffer.replaceAll(points.size, { points[it].timeMillis }, { _, i -> points[i].value })
    }
    val span = detail.span
    ChartCard(
        title = stringResource(R.string.blescan_chart_title),
        legend = { ChartLegend(stringResource(R.string.blescan_chart_legend, signed(span.lo.toInt()), signed(span.hi.toInt()))) },
    ) {
        TimeSeriesChart(
            data = buffer,
            lines = listOf(ChartLines.primary),
            contentDescription = stringResource(R.string.blescan_chart_description),
            windowMillis = BLE_HISTORY_WINDOW_MILLIS,
            range = ChartRange.Fixed(span.lo, span.hi),
            emptyText = stringResource(R.string.ui_chart_no_data),
        )
    }
}

/** 曲线缓冲容量：60 秒每秒最多一个点，加上断点的余量。 */
private const val HISTORY_CAPACITY = 128

@Composable
private fun FactsGrid(detail: BleDetail) {
    val device = detail.device
    val missing = stringResource(R.string.value_missing)
    val ad = device.advertising
    val items = listOf(
        KeyValue(
            stringResource(R.string.blescan_fact_last_rssi),
            device.lastRssiDbm?.let { stringResource(R.string.blescan_dbm, signed(it)) } ?: missing,
        ),
        KeyValue(
            stringResource(R.string.blescan_fact_tx_power),
            device.txPowerDbm?.let { stringResource(R.string.blescan_dbm, signed(it)) } ?: missing,
        ),
        KeyValue(
            stringResource(R.string.blescan_fact_interval),
            device.intervalMillis?.let { stringResource(R.string.blescan_interval, it) } ?: missing,
        ),
        KeyValue(stringResource(R.string.blescan_fact_count), device.advertCount.toString()),
        KeyValue(stringResource(R.string.blescan_fact_seen), durationText(detail.seenSeconds)),
        KeyValue(
            stringResource(R.string.blescan_fact_last),
            if (detail.silentSeconds == 0) stringResource(R.string.blescan_just_now) else stringResource(R.string.blescan_seconds_ago, detail.silentSeconds),
        ),
        KeyValue(
            stringResource(R.string.blescan_fact_connectable),
            stringResource(if (device.connectable) R.string.blescan_yes else R.string.blescan_no),
        ),
        KeyValue(
            stringResource(R.string.blescan_fact_appearance),
            ad?.appearance?.let { BleNames.appearance(it) ?: companyIdText(it) } ?: missing,
        ),
        KeyValue(stringResource(R.string.blescan_fact_name), ad?.localName ?: device.name ?: missing),
    )
    KeyValueGrid(items)
}

@Composable
private fun ManufacturerView(item: ManufacturerItem) {
    val title = item.company?.let { stringResource(R.string.blescan_company, it, companyIdText(item.companyId)) }
        ?: companyIdText(item.companyId)
    val beacon = item.iBeacon
    val lines = buildList {
        if (beacon != null) {
            add(stringResource(R.string.blescan_ibeacon_uuid, beacon.uuid))
            add(stringResource(R.string.blescan_ibeacon_numbers, beacon.major, beacon.minor, signed(beacon.measuredPowerDbm)))
        }
        add(item.dataHex.ifEmpty { stringResource(R.string.blescan_no_data) })
    }
    ItemBlock(title, if (beacon != null) BRAND_IBEACON else null, lines)
}

@Composable
private fun ServiceView(item: ServiceItem) {
    val uuid = uuidText(item.uuid)
    val title = item.name?.let { stringResource(R.string.blescan_service, it, uuid) } ?: uuid
    val lines = listOfNotNull(
        item.eddystone?.let { stringResource(R.string.blescan_eddystone_frame, eddystoneLabel(it)) },
        item.dataHex?.let { stringResource(R.string.blescan_service_data, it) },
    )
    ItemBlock(title, null, lines)
}

private fun eddystoneLabel(frame: EddystoneFrame): String = when (frame) {
    EddystoneFrame.UID -> "UID"
    EddystoneFrame.URL -> "URL"
    EddystoneFrame.TLM -> "TLM"
    EddystoneFrame.EID -> "EID"
}

/** 厂商数据、服务的一项：标题（可带标签），下面几行等宽小字。上边一条分隔线。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ItemBlock(title: String, tag: String?, lines: List<String>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val divider = colors.background
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .padding(top = 10.dp)
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = typography.segment, color = colors.ink)
            if (tag != null) Tag(tag, compact = true)
        }
        // 十六进制、UUID 这类长串用会换行的 Text（同一个等宽数字样式）：NumericText 是单行裁切，窄屏或大字号下后半段会看不到
        lines.forEach { Text(it, style = typography.numericCaption, color = colors.inkSecondary) }
    }
}

// ── 共用 ──

/** 白卡片：圆角 28、内边距 16、块间距 10（和设计稿一致）。 */
@Composable
internal fun WhiteCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(ToolboxTheme.colors.card)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

/** 卡片标题行：左边 15 / 800 的标题，右边一句说明；放不下时换行。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Header(title: String, caption: String?) {
    val colors = ToolboxTheme.colors
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = ToolboxTheme.typography.secondaryButton, color = colors.ink)
        if (caption != null) Text(caption, style = ToolboxTheme.typography.label, color = colors.inkSecondary)
    }
}

@Composable
internal fun EmptyLine(text: String) {
    Text(text, style = ToolboxTheme.typography.note, color = ToolboxTheme.colors.inkSecondary)
}

// ── 预览 ──

private const val SEC = 1_000_000_000L

private fun previewDevice(
    i: Int,
    name: String?,
    rssi: Int,
    connectable: Boolean = true,
    ad: BleAdData? = null,
): BleDevice = BleDevice(
    address = "00:11:22:33:%02X:%02X".format(0x3A + i * 17, 0x9F - i * 13),
    name = name,
    rssiDbm = rssi.toFloat(),
    connectable = connectable,
    lastSeenNanos = 120 * SEC,
    firstSeenNanos = (60 + i * 7) * SEC,
    lastRssiDbm = rssi - 2,
    advertCount = 300 - i * 20,
    intervalMillis = 100 + i * 50,
    advertising = ad,
)

private val appleAd = BleAdData(
    manufacturerData = listOf(BleManufacturerData(0x004C, BleBytes(byteArrayOf(0x10, 0x05, 0x01, 0x18, 0x2C, 0x5A, 0x11)))),
)

private val beaconAd = BleAdData(
    flags = 0x06,
    txPowerDbm = -4,
    manufacturerData = listOf(
        BleManufacturerData(
            0x004C,
            BleBytes(
                byteArrayOf(
                    0x02, 0x15, 0xE2.toByte(), 0xC5.toByte(), 0x6D, 0xB5.toByte(), 0xDF.toByte(), 0xFB.toByte(), 0x48, 0xD2.toByte(),
                    0xB0.toByte(), 0x60, 0xD0.toByte(), 0xF5.toByte(), 0xA7.toByte(), 0x10, 0x96.toByte(), 0xE0.toByte(),
                    0x00, 0x01, 0x00, 0x2A, 0xC5.toByte(),
                ),
            ),
        ),
    ),
)

private val sensorAd = BleAdData(
    localName = "温湿度计",
    serviceUuids = listOf(bleUuid16(0x181A), bleUuid16(0x180F)),
    serviceData = listOf(BleServiceData(bleUuid16(0xFE95), BleBytes(byteArrayOf(0x50, 0x20, 0x5B, 0x05, 0x01)))),
    appearance = 0x0300,
)

/** 有厂商数据和服务、但哪种格式都对不上的设备：详情里「没认出来」的样子。 */
private val unknownAd = BleAdData(
    flags = 0x06,
    serviceUuids = listOf(bleUuid16(0x180F), bleUuid16(0x180A)),
    manufacturerData = listOf(BleManufacturerData(0x0075, BleBytes(byteArrayOf(0x42, 0x09, 0x81.toByte(), 0x02, 0x14)))),
)

/** 一路广播音频：广播名、广播编号、公开广播公告（标准音质、不加密、节目和语言）。 */
private val auracastAd = BleAdData(
    flags = 0x06,
    broadcastName = "Gate 12",
    serviceData = listOf(
        BleServiceData(bleUuid16(0x1852), BleBytes(byteArrayOf(0x56, 0x34, 0x12))),
        BleServiceData(
            bleUuid16(0x1856),
            BleBytes(byteArrayOf(0x02, 0x0F, 0x09, 0x03) + "Boarding".toByteArray() + byteArrayOf(0x04, 0x04) + "eng".toByteArray()),
        ),
    ),
)

/** AirPods Pro：左右耳各 90%，右耳在充电，盒子电量不知道。 */
private val airPodsAd = BleAdData(
    manufacturerData = listOf(
        BleManufacturerData(
            0x004C,
            BleBytes(
                byteArrayOf(0x07, 0x19, 0x01, 0x0E, 0x20, 0x2B, 0x99.toByte(), 0x2F) + ByteArray(19),
            ),
        ),
    ),
)

private val previewDevices = listOf(
    previewDevice(0, "耳机（左）", -48, ad = appleAd),
    previewDevice(1, "手环", -55),
    previewDevice(2, "温湿度计", -61, ad = sensorAd),
    previewDevice(3, null, -66, connectable = false, ad = beaconAd),
    previewDevice(4, "电视", -70),
    previewDevice(5, null, -74, connectable = false, ad = appleAd),
    previewDevice(6, "一个名字很长很长的蓝牙键盘", -77),
    previewDevice(7, null, -83, connectable = false),
    previewDevice(8, "AirPods Pro", -58, ad = airPodsAd),
    previewDevice(9, "手表", -69, ad = unknownAd),
    previewDevice(10, null, -72, connectable = false, ad = auracastAd).copy(extended = true, periodicIntervalMillis = 100),
)

private fun previewTracker(devices: List<BleDevice> = previewDevices): BleScanTracker = BleScanTracker().apply {
    for (t in 60..120) {
        val wave = devices.map { d ->
            d.copy(
                rssiDbm = d.rssiDbm + 3f * kotlin.math.sin(t * 0.3f),
                lastSeenNanos = t * SEC,
                firstSeenNanos = minOf(d.firstSeenNanos, t * SEC),
            )
        }
        onSnapshot(BleScanSnapshot(BleScanState.SCANNING, wave, t * SEC, extendedScan = true))
    }
}

private val granted = PermissionUiState(AppPermission.NEARBY_DEVICES, PermissionStatus.Granted)

@Composable
private fun BlePreview(state: BleScanUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        BleScanScreen(state, permission, BleScanActions())
    }
}

@Preview(name = "蓝牙扫描 · 列表", widthDp = 390, heightDp = 1500)
@Composable
private fun BleListPreview() = BlePreview(previewTracker().state(true, BleControls(), naturalOrder()))

@Preview(name = "蓝牙扫描 · 详情（iBeacon）", widthDp = 390, heightDp = 1300)
@Composable
private fun BleDetailPreview() = BlePreview(
    previewTracker().state(true, BleControls(selected = previewDevices[3].address), naturalOrder()),
)

@Preview(name = "蓝牙扫描 · 详情（服务）", widthDp = 390, heightDp = 1300)
@Composable
private fun BleServicePreview() = BlePreview(
    previewTracker().state(true, BleControls(selected = previewDevices[2].address), naturalOrder()),
)

@Preview(name = "蓝牙扫描 · 详情（AirPods）", widthDp = 390, heightDp = 1500)
@Composable
private fun BleAirPodsPreview() = BlePreview(
    previewTracker().state(true, BleControls(selected = previewDevices[8].address), naturalOrder()),
)

@Preview(name = "蓝牙扫描 · 详情（没认出来）", widthDp = 390, heightDp = 1300)
@Composable
private fun BleUnknownPreview() = BlePreview(
    previewTracker().state(true, BleControls(selected = previewDevices[9].address), naturalOrder()),
)

@Preview(name = "蓝牙扫描 · 详情（广播音频）", widthDp = 390, heightDp = 1500)
@Composable
private fun BleAuracastPreview() = BlePreview(
    previewTracker().state(true, BleControls(selected = previewDevices[10].address), naturalOrder()),
)

@Preview(name = "蓝牙扫描 · 广播音频（附近没有）", widthDp = 390, heightDp = 1200)
@Composable
private fun BleNoBroadcastPreview() = BlePreview(
    previewTracker(previewDevices.filter { it.advertising !== auracastAd })
        .state(true, BleControls(filter = BleFilter(group = BleKindGroup.BROADCAST_AUDIO)), naturalOrder()),
)

@Preview(name = "蓝牙扫描 · 已停止、筛选", widthDp = 390, heightDp = 1200)
@Composable
private fun BleStoppedPreview() = BlePreview(
    previewTracker().state(true, BleControls(running = false, filter = BleFilter(minRssiDbm = -70)), naturalOrder()),
)

@Preview(name = "蓝牙扫描 · 蓝牙关着", widthDp = 390, heightDp = 844)
@Composable
private fun BleOffPreview() = BlePreview(BleScanUiState(scan = BleScanState.BLUETOOTH_OFF))

@Preview(name = "蓝牙扫描 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun BlePromptPreview() = BlePreview(BleScanUiState(), PermissionUiState(AppPermission.NEARBY_DEVICES, PermissionStatus.NotRequested))

@Preview(name = "蓝牙扫描 · 本机没有蓝牙", widthDp = 390, heightDp = 844)
@Composable
private fun BleAbsentPreview() = BlePreview(BleScanUiState(present = false))

@Preview(name = "蓝牙扫描 · 窄屏大字", widthDp = 360, heightDp = 2000, fontScale = 1.5f)
@Composable
private fun BleLargeFontPreview() = BlePreview(previewTracker().state(true, BleControls(), naturalOrder()))
