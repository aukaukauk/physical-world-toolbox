package dev.toolbox.feature.csranging

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.BleAdvertiser
import dev.toolbox.core.bleperipheral.bluetoothAdapter
import dev.toolbox.core.bleperipheral.openBluetoothSettings
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.macTail
import dev.toolbox.feature.uwb.UwbFormat
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled

/**
 * 蓝牙测距入口。签名固定，导航图直接调用。
 *
 * 只在这一页测：退到后台、锁屏（Activity 停止）、离开页面立即停。进行中保持亮屏，免得熄屏把测距停掉。
 */
@Composable
fun CsRangingRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel { c ->
        val app = context.applicationContext
        CsRangingViewModel(
            hasFeature = c.hardware.has(Hardware.BLUETOOTH_CS),
            createPort = {
                // ViewModel 只在系统版本够的时候才调这里；写成 if 才能让 lint 认出版本判断
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                    CsRanger(app)
                } else {
                    error("android.ranging needs API 36")
                }
            },
            advertiser = BleAdvertiser({ bluetoothAdapter(app) }),
            scans = c.sources.bluetooth?.readings,
            bluetoothOn = { bluetoothAdapter(app)?.isEnabled == true },
        )
    }
    val state by vm.state.collectAsStateWhenSettled()
    val settled by rememberPageSettled()
    val leaving by rememberPageLeaving()

    // 系统版本太低、没有硬件：不申请权限，直接说明
    var permission: PermissionUiState? = null
    var onPermissionAction: () -> Unit = {}
    if (vm.usable) {
        val gate = rememberPermissionGate(AppPermission.BLE_CS_RANGING)
        permission = gate.state
        onPermissionAction = gate::performNextAction
        val active = gate.state.isReady && settled && !leaving
        LaunchedEffect(active) { vm.setActive(active) }
    }

    // 退到后台、锁屏、离开页面：立即停
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) vm.stop() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.stop()
        }
    }
    KeepScreenOn(state.running)

    CsRangingScreen(
        state = state,
        permission = permission,
        actions = CsRangingActions(
            onBack = nav::back,
            onPermissionAction = onPermissionAction,
            onBluetoothSettings = { openBluetoothSettings(context) },
            onToggle = vm::toggle,
            onSelectRole = vm::selectRole,
            onPick = vm::pick,
            onRetry = vm::retry,
        ),
    )
}

/** 页面的回调，打包成一个免得参数表太长。 */
class CsRangingActions(
    val onBack: () -> Unit = {},
    val onPermissionAction: () -> Unit = {},
    val onBluetoothSettings: () -> Unit = {},
    val onToggle: () -> Unit = {},
    val onSelectRole: (CsRole) -> Unit = {},
    val onPick: (CsCandidate) -> Unit = {},
    val onRetry: () -> Unit = {},
)

/**
 * 蓝牙测距页面（无状态）：分类色读数区（状态、距离、当前阶段）+ 三张读数卡 + 选角色和对端的白卡片 + 两条提示。
 * 不能测的几种原因、权限提示都在读数区的位置上换。
 *
 * @param permission 「附近设备」（蓝牙测距）权限；系统版本太低或没有硬件时为 null（不申请）。
 */
