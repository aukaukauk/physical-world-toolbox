package dev.toolbox.feature.hid

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.bleperipheral.bluetoothAdapter
import dev.toolbox.core.bleperipheral.openBluetoothSettings
import dev.toolbox.core.bleperipheral.peripheralPermissionReady
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.bluetooth.macTail
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.flow.map

/**
 * 蓝牙键鼠入口。签名固定，导航图直接调用。
 *
 * 只在这一页扮键鼠：退到后台、锁屏（Activity 停止）、离开页面立即断开、注销（系统本来也会收回不在前台的应用的注册）。
 * 注册着时保持亮屏，免得熄屏把它断掉。
 */
@Composable
fun HidRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel { c ->
        val app = context.applicationContext
        HidViewModel(
            port = if (bluetoothAdapter(app) != null) HidLink(app) { bluetoothAdapter(app) } else null,
            bluetoothOn = { bluetoothAdapter(app)?.isEnabled == true },
            gyroscope = c.sources.sensor(DataSourceId.GYROSCOPE)?.readings?.map { MotionSample(it.x, it.y, it.z, it.timestampNanos) },
            gravity = c.sources.sensor(DataSourceId.GRAVITY)?.readings?.map { MotionSample(it.x, it.y, it.z, it.timestampNanos) },
        )
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(AppPermission.BLUETOOTH_PERIPHERAL)
    val permissionReady = peripheralPermissionReady(gate.state)
    LaunchedEffect(permissionReady) { vm.setPermissionReady(permissionReady) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) vm.stop() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.stop()
        }
    }
    KeepScreenOn(state.link.registered)

    val discoverable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        vm.onDiscoverableResult(result.resultCode)
    }

    HidScreen(
        state = state,
        permission = gate.state,
        permissionReady = permissionReady,
        actions = HidActions(
            onBack = nav::back,
            onPermissionAction = gate::performNextAction,
            onBluetoothSettings = { openBluetoothSettings(context) },
            onToggle = vm::toggle,
            onRequestDiscoverable = { if (!requestDiscoverable(discoverable)) vm.onDiscoverableResult(0) },
            onConnect = vm::connect,
            onSelectTab = vm::selectTab,
            onKey = vm::pressKey,
            onMedia = vm::pressMedia,
            onClick = vm::click,
            onPointerMode = vm::selectPointerMode,
            onSpeed = vm::selectSpeed,
            onTouchpadMove = vm::touchpadMove,
            onTouchpadRelease = vm::touchpadRelease,
            onTouchpadTap = vm::touchpadTap,
            onAirHeld = vm::setAirHeld,
            onTypingText = vm::setTypingText,
            onToggleTyping = vm::toggleTyping,
        ),
    )
}

/**
 * 弹系统的「允许被发现」对话框；没有能处理它的界面时返回 false。
 * 按钮只在注册以后出现，那时权限闸门已经放行（Android 12 起它要 `BLUETOOTH_ADVERTISE`）。
 */
@SuppressLint("MissingPermission")
private fun requestDiscoverable(launcher: ManagedActivityResultLauncher<Intent, ActivityResult>): Boolean = try {
    launcher.launch(
        Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
            .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS),
    )
    true
} catch (_: ActivityNotFoundException) {
    false
}

/** 页面的回调。 */
class HidActions(
    val onBack: () -> Unit = {},
    val onPermissionAction: () -> Unit = {},
    val onBluetoothSettings: () -> Unit = {},
    val onToggle: () -> Unit = {},
    val onRequestDiscoverable: () -> Unit = {},
    val onConnect: (HidHost) -> Unit = {},
    val onSelectTab: (HidTab) -> Unit = {},
    val onKey: (usage: Int, modifiers: Int) -> Unit = { _, _ -> },
    val onMedia: (Int) -> Unit = {},
    val onClick: (Int) -> Unit = {},
    val onPointerMode: (PointerMode) -> Unit = {},
    val onSpeed: (PointerSpeed) -> Unit = {},
    val onTouchpadMove: (dxDp: Float, dyDp: Float) -> Unit = { _, _ -> },
    val onTouchpadRelease: () -> Unit = {},
    val onTouchpadTap: () -> Unit = {},
    val onAirHeld: (Boolean) -> Unit = {},
    val onTypingText: (String) -> Unit = {},
    val onToggleTyping: () -> Unit = {},
)

