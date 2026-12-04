package dev.toolbox.feature.gatt

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.gatt.GattCharacteristicInfo
import dev.toolbox.core.gatt.GattServiceInfo
import dev.toolbox.core.gatt.rawViews
import dev.toolbox.core.gatt.uuid16
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.nearbyDevicesNeedLocation
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.macTail
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.LiveDot
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import java.util.UUID

/** 页面上的操作。 */
class GattActions(
    val onBack: () -> Unit = {},
    val onPermissionAction: () -> Unit = {},
    val onBluetoothSettings: () -> Unit = {},
    val onToggleScan: () -> Unit = {},
    val onPick: (PickRow) -> Unit = {},
    val onReconnect: () -> Unit = {},
    val onDisconnect: () -> Unit = {},
    val onOtherDevice: () -> Unit = {},
    val onToggleService: (Int) -> Unit = {},
    val onExpandAll: (Boolean) -> Unit = {},
    val onSelect: (CharKey) -> Unit = {},
    val onRead: (CharKey) -> Unit = {},
    val onWrite: (CharKey, ByteArray, Boolean) -> Unit = { _, _, _ -> },
    val onToggleSubscribe: (CharKey) -> Unit = {},
    val onClearLog: (CharKey) -> Unit = {},
    val onReadDescriptor: (CharKey, UUID) -> Unit = { _, _ -> },
)

/**
 * GATT 浏览器页面（无状态）。
 *
 * 选设备：扫描状态和台数、可连接设备的列表（点一台即连接）。
 * 连接：主读数区是连接状态、设备名、地址尾 · 信号 · MTU，以及点开的那个特征的值（订阅时实时变）；
 * 下面是服务 → 特征 → 描述符的树，点开一个特征可以读、写、订阅、看通知记录和描述符。
 * 没有权限时主读数区换成权限提示；蓝牙关着时说明原因、给「打开蓝牙设置」。完整地址不上屏，只显示末两段。
 */
@Composable
fun GattScreen(
    state: GattUiState,
    permission: PermissionUiState,
    permissionReady: Boolean,
    actions: GattActions,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val usable = state.present && permissionReady
    val backToPick = state.stage == GattStage.DEVICE && state.fromPicker
    // 连上、没连上、掉线时的触感（规则见 linkHaptic）
    TransitionHaptic(state.link, origin = "gatt.link") { from, to -> linkHaptic(from, to, state.drop) }
    ToolScaffold(
        title = stringResource(R.string.tool_gatt_browser),
        onBack = actions.onBack,
        backContentDescription = stringResource(if (backToPick) R.string.gatt_back_to_pick else R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.gatt_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (usable) ({ BottomActions(state, actions) }) else null,
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.gatt_info_title),
                closeContentDescription = stringResource(R.string.gatt_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.gatt_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.gatt_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.gatt_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.gatt_info_failure)),
                ),
            )
        },
    ) {
        when {
            !state.present -> MessagePanel(stringResource(R.string.gatt_absent_title), stringResource(R.string.gatt_absent_text))
            !permissionReady -> PermissionPrompt(
                state = permission,
                rationale = stringResource(rationale(state.stage)),
                onAction = actions.onPermissionAction,
                containerColor = category.container,
            )
            !state.bluetoothOn -> MessagePanel(stringResource(R.string.gatt_off_title), stringResource(offText(state))) {
                PrimaryActionButton(
                    text = stringResource(R.string.gatt_open_settings),
                    onClick = actions.onBluetoothSettings,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            state.stage == GattStage.PICK -> PickContent(state, actions)
            else -> DeviceContent(state, actions)
        }
        if (state.stage == GattStage.DEVICE && state.present) {
            NoteBar(stringResource(R.string.gatt_note_pairing), label = stringResource(R.string.ui_note_caution))
        }
        NoteBar(stringResource(R.string.gatt_note_limit), label = stringResource(R.string.ui_note_limit))
        NoteBar(stringResource(R.string.gatt_note_reference), label = stringResource(R.string.ui_note_reference))
    }
}

@StringRes
private fun rationale(stage: GattStage): Int = when {
    stage == GattStage.DEVICE -> R.string.gatt_rationale_connect
    nearbyDevicesNeedLocation(Build.VERSION.SDK_INT) -> R.string.gatt_rationale_scan_location
    else -> R.string.gatt_rationale_scan
}

@StringRes
private fun offText(state: GattUiState): Int = when {
    state.stage == GattStage.PICK -> R.string.gatt_off_text_pick
    state.attempted -> R.string.gatt_off_text_device
    else -> R.string.gatt_off_text_first
}

/** 主读数区位置上的一段说明，可以带一个按钮。 */
@Composable
private fun MessagePanel(title: String, text: String, action: (@Composable () -> Unit)? = null) {
    val category = Category.WIRELESS.color
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = ToolboxTheme.typography.displayTitle, color = ToolboxTheme.colors.ink)
        Text(text, style = ToolboxTheme.typography.bodyStrong, color = category.onContainerSecondary)
        action?.invoke()
    }
}

// ── 底部操作 ──