@Composable
fun CsRangingScreen(
    state: CsUiState,
    permission: PermissionUiState?,
    actions: CsRangingActions,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SIZE_ANGLE.color
    val colors = ToolboxTheme.colors
    val permissionReady = permission?.isReady
    val panel = csPanel(state, permissionReady)
    val unsupported = panel == CsPanel.TOO_OLD || panel == CsPanel.NO_HARDWARE
    ToggleHaptic(on = state.running, origin = "csranging")
    ToolScaffold(
        title = stringResource(R.string.tool_ble_cs_ranging),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.csranging_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    if (panel == CsPanel.BLUETOOTH_OFF && !state.running) {
                        PrimaryActionButton(
                            stringResource(R.string.csranging_open_settings),
                            actions.onBluetoothSettings,
                            Modifier.fillMaxWidth(),
                        )
                    } else {
                        PrimaryActionButton(
                            text = stringResource(primaryText(state)),
                            onClick = actions.onToggle,
                            modifier = Modifier.fillMaxWidth(),
                            active = state.running,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            enabled = csToggleEnabled(state, permissionReady),
                        )
                    }
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.csranging_info_title),
                closeContentDescription = stringResource(R.string.csranging_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.csranging_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.csranging_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.csranging_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.csranging_info_failure)),
                ),
            )
        },
    ) {
        // 不能测的几种原因 / 权限提示 / 读数区之间换：只按种类换，读数不触发过渡。
        // 带着当时的权限状态和页面状态，退场的那一份照旧画退场前的样子
        PanelSwap(target = CsPanelTarget(panel, permission, state), key = { it.kind }) { shown ->
            when (shown.kind) {
                CsPanel.TOO_OLD -> MessagePanel(stringResource(R.string.csranging_too_old))
                CsPanel.NO_HARDWARE -> MessagePanel(stringResource(R.string.csranging_no_hardware))
                CsPanel.PROMPT -> shown.permission?.let {
                    PermissionPrompt(
                        state = it,
                        rationale = stringResource(R.string.csranging_rationale),
                        onAction = actions.onPermissionAction,
                        containerColor = category.container,
                    )
                }
                CsPanel.BLUETOOTH_OFF -> BluetoothOffPanel()
                CsPanel.UNAVAILABLE -> MessagePanel(stringResource(R.string.csranging_unavailable), actions.onRetry)
                CsPanel.READING -> ReadingPanel(shown.state)
            }
        }
        ReadingCards(state.takeUnless { unsupported })
        if (panel == CsPanel.READING) {
            PeerCard(state, actions)
            NoteBar(
                text = stringResource(R.string.csranging_caution),
                label = stringResource(R.string.ui_note_caution),
                tone = NoteTone.Caution,
            )
        }
        NoteBar(text = stringResource(R.string.csranging_reference), label = stringResource(R.string.ui_note_reference))
    }
}

/** 主读数区换内容时带上画这一份要用的数据。 */
private data class CsPanelTarget(val kind: CsPanel, val permission: PermissionUiState?, val state: CsUiState)

@StringRes
private fun primaryText(state: CsUiState): Int = when {
    state.phase.ranging -> R.string.csranging_stop_ranging
    state.running -> R.string.csranging_stop
    state.role == CsRole.INITIATOR -> R.string.csranging_find
    else -> R.string.csranging_start
}

/** 本机不能测时代替读数区的一段说明，需要时带「重试」。 */
@Composable
private fun MessagePanel(text: String, onRetry: (() -> Unit)? = null) {
    val colors = ToolboxTheme.colors
    InstrumentPanel(containerColor = Category.SIZE_ANGLE.color.container, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(text, style = ToolboxTheme.typography.cardTitle, color = colors.ink)
        if (onRetry != null) {
            SmallPillButton(text = stringResource(R.string.csranging_retry), onClick = onRetry, containerColor = colors.card)
        }
    }
}

/** 蓝牙关着：状态标签 + 一句说明，底栏换成「打开蓝牙设置」。 */
@Composable
private fun BluetoothOffPanel() {
    InstrumentPanel(containerColor = Category.SIZE_ANGLE.color.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(R.string.csranging_chip_bluetooth_off))
        Text(stringResource(R.string.csranging_bluetooth_off), style = ToolboxTheme.typography.bodyStrong, color = ToolboxTheme.colors.ink)
    }
}