/**
 * 蓝牙键鼠页面（无状态）：分类色读数区（状态、一行提示、页签）；等主机时列出配对过的设备；连上以后按页签换按键区；最后是注意和限制。
 * 本机不支持、没权限、蓝牙关着时，读数区的位置换成说明。
 *
 * @param permissionReady 权限闸门放行了（Android 11 及以下没有运行时权限，恒为真）。
 */
@Composable
fun HidScreen(
    state: HidUiState,
    permission: PermissionUiState,
    permissionReady: Boolean,
    actions: HidActions,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val panel = hidPanel(state, permissionReady)
    // 连上了、没能开始时的触感（规则见 HidSession.outcomeHaptic）
    TransitionHaptic(state.phase, origin = "hid") { from, to -> HidSession.outcomeHaptic(from, to) }
    ToolScaffold(
        title = stringResource(R.string.tool_bluetooth_hid),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.hid_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (panel == HidPanel.UNSUPPORTED) {
            null
        } else {
            {
                ToolActionRow(
                    primary = {
                        if (panel == HidPanel.BLUETOOTH_OFF) {
                            PrimaryActionButton(stringResource(R.string.hid_open_settings), actions.onBluetoothSettings, Modifier.fillMaxWidth())
                        } else {
                            val registered = state.link.registered
                            PrimaryActionButton(
                                text = stringResource(if (registered) R.string.hid_stop else R.string.hid_start),
                                onClick = actions.onToggle,
                                modifier = Modifier.fillMaxWidth(),
                                active = registered,
                                activeContainerColor = category.container,
                                activeContentColor = colors.ink,
                                enabled = hidToggleEnabled(state, permissionReady),
                            )
                        }
                    },
                )
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.hid_info_title),
                closeContentDescription = stringResource(R.string.hid_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.hid_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.hid_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.hid_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.hid_info_failure)),
                ),
            )
        },
    ) {
        // 只按种类换；带着当时的数据，退场的那一份照旧画退场前的样子
        PanelSwap(target = PanelTarget(panel, permission, state), key = { it.kind }) { shown ->
            when (shown.kind) {
                HidPanel.UNSUPPORTED -> MessagePanel(R.string.hid_chip_unsupported, R.string.hid_unsupported_text)
                HidPanel.PROMPT -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.hid_rationale),
                    onAction = actions.onPermissionAction,
                    containerColor = category.container,
                )
                HidPanel.BLUETOOTH_OFF -> MessagePanel(R.string.hid_chip_bluetooth_off, R.string.hid_bluetooth_off_text)
                HidPanel.MAIN -> MainPanel(shown.state, actions.onSelectTab)
            }
        }
        if (panel == HidPanel.MAIN) {
            if (state.showHosts) HostsCard(state, actions)
            if (state.link.connected) {
                // 切页签：旧的按键区淡出、新的淡入，高度跟着过渡
                val motion = ToolboxTheme.motion
                AnimatedContent(targetState = state.tab, transitionSpec = { motion.contentSwap() }, label = "hid-tab") { tab ->
                    SwapPane(ToolboxDimens.SectionGapCompact) {
                        when (tab) {
                            HidTab.PRESENTER -> PresenterKeys(actions)
                            HidTab.MEDIA -> MediaKeys(actions)
                            HidTab.MOUSE -> MouseSection(state, actions)
                            HidTab.TYPING -> TypingSection(state, actions)
                        }
                    }
                }
            }
        }
        if (panel == HidPanel.MAIN || panel == HidPanel.PROMPT) {
            NoteBar(
                text = stringResource(R.string.hid_caution),
                label = stringResource(R.string.ui_note_caution),
                tone = NoteTone.Caution,
            )
        }
        NoteBar(text = stringResource(R.string.hid_limit), label = stringResource(R.string.ui_note_limit))
    }
}