@Composable
private fun BottomActions(state: GattUiState, actions: GattActions) {
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    if (state.stage == GattStage.PICK) {
        ToolActionRow(
            primary = {
                PrimaryActionButton(
                    text = stringResource(if (state.scanRunning) R.string.gatt_stop_scan else R.string.gatt_resume_scan),
                    onClick = actions.onToggleScan,
                    modifier = Modifier.fillMaxWidth(),
                    active = !state.scanRunning,
                    activeContainerColor = category.container,
                    activeContentColor = colors.ink,
                    enabled = state.bluetoothOn,
                )
            },
        )
        return
    }
    val active = state.linkActive
    ToolActionRow(
        primary = {
            when {
                state.link == LinkPhase.CONNECTED -> SubscribeButton(state, actions)
                active -> PrimaryActionButton(
                    text = stringResource(R.string.gatt_connecting_button),
                    onClick = {},
                    modifier = Modifier.fillMaxWidth(),
                    enabled = false,
                )
                else -> PrimaryActionButton(
                    text = stringResource(R.string.gatt_reconnect),
                    onClick = actions.onReconnect,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = state.bluetoothOn,
                )
            }
        },
        secondary = when {
            active -> ({ SecondaryActionButton(stringResource(R.string.gatt_disconnect), onClick = actions.onDisconnect) })
            state.fromPicker -> ({ SecondaryActionButton(stringResource(R.string.gatt_other_device), onClick = actions.onOtherDevice) })
            else -> null
        },
    )
}

/** 已连接时的主按钮：订阅 / 取消订阅点开的那个特征（设计稿的「订阅通知」）。 */
@Composable
private fun SubscribeButton(state: GattUiState, actions: GattActions) {
    val category = Category.WIRELESS.color
    val key = state.selected
    val info = key?.let(state::info)
    val sub = key?.let { state.charState(it).sub } ?: SubState.OFF
    val can = info != null && info.canSubscribe
    PrimaryActionButton(
        text = stringResource(subscribeLabel(info, sub)),
        onClick = { if (key != null) actions.onToggleSubscribe(key) },
        modifier = Modifier.fillMaxWidth(),
        active = sub == SubState.ON,
        activeContainerColor = category.container,
        activeContentColor = ToolboxTheme.colors.ink,
        enabled = can && sub != SubState.STARTING,
    )
}

@StringRes
private fun subscribeLabel(info: GattCharacteristicInfo?, sub: SubState): Int = when (sub) {
    SubState.ON -> R.string.gatt_unsubscribe
    SubState.STARTING -> R.string.gatt_subscribing
    SubState.OFF -> if (info != null && !info.canNotify && info.canIndicate) R.string.gatt_subscribe_indicate else R.string.gatt_subscribe
}

// ── 选设备 ──

@Composable
private fun PickContent(state: GattUiState, actions: GattActions) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(pickChip(state)))
        Text(stringResource(R.string.gatt_pick_title), style = DeviceTitle, color = ToolboxTheme.colors.ink)
        val count = state.candidates.size
        Text(
            if (count > 0) stringResource(R.string.gatt_pick_count, count) else stringResource(R.string.gatt_pick_count_none),
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
        )
    }
    WhiteCard {
        Header(stringResource(R.string.gatt_pick_list_title), stringResource(R.string.gatt_pick_list_caption))
        val empty = when {
            state.candidates.isNotEmpty() -> null
            !state.scanRunning -> stringResource(R.string.gatt_pick_stopped)
            state.scan == BleScanState.WAITING -> stringResource(R.string.gatt_pick_waiting)
            state.scan == BleScanState.FAILED ->
                state.scanFailure?.let { stringResource(R.string.gatt_pick_failed_code, it) } ?: stringResource(R.string.gatt_pick_failed)
            state.scan == BleScanState.LOCATION_OFF -> stringResource(R.string.gatt_pick_blocked)
            state.scan == null -> stringResource(R.string.gatt_pick_starting)
            else -> stringResource(R.string.gatt_pick_empty)
        }
        if (empty != null) {
            EmptyLine(empty)
        } else {
            val unnamed = stringResource(R.string.gatt_unnamed)
            val rowMotion = rememberRowMotion()
            // 排序带回差（pickRows 的 signalOrder），不会每秒换位置；增删时新行淡入、其余的滑到新位置
            LookaheadScope {
                val lookahead = this.takeIf { rowMotion }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    state.candidates.forEach { row ->
                        key(row.address) { MotionRow(lookahead) { PickRowView(row, unnamed) { actions.onPick(row) } } }
                    }
                }
            }
            if (state.candidatesCapped) {
                Text(
                    stringResource(R.string.gatt_pick_footer_capped, state.candidates.size),
                    style = typography.label,
                    color = ToolboxTheme.colors.inkSecondary,
                )
            }
        }
    }
}

@StringRes
private fun pickChip(state: GattUiState): Int = when {
    !state.scanRunning -> R.string.gatt_pick_chip_stopped
    state.scan == BleScanState.SCANNING -> R.string.gatt_pick_chip_scanning
    state.scan == BleScanState.WAITING -> R.string.gatt_pick_chip_waiting
    state.scan == BleScanState.FAILED -> R.string.gatt_pick_chip_failed
    else -> R.string.gatt_pick_chip_starting
}