/** 分类色主读数区：状态、距离、当前阶段的说明。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadingPanel(state: CsUiState) {
    val category = Category.SIZE_ANGLE.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            val alert = state.phase == CsPhase.PEER_LOST || state.phase == CsPhase.FAILED
            StatusChip(stringResource(chipText(state)), tone = if (alert) ChipTone.Alert else ChipTone.Ink)
            Text(stringResource(R.string.csranging_needs_peer), style = typography.sectionLabel, color = category.onContainerSecondary)
        }
        val distance = UwbFormat.distance(state.session.reading?.meters?.toFloat()) ?: missing
        val description = stringResource(R.string.csranging_distance_description, distance)
        HeroReading(
            value = distance,
            unit = stringResource(R.string.csranging_unit_meters),
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        statusText(state)?.let {
            Text(
                it,
                style = typography.bodyStrong,
                color = colors.ink,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@StringRes
private fun chipText(state: CsUiState): Int = when (state.phase) {
    CsPhase.SCANNING -> R.string.csranging_chip_scanning
    CsPhase.CONNECTING -> R.string.csranging_chip_connecting
    CsPhase.BONDING -> R.string.csranging_chip_bonding
    CsPhase.STARTING -> R.string.csranging_chip_starting
    CsPhase.RANGING -> R.string.csranging_chip_ranging
    CsPhase.PEER_LOST -> R.string.csranging_chip_peer_lost
    CsPhase.ADVERTISING -> R.string.csranging_chip_advertising
    CsPhase.FAILED -> R.string.csranging_chip_failed
    CsPhase.IDLE -> when {
        state.support == CsSupport.CHECKING -> R.string.csranging_chip_preparing
        state.session.reading != null -> R.string.csranging_chip_stopped
        else -> R.string.csranging_chip_idle
    }
}

/** 读数区里的一句当前阶段的说明。测距正常、停止后有读数时不写。 */
@Composable
private fun statusText(state: CsUiState): String? = when (state.phase) {
    CsPhase.IDLE -> when {
        state.support == CsSupport.CHECKING -> stringResource(R.string.csranging_status_preparing)
        state.session.reading != null -> null
        state.role == CsRole.INITIATOR -> stringResource(R.string.csranging_status_idle_initiator)
        else -> stringResource(R.string.csranging_status_idle_responder)
    }
    CsPhase.SCANNING -> stringResource(R.string.csranging_status_scanning)
    CsPhase.CONNECTING -> stringResource(
        R.string.csranging_status_connecting,
        state.session.peer?.let(::macTail) ?: stringResource(R.string.value_missing),
    )
    CsPhase.BONDING -> stringResource(R.string.csranging_status_bonding)
    CsPhase.STARTING -> stringResource(R.string.csranging_status_starting)
    CsPhase.RANGING -> null
    CsPhase.PEER_LOST -> stringResource(R.string.csranging_status_peer_lost)
    CsPhase.ADVERTISING -> stringResource(R.string.csranging_status_advertising)
    CsPhase.FAILED -> stringResource(failureText(state.session))
}

@StringRes
private fun failureText(session: CsSession): Int = when (session.failure ?: CsFailure.UNKNOWN) {
    CsFailure.CONNECT_FAILED -> R.string.csranging_failure_connect
    CsFailure.BOND_REJECTED -> R.string.csranging_failure_bond
    CsFailure.BOND_TIMEOUT -> R.string.csranging_failure_bond_timeout
    CsFailure.BOND_FAILED -> R.string.csranging_failure_bond_failed
    CsFailure.SESSION_UNAVAILABLE -> R.string.csranging_failure_session
    CsFailure.NO_PERMISSION -> R.string.csranging_failure_permission
    CsFailure.REMOTE_ENDED -> R.string.csranging_failure_remote
    CsFailure.UNSUPPORTED -> R.string.csranging_failure_unsupported
    CsFailure.SYSTEM_POLICY -> R.string.csranging_failure_system
    CsFailure.NO_PEERS -> R.string.csranging_failure_no_peers
    CsFailure.UNKNOWN -> R.string.csranging_failure_unknown
    CsFailure.ADVERTISE_FAILED -> when (session.advertiseFailure) {
        AdvertiseFailure.UNSUPPORTED -> R.string.csranging_failure_advertise_unsupported
        AdvertiseFailure.TOO_MANY -> R.string.csranging_failure_advertise_busy
        AdvertiseFailure.NO_PERMISSION -> R.string.csranging_failure_permission
        AdvertiseFailure.BLUETOOTH_OFF -> R.string.csranging_failure_system
        else -> R.string.csranging_failure_advertise
    }
}