/** 主读数区换内容时带上画这一份要用的数据。 */
private data class PanelTarget(val kind: HidPanel, val permission: PermissionUiState, val state: HidUiState)

/** 不能用时代替读数区：状态标签 + 一句原因（照 NFC 页的写法）。 */
@Composable
private fun MessagePanel(chip: Int, text: Int) {
    InstrumentPanel(containerColor = Category.WIRELESS.color.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(chip))
        Text(stringResource(text), style = ToolboxTheme.typography.bodyStrong, color = ToolboxTheme.colors.ink)
    }
}

/** 分类色主读数区：状态、一行提示、四个页签。 */
@Composable
private fun MainPanel(state: HidUiState, onSelectTab: (HidTab) -> Unit) {
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val chip = hidChip(state.link)
        StatusChip(stringResource(chipText(chip)), tone = if (chip == HidChip.FAILED) ChipTone.Alert else ChipTone.Ink)
        Text(
            hintText(state),
            style = typography.secondaryButton,
            color = colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
        SegmentedToggle(
            labels = stringArrayResource(R.array.hid_tabs).toList(),
            selectedIndex = state.tab.ordinal,
            onSelect = { onSelectTab(HidTab.entries[it]) },
        )
    }
}

private fun chipText(chip: HidChip): Int = when (chip) {
    HidChip.IDLE -> R.string.hid_chip_idle
    HidChip.REGISTERING -> R.string.hid_chip_registering
    HidChip.WAITING -> R.string.hid_chip_waiting
    HidChip.CONNECTING -> R.string.hid_chip_connecting
    HidChip.CONNECTED -> R.string.hid_chip_connected
    HidChip.FAILED -> R.string.hid_chip_failed
}

@Composable
private fun hintText(state: HidUiState): String {
    val link = state.link
    val host = link.hostName ?: link.hostAddress?.let { stringResource(R.string.hid_address_tail, macTail(it)) }
    return when (hidHint(link)) {
        HidHint.IDLE -> stringResource(R.string.hid_hint_idle)
        HidHint.REGISTERING -> stringResource(R.string.hid_hint_registering)
        HidHint.WAITING -> state.bluetoothName?.let { stringResource(R.string.hid_hint_waiting, it) }
            ?: stringResource(R.string.hid_hint_waiting_unnamed)
        HidHint.CONNECTING -> host?.let { stringResource(R.string.hid_hint_connecting, it) }
            ?: stringResource(R.string.hid_hint_connecting_unnamed)
        HidHint.CONNECTED -> host?.let { stringResource(R.string.hid_hint_connected, it) }
            ?: stringResource(R.string.hid_hint_connected_unnamed)
        HidHint.FAILED_BUSY -> stringResource(R.string.hid_failed_busy)
        HidHint.FAILED_TIMEOUT -> stringResource(R.string.hid_failed_timeout)
    }
}

// ── 连到哪台设备 ──