@Composable
private fun PickRowView(row: PickRow, unnamed: String, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val name = row.name ?: unnamed
    val rssi = signed(row.rssiDbm)
    val description = stringResource(R.string.gatt_pick_row_description, name, rssi)
    val divider = colors.background
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .pressable(onClickLabel = stringResource(R.string.gatt_pick_row_action), onClick = onClick)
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
            Text(stringResource(R.string.gatt_address_tail, row.tail), style = typography.label, color = colors.inkSecondary)
        }
        NumericText(
            stringResource(R.string.gatt_dbm, rssi),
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

// ── 连接 ──

@Composable
private fun DeviceContent(state: GattUiState, actions: GattActions) {
    DevicePanel(state)
    if (state.services.isNotEmpty() || state.link == LinkPhase.CONNECTED) TreeCard(state, actions)
}

/** 设计稿里设备名的字号：28 / 800（介于卡片标题和页面大标题之间）。 */
private val DeviceTitle
    @Composable get() = ToolboxTheme.typography.displayTitle.copy(fontSize = 28.sp, lineHeight = 31.sp)

@Composable
private fun DevicePanel(state: GattUiState) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(linkChip(state.link)), tone = if (state.link == LinkPhase.FAILED) ChipTone.Alert else ChipTone.Ink)
        Text(
            state.name ?: stringResource(R.string.gatt_unnamed),
            style = DeviceTitle,
            color = ToolboxTheme.colors.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val facts = listOfNotNull(
            state.address?.let { stringResource(R.string.gatt_address_tail, macTail(it)) },
            state.rssiDbm?.takeIf { state.linkActive }?.let { stringResource(R.string.gatt_dbm, signed(it)) },
            state.mtu?.takeIf { state.link == LinkPhase.CONNECTED }?.let { stringResource(R.string.gatt_mtu, it) },
        )
        Text(facts.joinToString(" · "), style = typography.numericLabel, color = category.onContainerSecondary)
        when (state.link) {
            LinkPhase.CONNECTED -> ConnectedReading(state)
            LinkPhase.IDLE, LinkPhase.CONNECTING -> PanelText(stringResource(R.string.gatt_connecting_text))
            LinkPhase.DISCOVERING -> PanelText(stringResource(R.string.gatt_discovering_text))
            LinkPhase.DISCONNECTED, LinkPhase.FAILED -> PanelText(dropText(state.drop))
        }
    }
}

@Composable
private fun PanelText(text: String) {
    Text(text, style = ToolboxTheme.typography.bodyStrong, color = Category.WIRELESS.color.onContainerSecondary)
}

@StringRes
private fun linkChip(link: LinkPhase): Int = when (link) {
    LinkPhase.IDLE -> R.string.gatt_chip_idle
    LinkPhase.CONNECTING -> R.string.gatt_chip_connecting
    LinkPhase.DISCOVERING -> R.string.gatt_chip_discovering
    LinkPhase.CONNECTED -> R.string.gatt_chip_connected
    LinkPhase.DISCONNECTED -> R.string.gatt_chip_disconnected
    LinkPhase.FAILED -> R.string.gatt_chip_failed
}

@Composable
private fun dropText(drop: LinkDrop?): String {
    val code = drop?.code ?: 0
    return when (drop?.kind) {
        null -> stringResource(R.string.gatt_drop_unknown)
        DropKind.USER -> stringResource(R.string.gatt_drop_user)
        DropKind.BACKGROUND -> stringResource(R.string.gatt_drop_background)
        DropKind.REMOTE -> stringResource(R.string.gatt_drop_remote)
        DropKind.OUT_OF_RANGE -> stringResource(R.string.gatt_drop_out_of_range, code)
        DropKind.LOCAL -> stringResource(R.string.gatt_drop_local, code)
        DropKind.TIMEOUT ->
            if (drop.code != null) stringResource(R.string.gatt_drop_timeout_code, code) else stringResource(R.string.gatt_drop_timeout)
        DropKind.NOT_ESTABLISHED -> stringResource(R.string.gatt_drop_not_established, code)
        DropKind.BLUETOOTH_OFF -> stringResource(R.string.gatt_drop_bluetooth_off)
        DropKind.NO_PERMISSION -> stringResource(R.string.gatt_drop_permission)
        DropKind.SYSTEM -> stringResource(R.string.gatt_drop_system, code)
        DropKind.OTHER -> drop.detail ?: stringResource(R.string.gatt_drop_unknown)
    }
}