/** 三张读数卡：置信度、上次读数多久以前、实测刷新率。 */
@Composable
private fun ReadingCards(state: CsUiState?) {
    val missing = stringResource(R.string.value_missing)
    val reading = state?.session?.reading
    ReadingCardRow {
        val confidence = when (csConfidence(reading?.confidence)) {
            CsConfidence.HIGH -> stringResource(R.string.csranging_confidence_high)
            CsConfidence.MEDIUM -> stringResource(R.string.csranging_confidence_medium)
            CsConfidence.LOW -> stringResource(R.string.csranging_confidence_low)
            null -> missing
        }
        ReadingCard(
            label = stringResource(R.string.csranging_confidence),
            value = confidence,
            dark = true,
            size = ReadingCardSize.Small,
            numeric = false,
        )
        val age = UwbFormat.age(state?.ageNanos)
        ReadingCard(
            label = stringResource(R.string.csranging_age),
            value = age?.let { stringResource(R.string.csranging_age_value, it) } ?: missing,
            size = ReadingCardSize.Small,
            caption = if (age != null) stringResource(R.string.csranging_age_caption) else null,
        )
        ReadingCard(
            label = stringResource(R.string.csranging_rate),
            value = UwbFormat.rate(state?.rateHz)?.let { stringResource(R.string.csranging_rate_value, it) } ?: missing,
            size = ReadingCardSize.Small,
        )
    }
}

/** 对端卡：选角色；发起方列候选，响应方一句等待说明。 */
@Composable
private fun PeerCard(state: CsUiState, actions: CsRangingActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.csranging_peer_title)) {
        OptionGroup(
            labels = listOf(stringResource(R.string.csranging_role_initiator), stringResource(R.string.csranging_role_responder)),
            selectedIndex = state.role.ordinal,
            onSelect = { actions.onSelectRole(CsRole.entries[it]) },
            disabledIndices = if (state.running) setOf(1 - state.role.ordinal) else emptySet(),
        )
        Text(stringResource(R.string.csranging_steps), style = typography.note, color = colors.inkSecondary)
        when (state.role) {
            CsRole.INITIATOR -> CandidateList(state, actions.onPick)
            CsRole.RESPONDER ->
                Text(stringResource(R.string.csranging_responder_wait), style = typography.bodyStrong, color = colors.ink)
        }
    }
}

/** 发起方的候选列表：带本应用标记的在前，最多 20 行；空的时候按原因说一句。 */
@Composable
private fun CandidateList(state: CsUiState, onPick: (CsCandidate) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val empty = csEmptyReason(state.phase, state.scan, state.candidates)
    if (empty != null) {
        val text = when (empty) {
            CsEmptyReason.NOT_STARTED -> stringResource(R.string.csranging_empty_not_started)
            CsEmptyReason.STARTING -> stringResource(R.string.csranging_empty_starting)
            CsEmptyReason.SCANNING -> stringResource(R.string.csranging_empty_scanning)
            CsEmptyReason.THROTTLED -> stringResource(R.string.csranging_empty_throttled)
            CsEmptyReason.FAILED -> state.scanFailure?.let { stringResource(R.string.csranging_empty_failed_code, it) }
                ?: stringResource(R.string.csranging_empty_failed)
            CsEmptyReason.BLOCKED -> stringResource(R.string.csranging_empty_blocked)
            CsEmptyReason.PICKED -> stringResource(
                R.string.csranging_current_peer,
                state.session.peer?.let(::macTail) ?: stringResource(R.string.value_missing),
            )
        }
        if (empty == CsEmptyReason.PICKED) {
            Text(text, style = typography.bodyStrong, color = colors.ink)
        } else {
            Text(text, style = typography.note, color = colors.inkSecondary)
        }
        return
    }
    val unnamed = stringResource(R.string.csranging_unnamed)
    val rowMotion = rememberRowMotion()
    // 增删时新行淡入、其余的滑到新位置
    LookaheadScope {
        val lookahead = this.takeIf { rowMotion }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            state.candidates.forEach { row ->
                key(row.address) { MotionRow(lookahead) { CandidateRow(row, unnamed) { onPick(row) } } }
            }
        }
    }
}