@Composable
private fun HostsCard(state: HidUiState, actions: HidActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(
        title = stringResource(R.string.hid_hosts_title),
        trailing = { SmallPillButton(stringResource(R.string.hid_discoverable), actions.onRequestDiscoverable) },
    ) {
        Text(stringResource(R.string.hid_hosts_note), style = typography.note, color = colors.inkSecondary)
        when (state.discoverable) {
            Discoverable.NONE -> Unit
            Discoverable.ON -> Text(
                stringResource(R.string.hid_discoverable_on),
                style = typography.note,
                color = colors.ink,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Discoverable.REFUSED -> Text(
                stringResource(R.string.hid_discoverable_refused),
                style = typography.note,
                color = colors.ink,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        val hosts = state.shownHosts
        if (hosts.isEmpty()) {
            Text(stringResource(R.string.hid_hosts_empty), style = typography.note, color = colors.inkSecondary)
        } else {
            Column {
                val connecting = state.link.hostAddress.takeIf { state.phase == HidPhase.CONNECTING }
                hosts.forEach { host ->
                    key(host.address) {
                        HostRow(
                            host,
                            connecting = host.address == connecting,
                            // 正在连时点别的行没有作用，不给点
                            enabled = state.phase == HidPhase.WAITING_HOST,
                            onClick = { actions.onConnect(host) },
                        )
                    }
                }
            }
        }
    }
}

/** 一台配对过的设备：名称、地址末两段；点一下连它（照蓝牙扫描页的设备行）。 */
@Composable
private fun HostRow(host: HidHost, connecting: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val name = host.name ?: stringResource(R.string.hid_host_unnamed)
    val tail = stringResource(R.string.hid_address_tail, macTail(host.address))
    val caption = if (connecting) listOf(tail, stringResource(R.string.hid_host_connecting)).joinToString(" · ") else tail
    val description = stringResource(R.string.hid_host_description, name, caption)
    val divider = colors.background
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .pressable(
                enabled = enabled,
                onClickLabel = stringResource(R.string.hid_host_action).takeIf { enabled },
                onClick = onClick,
            )
            .semantics { contentDescription = description }
            .padding(top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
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
                color = if (host.name == null) colors.inkSecondary else colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(caption, style = typography.label, color = colors.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ── 翻页 ──

@Composable
private fun PresenterKeys(actions: HidActions) {
    ReadingCardRow {
        KeyCard(R.string.hid_key_page_up, R.string.hid_page_up) { actions.onKey(HidKeys.PAGE_UP, 0) }
        KeyCard(R.string.hid_key_page_down, R.string.hid_page_down, dark = true) { actions.onKey(HidKeys.PAGE_DOWN, 0) }
    }
    ReadingCardRow {
        KeyCard(R.string.hid_key_f5, R.string.hid_slideshow_start, size = ReadingCardSize.Small) { actions.onKey(HidKeys.F5, 0) }
        KeyCard(R.string.hid_key_escape, R.string.hid_slideshow_end, size = ReadingCardSize.Small) { actions.onKey(HidKeys.ESCAPE, 0) }
        KeyCard(R.string.hid_key_period, R.string.hid_blank_screen, size = ReadingCardSize.Small) { actions.onKey(HidKeys.PERIOD, 0) }
    }
}

// ── 媒体 ──

@Composable
private fun MediaKeys(actions: HidActions) {
    ReadingCardRow {
        KeyCard(R.string.hid_key_previous, R.string.hid_previous_track, size = ReadingCardSize.Small) {
            actions.onMedia(ConsumerKeys.PREVIOUS_TRACK)
        }
        KeyCard(R.string.hid_key_play, R.string.hid_play_pause, dark = true, size = ReadingCardSize.Small) {
            actions.onMedia(ConsumerKeys.PLAY_PAUSE)
        }
        KeyCard(R.string.hid_key_next, R.string.hid_next_track, size = ReadingCardSize.Small) {
            actions.onMedia(ConsumerKeys.NEXT_TRACK)
        }
    }
    ReadingCardRow {
        KeyCard(R.string.hid_key_volume_down, R.string.hid_volume_down, size = ReadingCardSize.Small) {
            actions.onMedia(ConsumerKeys.VOLUME_DOWN)
        }
        KeyCard(R.string.hid_key_mute, R.string.hid_mute, size = ReadingCardSize.Small) { actions.onMedia(ConsumerKeys.MUTE) }
        KeyCard(R.string.hid_key_volume_up, R.string.hid_volume_up, size = ReadingCardSize.Small) {
            actions.onMedia(ConsumerKeys.VOLUME_UP)
        }
    }
    ReadingCardRow {
        KeyCard(R.string.hid_key_volume_up, R.string.hid_shutter, caption = R.string.hid_shutter_caption) {
            actions.onMedia(ConsumerKeys.VOLUME_UP)
        }
    }
}

/** 一个按键：可点的读数卡，上面小字是键名，下面是它做什么。不另写按键组件。 */
@Composable
private fun KeyCard(
    key: Int,
    label: Int,
    dark: Boolean = false,
    size: ReadingCardSize = ReadingCardSize.Medium,
    caption: Int? = null,
    onClick: () -> Unit,
) {
    ReadingCard(
        label = stringResource(key),
        value = stringResource(label),
        dark = dark,
        size = size,
        numeric = false,
        caption = caption?.let { stringResource(it) },
        onClick = onClick,
    )
}

// ── 鼠标 ──

@Composable
private fun MouseSection(state: HidUiState, actions: HidActions) {
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    OptionGroup(
        labels = stringArrayResource(R.array.hid_pointer_modes).toList(),
        selectedIndex = state.pointerMode.ordinal,
        onSelect = { actions.onPointerMode(PointerMode.entries[it]) },
        modifier = Modifier.fillMaxWidth(),
        disabledIndices = if (state.hasGyroscope) emptySet() else setOf(PointerMode.AIR.ordinal),
    )
    if (!state.hasGyroscope) {
        Text(stringResource(R.string.hid_no_gyroscope), style = typography.note, color = colors.inkSecondary)
    }
    val air = state.pointerMode == PointerMode.AIR
    val latest = rememberUpdatedState(actions)
    val hint = stringResource(if (air) R.string.hid_air_hint else R.string.hid_touchpad_hint)
    InstrumentStage(
        containerColor = category.container,
        modifier = Modifier
            .pointerArea(air, latest)
            .semantics { contentDescription = hint },
    ) {
        Text(
            hint,
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(horizontal = 32.dp)
                .clearAndSetSemantics {},
        )
    }
    ReadingCardRow {
        KeyCard(R.string.hid_mouse_label, R.string.hid_left_button, size = ReadingCardSize.Small) { actions.onClick(MOUSE_LEFT) }
        KeyCard(R.string.hid_mouse_label, R.string.hid_right_button, size = ReadingCardSize.Small) { actions.onClick(MOUSE_RIGHT) }
    }
    ControlCard {
        LabeledOptions(
            label = stringResource(R.string.hid_speed_label),
            labels = stringArrayResource(R.array.hid_speeds).toList(),
            selectedIndex = state.speed.ordinal,
            onSelect = { actions.onSpeed(PointerSpeed.entries[it]) },
        )
    }
}

/**
 * 触控区的手势。手势照直尺页的写法：按下就消费，页面不会跟着滚。
 * - 触控板：拖动发位移，按下到抬起不到 200 ms 且移动不到 8 dp 算轻点（左键）。
 * - 空中鼠标：按住期间转动手机，松手或手势被打断都算松开。
 */
private fun Modifier.pointerArea(air: Boolean, actions: State<HidActions>): Modifier =
    pointerInput(air) {
        val latest by actions
        if (air) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                latest.onAirHeld(true)
                try {
                    do {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                } finally {
                    latest.onAirHeld(false)
                }
            }
        } else {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                var travelPx = 0f
                val completed = try {
                    drag(down.id) { change ->
                        val d = change.positionChange()
                        change.consume()
                        travelPx += d.getDistance()
                        latest.onTouchpadMove(d.x.toDp().value, d.y.toDp().value)
                    }
                } finally {
                    latest.onTouchpadRelease()
                }
                val up = currentEvent.changes.firstOrNull { it.id == down.id }
                val duration = (up?.uptimeMillis ?: down.uptimeMillis) - down.uptimeMillis
                if (completed && isTap(duration, travelPx.toDp().value)) latest.onTouchpadTap()
            }
        }
    }

/** 一组选项上面一行小字（照蓝牙扫描页的筛选）。 */
@Composable
private fun LabeledOptions(label: String, labels: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary)
        OptionGroup(labels = labels, selectedIndex = selectedIndex, onSelect = onSelect, modifier = Modifier.fillMaxWidth())
    }
}

// ── 键入 ──

@Composable
private fun TypingSection(state: HidUiState, actions: HidActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val total = state.typingTotal
    ControlCard(
        title = stringResource(R.string.hid_typing_title),
        trailing = {
            SmallPillButton(
                text = stringResource(if (state.typing) R.string.hid_typing_stop else R.string.hid_typing_send),
                onClick = actions.onToggleTyping,
                enabled = state.typing || total > 0,
            )
        },
    ) {
        TypingField(state.typingText, readOnly = state.typing, onText = actions.onTypingText)
        Text(
            stringResource(R.string.hid_typing_note, total, state.typingSent),
            style = typography.note,
            color = colors.inkSecondary,
        )
    }
}

/** 要发的文字：多行，最多显示 6 行（照 NFC 页的写入框）。发送期间只读：发出去的是按下「发送」那一刻的文字。 */
@Composable
private fun TypingField(initial: String, readOnly: Boolean, onText: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = rememberTextFieldState(initial)
    val update by rememberUpdatedState(onText)
    val description = stringResource(R.string.hid_typing_field)
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { update(it) }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.card)
            .background(colors.track)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        if (field.text.isEmpty()) {
            Text(stringResource(R.string.hid_typing_hint), style = typography.cardTitle, color = colors.inkSecondary)
        }
        BasicTextField(
            state = field,
            readOnly = readOnly,
            textStyle = typography.cardTitle.copy(color = colors.ink),
            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
            cursorBrush = SolidColor(colors.ink),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = description },
        )
    }
}

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.BLUETOOTH_PERIPHERAL, PermissionStatus.Granted)