/** 已连接：主读数是点开的特征的值；没点开时是服务数。 */
@Composable
private fun ConnectedReading(state: GattUiState) {
    val typography = ToolboxTheme.typography
    val key = state.selected
    val info = key?.let(state::info)
    if (key == null || info == null) {
        val unit = stringResource(R.string.gatt_services_unit)
        HeroReading(value = state.services.size.toString(), unit = unit, style = typography.readingPanelCompact)
        PanelText(
            stringResource(R.string.gatt_services_count, state.services.size, state.characteristicCount) + "\n" +
                stringResource(R.string.gatt_focus_hint),
        )
        return
    }
    val name = charTitle(attrName(info.uuid, AttrKind.CHARACTERISTIC))
    val c = state.charState(key)
    val sample = c.value
    val view = remember(sample) { sample?.let { valueView(info.uuid, it.bytes) } }
    val missing = stringResource(R.string.value_missing)
    val value = when {
        view == null -> missing
        view.primary.isEmpty() -> stringResource(R.string.gatt_empty_value)
        else -> view.primary
    }
    val description = stringResource(R.string.gatt_hero_description, name, listOfNotNull(value, view?.unit).joinToString(" "))
    HeroReading(
        value = value,
        unit = view?.unit,
        style = typography.readingPanelCompact,
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
    )
    val line = when {
        sample == null -> stringResource(R.string.gatt_focus_none)
        sample.notified -> notifyIntervalMillis(c.log)?.let { stringResource(R.string.gatt_focus_notified_every, name, secondsText(it)) }
            ?: stringResource(R.string.gatt_focus_notified, name, clockText(sample.atMillis))
        else -> stringResource(R.string.gatt_focus_read_at, name, clockText(sample.atMillis))
    }
    PanelText(if (sample == null) "$name · $line" else line)
}

@Composable
private fun serviceTitle(name: AttrName): String =
    name.title ?: stringResource(if (name.custom) R.string.gatt_custom_service else R.string.gatt_unknown_service)

@Composable
private fun charTitle(name: AttrName): String =
    name.title ?: stringResource(if (name.custom) R.string.gatt_custom_characteristic else R.string.gatt_unknown_characteristic)

@Composable
private fun descriptorTitle(name: AttrName): String =
    name.title ?: stringResource(if (name.custom) R.string.gatt_custom_descriptor else R.string.gatt_unknown_descriptor)