@Composable
private fun CandidateRow(row: CsCandidate, unnamed: String, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val name = row.name ?: unnamed
    val rssi = csSignedDbm(row.rssiDbm)
    val description = stringResource(
        if (row.marked) R.string.csranging_row_description_marked else R.string.csranging_row_description,
        name,
        rssi,
    )
    val divider = colors.background
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .pressable(onClickLabel = stringResource(R.string.csranging_row_action), onClick = onClick)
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
            Text(stringResource(R.string.csranging_address_tail, row.tail), style = typography.label, color = colors.inkSecondary)
        }
        if (row.marked) {
            Tag(stringResource(R.string.csranging_tag_this_app), Modifier.clearAndSetSemantics {}, compact = true)
        }
        NumericText(
            stringResource(R.string.csranging_dbm, rssi),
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

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.BLE_CS_RANGING, PermissionStatus.Granted)
private val sampleReading = CsReading(meters = 2.37, confidence = 2, receivedNanos = 0L)
private val sampleCandidates = listOf(
    CsCandidate("00:11:22:33:3A:9F", "Pixel 10", "3A:9F", -58, marked = true),
    CsCandidate("00:11:22:33:7C:01", null, "7C:01", -71, marked = false),
)

@Composable
private fun CsPreview(state: CsUiState, permission: PermissionUiState? = granted) {
    ToolboxTheme(reducedMotion = true) {
        CsRangingScreen(state, permission, CsRangingActions())
    }
}

@Preview(name = "测距中 · 发起方", widthDp = 390, heightDp = 1500)
@Composable
private fun CsRangingPreview() = CsPreview(
    CsUiState(
        support = CsSupport.READY,
        session = CsSession(phase = CsPhase.RANGING, peer = "00:11:22:33:3A:9F", reading = sampleReading),
        ageNanos = 200_000_000L,
        rateHz = 4.9,
    ),
)

@Preview(name = "找对端", widthDp = 390, heightDp = 1500)
@Composable
private fun CsScanningPreview() = CsPreview(
    CsUiState(
        support = CsSupport.READY,
        session = CsSession(phase = CsPhase.SCANNING),
        scan = BleScanState.SCANNING,
        candidates = sampleCandidates,
    ),
)

@Preview(name = "正在配对", widthDp = 390, heightDp = 1500)
@Composable
private fun CsBondingPreview() = CsPreview(
    CsUiState(support = CsSupport.READY, session = CsSession(phase = CsPhase.BONDING, peer = "00:11:22:33:3A:9F")),
)

@Preview(name = "失败 · 对端不支持", widthDp = 390, heightDp = 1500)
@Composable
private fun CsFailedPreview() = CsPreview(
    CsUiState(support = CsSupport.READY, session = CsSession(phase = CsPhase.FAILED, failure = CsFailure.UNSUPPORTED)),
)

@Preview(name = "响应方 · 等待 · 360 dp 大字", widthDp = 360, heightDp = 1700, fontScale = 1.3f)
@Composable
private fun CsResponderPreview() = CsPreview(
    CsUiState(support = CsSupport.READY, role = CsRole.RESPONDER, session = CsSession(phase = CsPhase.ADVERTISING)),
)

@Preview(name = "蓝牙关着", widthDp = 390, heightDp = 1000)
@Composable
private fun CsBluetoothOffPreview() = CsPreview(CsUiState(support = CsSupport.READY, bluetoothOn = false))

@Preview(name = "没有权限", widthDp = 390, heightDp = 1000)
@Composable
private fun CsPermissionPreview() = CsPreview(
    CsUiState(),
    permission = PermissionUiState(AppPermission.BLE_CS_RANGING, PermissionStatus.NotRequested),
)

@Preview(name = "本机不支持", widthDp = 390, heightDp = 900)
@Composable
private fun CsNoHardwarePreview() = CsPreview(CsUiState(support = CsSupport.NO_HARDWARE), permission = null)

@Preview(name = "系统版本太低", widthDp = 390, heightDp = 900)
@Composable
private fun CsTooOldPreview() = CsPreview(CsUiState(support = CsSupport.TOO_OLD), permission = null)