private val previewHosts = listOf(
    HidHost("工作笔记本", "4C:11:AE:02:3A:9F"),
    HidHost("客厅电视盒子", "D8:3B:BF:6E:11:C0"),
    HidHost(null, "70:B3:D5:12:7E:04"),
)

private fun previewState(
    phase: HidPhase = HidPhase.IDLE,
    tab: HidTab = HidTab.PRESENTER,
    failure: HidFailure? = null,
): HidUiState {
    val connected = phase == HidPhase.CONNECTED
    return HidUiState(
        link = HidLinkState(
            phase = phase,
            proxyReady = true,
            failure = failure,
            hostName = if (connected) previewHosts[0].name else null,
            hostAddress = if (connected) previewHosts[0].address else null,
        ),
        hasGyroscope = true,
        bluetoothName = "Pixel 8",
        hosts = previewHosts,
        tab = tab,
        typingText = if (tab == HidTab.TYPING) "Hello, world!" else "",
        typingSent = if (tab == HidTab.TYPING) 5 else 0,
        typing = tab == HidTab.TYPING,
        typingSending = if (tab == HidTab.TYPING) typeableCount("Hello, world!") else 0,
    )
}

@Preview(name = "蓝牙键鼠 · 未开始", widthDp = 390, heightDp = 1100)
@Composable
private fun HidIdlePreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 等待主机", widthDp = 390, heightDp = 1400)
@Composable
private fun HidWaitingPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.WAITING_HOST).copy(discoverable = Discoverable.ON), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 已连接 · 翻页", widthDp = 390, heightDp = 1300)
@Composable
private fun HidPresenterPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.PRESENTER), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 已连接 · 媒体", widthDp = 390, heightDp = 1400)
@Composable
private fun HidMediaPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.MEDIA), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 已连接 · 鼠标", widthDp = 390, heightDp = 1700)
@Composable
private fun HidMousePreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.MOUSE), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 已连接 · 键入", widthDp = 390, heightDp = 1400)
@Composable
private fun HidTypingPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.TYPING), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun HidUnsupportedPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(HidUiState(link = HidLinkState(phase = HidPhase.UNSUPPORTED)), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 没权限", widthDp = 390, heightDp = 1000)
@Composable
private fun HidPromptPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(
        previewState(),
        PermissionUiState(AppPermission.BLUETOOTH_PERIPHERAL, PermissionStatus.NotRequested),
        false,
        HidActions(),
    )
}

@Preview(name = "蓝牙键鼠 · 蓝牙关闭", widthDp = 390, heightDp = 1000)
@Composable
private fun HidBluetoothOffPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.BLUETOOTH_OFF), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 没能开始", widthDp = 390, heightDp = 1100)
@Composable
private fun HidFailedPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.FAILED, failure = HidFailure.REFUSED), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 360 dp 大字", widthDp = 360, heightDp = 1900, fontScale = 1.3f)
@Composable
private fun HidLargeTextPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.MEDIA), granted, true, HidActions())
}