// ── 服务与特征 ──

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TreeCard(state: GattUiState, actions: GattActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val groups = remember(state.services, state.expanded) { serviceGroups(state.services, state.expanded) }
    val allOpen = state.services.isNotEmpty() && state.expanded.size == state.services.size
    val motion = ToolboxTheme.motion
    WhiteCard {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.gatt_tree_title), style = typography.secondaryButton, color = colors.ink)
            if (state.services.isNotEmpty()) {
                SmallPillButton(
                    text = stringResource(if (allOpen) R.string.gatt_collapse_all else R.string.gatt_expand_all),
                    onClick = { actions.onExpandAll(!allOpen) },
                    containerColor = colors.track,
                )
            }
        }
        if (state.services.isEmpty()) EmptyLine(stringResource(R.string.gatt_tree_empty))
        val connected = state.link == LinkPhase.CONNECTED
        // 展开、收起一个服务时它的特征行整块展开、收回（下面的服务被平滑地顶开）；点开特征时详情同样展开。
        // 和卡片的块间距一样的 10 放在展开的那一块里面，收起到最后不会再跳一下
        groups.forEach { group ->
            val service = group.service
            key(service.key) {
                Column {
                    ServiceRowView(service) { actions.onToggleService(service.index) }
                    AnimatedVisibility(visible = service.expanded, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                        Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            group.characteristics.forEach { row ->
                                key(row.key) {
                                    val selected = state.selected == row.charKey
                                    val c = state.charState(row.charKey)
                                    Column {
                                        CharRowView(row, c, selected) { actions.onSelect(row.charKey) }
                                        AnimatedVisibility(visible = selected, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                                            CharDetail(row, c, state.mtu ?: DEFAULT_MTU, connected, actions, Modifier.padding(top = 10.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServiceRowView(row: TreeRow.Service, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val divider = colors.background
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .pressable(
                onClickLabel = stringResource(if (row.expanded) R.string.gatt_service_action_collapse else R.string.gatt_service_action_expand),
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) {}
            .padding(top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(serviceTitle(row.name), style = typography.secondaryButton, color = colors.ink)
                if (row.name.custom) Tag(stringResource(R.string.gatt_custom), compact = true)
                if (!row.primary) Tag(stringResource(R.string.gatt_secondary), compact = true)
            }
            // 完整 UUID 很长：用会换行的 Text，不用单行裁切的 NumericText
            Text(stringResource(R.string.gatt_service_caption, row.name.id, row.count), style = typography.numericCaption, color = colors.inkSecondary)
        }
        Text(
            stringResource(if (row.expanded) R.string.gatt_collapse else R.string.gatt_expand),
            style = typography.label,
            color = colors.inkSecondary,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CharRowView(row: TreeRow.Characteristic, c: CharState, selected: Boolean, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val divider = colors.background
    val props = propsText(row.props)
    val caption = if (row.name.custom) props else "${row.name.id} · $props"
    val sample = c.value
    val short = remember(sample) {
        sample?.let { s -> valueView(row.info.uuid, s.bytes).let { shortValue(it, s.bytes) } }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .pressable(
                onClickLabel = stringResource(if (selected) R.string.gatt_char_action_close else R.string.gatt_char_action_open),
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) {}
            .padding(start = 16.dp, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(charTitle(row.name), style = typography.bodyStrong, color = colors.ink)
                if (row.name.custom) Tag(stringResource(R.string.gatt_custom), compact = true)
            }
            if (row.name.custom) Text(row.name.id, style = typography.numericCaption, color = colors.inkSecondary)
            Text(caption, style = typography.numericCaption, color = colors.inkSecondary)
        }
        if (c.sub == SubState.ON) LiveDot()
        if (short != null) {
            NumericText(
                short.ifEmpty { stringResource(R.string.gatt_empty_value) },
                style = typography.numericLabel,
                color = colors.ink,
                textAlign = TextAlign.End,
                autoShrink = false,
                modifier = Modifier.widthIn(max = 140.dp),
            )
        }
    }
}

@Composable
private fun propsText(props: List<CharProp>): String {
    if (props.isEmpty()) return stringResource(R.string.gatt_prop_none)
    return props.map {
        stringResource(
            when (it) {
                CharProp.READ -> R.string.gatt_prop_read
                CharProp.WRITE -> R.string.gatt_prop_write
                CharProp.WRITE_NO_RESPONSE -> R.string.gatt_prop_write_no_response
                CharProp.NOTIFY -> R.string.gatt_prop_notify
                CharProp.INDICATE -> R.string.gatt_prop_indicate
            },
        )
    }.joinToString(" · ")
}

// ── 特征详情 ──

/** 点开的特征：值、读 / 订阅、写入、通知记录、描述符。浅灰底，缩进和特征行对齐。 */
@Composable
private fun CharDetail(
    row: TreeRow.Characteristic,
    c: CharState,
    mtu: Int,
    connected: Boolean,
    actions: GattActions,
    modifier: Modifier = Modifier,
) {
    val colors = ToolboxTheme.colors
    val key = row.charKey
    val info = row.info
    val motion = ToolboxTheme.motion
    Column(
        modifier = modifier
            .padding(start = 16.dp)
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.card)
            .background(colors.background)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ValueBlock(info.uuid, c.value)
        c.error?.let { ErrorLine(c.errorOp, it) }
        if (info.canRead || info.canSubscribe) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (info.canRead) {
                    SmallPillButton(
                        text = stringResource(if (c.busy == OpKind.READ) R.string.gatt_reading else R.string.gatt_read),
                        onClick = { actions.onRead(key) },
                        enabled = connected && c.busy == null,
                    )
                }
                if (info.canSubscribe) {
                    SmallPillButton(
                        text = stringResource(subscribeLabel(info, c.sub)),
                        onClick = { actions.onToggleSubscribe(key) },
                        enabled = connected && c.sub != SubState.STARTING,
                    )
                }
            }
        }
        if (info.canAnyWrite) {
            key(key) { WriteBlock(info, c, mtu, connected) { bytes, withResponse -> actions.onWrite(key, bytes, withResponse) } }
        }
        // 通知记录这一块在订阅后展开出来；里面的记录每条通知都追加，不加动画
        AnimatedVisibility(visible = c.sub != SubState.OFF || c.log.isNotEmpty(), enter = motion.expandEnter(), exit = motion.collapseExit()) {
            LogBlock(info.uuid, c) { actions.onClearLog(key) }
        }
        if (info.descriptors.isNotEmpty()) DescriptorBlock(info, c, connected) { actions.onReadDescriptor(key, it) }
    }
}

@Composable
private fun SubTitle(text: String) {
    Text(text, style = ToolboxTheme.typography.sectionLabel, color = ToolboxTheme.colors.ink)
}

@Composable
private fun ValueBlock(uuid: UUID, sample: ValueSample?) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    if (sample == null) {
        Text(stringResource(R.string.gatt_value_none), style = typography.note, color = colors.inkSecondary)
        return
    }
    val view = remember(sample) { valueView(uuid, sample.bytes) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val time = clockText(sample.atMillis, millis = sample.notified)
        Text(
            stringResource(if (sample.notified) R.string.gatt_value_notified_at else R.string.gatt_value_read_at, time, sample.bytes.size),
            style = typography.label,
            color = colors.inkSecondary,
        )
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                view.parsed?.let { fields ->
                    SubTitle(stringResource(R.string.gatt_parsed_title))
                    fields.forEach { f -> FieldRow(f.label, if (f.unit == null) f.value else "${f.value} ${f.unit}") }
                }
                SubTitle(stringResource(R.string.gatt_raw_title))
                view.raw.forEach { f -> FieldRow(f.label, f.value.ifEmpty { stringResource(R.string.gatt_empty_value) }) }
            }
        }
    }
}

@Composable
private fun FieldRow(label: String, value: String) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        Text(label, style = typography.labelSmall, color = colors.inkSecondary, modifier = Modifier.widthIn(min = 64.dp).padding(top = 1.dp))
        Text(value, style = typography.numericLabel, color = colors.ink, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun ErrorLine(op: OpKind?, error: OpError) {
    val reason = opErrorText(error)
    val text = when (op) {
        OpKind.WRITE -> stringResource(R.string.gatt_error_write, reason)
        OpKind.SUBSCRIBE -> stringResource(R.string.gatt_error_subscribe, reason)
        else -> stringResource(R.string.gatt_error_read, reason)
    }
    Text(text, style = ToolboxTheme.typography.note, color = ToolboxTheme.colors.alert)
}

@Composable
private fun opErrorText(error: OpError): String {
    val code = error.code ?: 0
    return when (error.kind) {
        OpFailure.NO_PERMISSION -> stringResource(R.string.gatt_error_permission)
        OpFailure.NEEDS_PAIRING -> stringResource(R.string.gatt_error_pairing, code)
        OpFailure.NOT_AUTHORIZED -> stringResource(R.string.gatt_error_authorization, code)
        OpFailure.READ_NOT_PERMITTED -> stringResource(R.string.gatt_error_read_denied)
        OpFailure.WRITE_NOT_PERMITTED -> stringResource(R.string.gatt_error_write_denied)
        OpFailure.INVALID_LENGTH -> stringResource(R.string.gatt_error_length, code)
        OpFailure.NOT_SUPPORTED -> stringResource(R.string.gatt_error_unsupported, code)
        OpFailure.STATUS -> stringResource(R.string.gatt_error_status, code)
        OpFailure.TIMEOUT -> stringResource(R.string.gatt_error_timeout)
        OpFailure.DISCONNECTED -> stringResource(R.string.gatt_error_disconnected)
        OpFailure.OTHER -> error.detail ?: stringResource(R.string.gatt_error_disconnected)
    }
}

/** 写入：格式、输入（边输入边校验）、有应答 / 无应答、写入按钮、上一次的结果、提醒。从不自动写。 */
@Composable
private fun WriteBlock(info: GattCharacteristicInfo, c: CharState, mtu: Int, connected: Boolean, onWrite: (ByteArray, Boolean) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val types = writeTypes(info)
    var formatIndex by rememberSaveable { mutableStateOf(0) }
    var withResponse by rememberSaveable { mutableStateOf(types.first()) }
    val format = WriteFormat.entries[formatIndex]
    val field = rememberTextFieldState()
    val text = field.text.toString()
    val check = remember(text, format, mtu, withResponse) { checkWrite(text, format, mtu, withResponse) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SubTitle(stringResource(R.string.gatt_write_title))
        OptionGroup(
            labels = listOf(stringResource(R.string.gatt_format_hex), stringResource(R.string.gatt_format_text)),
            selectedIndex = formatIndex,
            onSelect = { formatIndex = it },
            modifier = Modifier.fillMaxWidth(),
        )
        WriteField(field, stringResource(if (format == WriteFormat.HEX) R.string.gatt_write_hint_hex else R.string.gatt_write_hint_text), format)
        val (message, bad) = writeMessage(check, mtu)
        Text(message, style = typography.note, color = if (bad) colors.alert else colors.inkSecondary)
        OptionGroup(
            labels = listOf(stringResource(R.string.gatt_type_with_response), stringResource(R.string.gatt_type_without_response)),
            selectedIndex = if (withResponse) 0 else 1,
            onSelect = { withResponse = it == 0 },
            modifier = Modifier.fillMaxWidth(),
            disabledIndices = buildSet {
                if (!info.canWrite) add(0)
                if (!info.canWriteNoResponse) add(1)
            },
        )
        SmallPillButton(
            text = stringResource(if (c.busy == OpKind.WRITE) R.string.gatt_writing else R.string.gatt_write),
            onClick = { if (check is WriteCheck.Ok) onWrite(check.bytes, withResponse) },
            enabled = connected && c.busy == null && check is WriteCheck.Ok,
        )
        c.lastWrite?.let { done ->
            val time = clockText(done.atMillis)
            Text(
                stringResource(if (done.withResponse) R.string.gatt_write_done else R.string.gatt_write_sent, time, done.size, done.hex),
                style = typography.note,
                color = colors.inkSecondary,
            )
        }
        NoteBar(stringResource(R.string.gatt_write_caution), label = stringResource(R.string.ui_note_caution))
    }
}

@Composable
private fun writeMessage(check: WriteCheck, mtu: Int): Pair<String, Boolean> = when (check) {
    WriteCheck.Empty -> stringResource(R.string.gatt_write_empty) to false
    is WriteCheck.BadChar -> stringResource(R.string.gatt_write_bad_char, check.char) to true
    WriteCheck.OddDigits -> stringResource(R.string.gatt_write_odd) to true
    is WriteCheck.TooLong ->
        if (check.mtuLimited) {
            stringResource(R.string.gatt_write_too_long_mtu, check.size, check.limit, mtu) to true
        } else {
            stringResource(R.string.gatt_write_too_long, check.size, check.limit) to true
        }
    is WriteCheck.Ok ->
        if (check.split) {
            stringResource(R.string.gatt_write_split, check.bytes.size, singlePacketBytes(mtu)) to false
        } else {
            stringResource(R.string.gatt_write_ok, check.bytes.size, hexText(check.bytes, 16)) to false
        }
}

@Composable
private fun WriteField(state: TextFieldState, hint: String, format: WriteFormat) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val description = stringResource(R.string.gatt_write_input_description)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .clip(ToolboxTheme.shapes.card)
            .background(colors.card)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (state.text.isEmpty()) Text(hint, style = typography.numericLabel, color = colors.inkSecondary)
        BasicTextField(
            state = state,
            textStyle = typography.numericLabel.copy(color = colors.ink),
            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
            cursorBrush = SolidColor(colors.ink),
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                capitalization = if (format == WriteFormat.HEX) KeyboardCapitalization.Characters else KeyboardCapitalization.None,
                imeAction = ImeAction.Done,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = description },
        )
    }
}

@Composable
private fun LogBlock(uuid: UUID, c: CharState, onClear: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                SubTitle(stringResource(R.string.gatt_log_title))
                Text(stringResource(R.string.gatt_log_count, LOG_KEEP), style = typography.label, color = colors.inkSecondary)
            }
            if (c.log.isNotEmpty()) SmallPillButton(stringResource(R.string.gatt_log_clear), onClick = onClear)
        }
        if (c.log.isEmpty()) {
            Text(stringResource(R.string.gatt_log_empty), style = typography.note, color = colors.inkSecondary)
        }
        c.log.forEach { entry ->
            key(entry.id) {
                val text = remember(entry) { valueView(uuid, entry.bytes).let { v -> shortLogValue(v, entry.bytes) } }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    NumericText(clockText(entry.atMillis, millis = true), style = typography.numericCaption, color = colors.inkSecondary, autoShrink = false)
                    Text(text.ifEmpty { stringResource(R.string.gatt_empty_value) }, style = typography.numericCaption, color = colors.ink, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/** 通知记录一行：认得的写解析值，否则完整十六进制（最多 20 字节）。 */
private fun shortLogValue(view: ValueView, bytes: ByteArray): String =
    if (view.parsed != null) shortValue(view, bytes) else hexText(bytes, 20)

@Composable
private fun DescriptorBlock(info: GattCharacteristicInfo, c: CharState, connected: Boolean, onRead: (UUID) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SubTitle(stringResource(R.string.gatt_descriptors_title))
        info.descriptors.forEach { uuid ->
            key(uuid) {
                val name = attrName(uuid, AttrKind.DESCRIPTOR)
                val d = c.descriptors[uuid]
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(descriptorTitle(name), style = typography.label, color = colors.ink)
                        Text(name.id, style = typography.numericCaption, color = colors.inkSecondary)
                        d?.value?.let { v ->
                            val raw = remember(v) { rawSummary(v.bytes) }
                            SelectionContainer {
                                Text(raw.ifEmpty { stringResource(R.string.gatt_empty_value) }, style = typography.numericCaption, color = colors.ink)
                            }
                        }
                        d?.error?.let { Text(opErrorText(it), style = typography.note, color = colors.alert) }
                    }
                    SmallPillButton(
                        text = stringResource(if (d?.busy == true) R.string.gatt_reading else R.string.gatt_descriptor_read),
                        onClick = { onRead(uuid) },
                        enabled = connected && d?.busy != true,
                    )
                }
            }
        }
    }
}

/** 描述符的值：十六进制，能读成文字的（用户描述 0x2901）后面加文字。 */
private fun rawSummary(bytes: ByteArray): String {
    val views = rawViews(bytes)
    val hex = views.first().value
    val text = views.firstOrNull { it.label == "UTF-8" }?.value
    return if (text != null) "$hex · “$text”" else hex
}

// ── 共用 ──

/** 白卡片：圆角 28、内边距 16、块间距 10（和设计稿一致）。 */
@Composable
private fun WhiteCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(ToolboxTheme.colors.card)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Header(title: String, caption: String?) {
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
private fun EmptyLine(text: String) {
    Text(text, style = ToolboxTheme.typography.note, color = ToolboxTheme.colors.inkSecondary)
}

// ── 预览 ──

private const val PREVIEW_NOW = 1_764_745_384_000L

private fun previewServices(): List<GattServiceInfo> = listOf(
    GattServiceInfo(
        uuid16(0x181A), true,
        listOf(
            GattCharacteristicInfo(uuid16(0x2A6E), 0x12, listOf(uuid16(0x2902))),
            GattCharacteristicInfo(uuid16(0x2A6F), 0x12, listOf(uuid16(0x2902))),
        ),
    ),
    GattServiceInfo(uuid16(0x180F), true, listOf(GattCharacteristicInfo(uuid16(0x2A19), 0x02, emptyList()))),
    GattServiceInfo(
        uuid16(0x180A), true,
        listOf(
            GattCharacteristicInfo(uuid16(0x2A24), 0x02, emptyList()),
            GattCharacteristicInfo(uuid16(0x2A29), 0x02, emptyList()),
        ),
    ),
    GattServiceInfo(
        UUID.fromString("ebe0ccb0-7a0a-4b0c-8a1a-6ff2997da3a6"), true,
        listOf(
            GattCharacteristicInfo(UUID.fromString("ebe0ccc1-7a0a-4b0c-8a1a-6ff2997da3a6"), 0x1A, listOf(uuid16(0x2902), uuid16(0x2901))),
            GattCharacteristicInfo(UUID.fromString("ebe0ccd8-7a0a-4b0c-8a1a-6ff2997da3a6"), 0x0C, emptyList()),
        ),
    ),
)

private fun previewLog(): List<LogEntry> = (0 until 6).map { i ->
    val centi = 2342 + i % 3
    LogEntry(i.toLong(), PREVIEW_NOW - i * 2000L, byteArrayOf((centi and 0xff).toByte(), (centi shr 8).toByte()))
}

private fun previewConnected(selected: CharKey? = CharKey(0, 0)): GattUiState {
    val log = previewLog()
    return GattUiState(
        stage = GattStage.DEVICE,
        address = "A4:C1:38:5D:8E:22",
        name = "温湿度计",
        link = LinkPhase.CONNECTED,
        attempted = true,
        rssiDbm = -61,
        mtu = 247,
        services = previewServices(),
        expanded = setOf(0, 1, 2, 3),
        selected = selected,
        chars = mapOf(
            CharKey(0, 0) to CharState(value = ValueSample(log.first().bytes, log.first().atMillis, true), sub = SubState.ON, log = log),
            CharKey(0, 1) to CharState(value = ValueSample(byteArrayOf(0xC0.toByte(), 0x12), PREVIEW_NOW, false)),
            CharKey(1, 0) to CharState(value = ValueSample(byteArrayOf(87), PREVIEW_NOW, false)),
            CharKey(2, 0) to CharState(value = ValueSample("TH-03".toByteArray(), PREVIEW_NOW, false)),
            CharKey(3, 0) to CharState(
                error = OpError(OpFailure.NEEDS_PAIRING, 5),
                errorOp = OpKind.READ,
                lastWrite = WriteDone(3, true, PREVIEW_NOW, "01 A0 FF"),
            ),
        ),
    )
}

private val grantedPick = PermissionUiState(AppPermission.NEARBY_DEVICES_CONNECT, PermissionStatus.Granted)
private val grantedConnect = PermissionUiState(AppPermission.BLUETOOTH_CONNECT, PermissionStatus.Granted)

@Composable
private fun GattPreview(state: GattUiState, permission: PermissionUiState = grantedConnect, ready: Boolean = true) {
    ToolboxTheme(reducedMotion = true) {
        GattScreen(state, permission, ready, GattActions())
    }
}

@Preview(name = "GATT · 已连接、订阅中", widthDp = 390, heightDp = 1900)
@Composable
private fun GattConnectedPreview() = GattPreview(previewConnected())

@Preview(name = "GATT · 已连接、未选特征", widthDp = 390, heightDp = 1200)
@Composable
private fun GattOverviewPreview() = GattPreview(previewConnected(selected = null))

@Preview(name = "GATT · 自定义特征（写入、配对错误）", widthDp = 390, heightDp = 1900)
@Composable
private fun GattCustomPreview() = GattPreview(previewConnected(selected = CharKey(3, 0)))

@Preview(name = "GATT · 正在连接", widthDp = 390, heightDp = 844)
@Composable
private fun GattConnectingPreview() = GattPreview(
    GattUiState(stage = GattStage.DEVICE, address = "A4:C1:38:5D:8E:22", link = LinkPhase.CONNECTING, attempted = true),
)

@Preview(name = "GATT · 连接失败（超时）", widthDp = 390, heightDp = 844)
@Composable
private fun GattFailedPreview() = GattPreview(
    GattUiState(
        stage = GattStage.DEVICE, address = "A4:C1:38:5D:8E:22", link = LinkPhase.FAILED, attempted = true,
        drop = LinkDrop(DropKind.TIMEOUT),
    ),
)

@Preview(name = "GATT · 选设备", widthDp = 390, heightDp = 1000)
@Composable
private fun GattPickPreview() = GattPreview(
    GattUiState(
        scan = BleScanState.SCANNING,
        candidates = listOf(
            PickRow("A4:C1:38:5D:8E:22", "温湿度计", "8E:22", -61),
            PickRow("C8:47:8C:11:3A:9F", "手环", "3A:9F", -70),
            PickRow("D2:01:55:7B:00:41", null, "00:41", -83),
        ),
    ),
    grantedPick,
)

@Preview(name = "GATT · 选设备、未授权", widthDp = 390, heightDp = 844)
@Composable
private fun GattPromptPreview() = GattPreview(
    GattUiState(),
    PermissionUiState(AppPermission.NEARBY_DEVICES_CONNECT, PermissionStatus.NotRequested),
    ready = false,
)

@Preview(name = "GATT · 蓝牙关着", widthDp = 390, heightDp = 844)
@Composable
private fun GattOffPreview() = GattPreview(GattUiState(bluetoothOn = false), grantedPick)

@Preview(name = "GATT · 窄屏大字", widthDp = 360, heightDp = 2400, fontScale = 1.5f)
@Composable
private fun GattLargeFontPreview() = GattPreview(previewConnected())
