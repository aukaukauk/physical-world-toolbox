package dev.toolbox.feature.csranging

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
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
import dev.toolbox.feature.blescan.signalFraction
import dev.toolbox.ui.color
import dev.toolbox.ui.components.DeviceGlyph
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.GraphicPanel
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SignalList
import dev.toolbox.ui.components.SignalRow
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.deviceGlyph
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberPresence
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
 * 蓝牙测距页面（无状态）：主读数区是距离和一把尺子，没测出来之前写进行到哪一步；下面选角色，再下面是候选列表或读数的白卡片。
 * 不能测的几种原因、权限提示都在读数区的位置上换；对端丢失、失败的原因在读数区下面展开。用法写在说明卡里。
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
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val permissionReady = permission?.isReady
    val panel = csPanel(state, permissionReady)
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
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.csranging_steps)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.csranging_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.csranging_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.csranging_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_caution), stringResource(R.string.csranging_caution)),
                ),
            )
        },
    ) {
        // 不能测的几种原因 / 权限提示 / 读数区之间换：只按种类换，读数不触发过渡。
        // 带着当时的权限状态和页面状态，退场的那一份照旧画退场前的样子
        FollowedBy(
            // 对端丢失、失败：读数区下面展开一条深色提示写明原因；平时读数区外不放说明文字
            value = warningText(state).takeIf { panel == CsPanel.READING },
            gap = ToolboxDimens.SectionGapCompact,
            above = {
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
                        // 蓝牙关着：底栏换成「打开蓝牙设置」
                        CsPanel.BLUETOOTH_OFF -> MessagePanel(stringResource(R.string.csranging_bluetooth_off))
                        CsPanel.UNAVAILABLE -> MessagePanel(stringResource(R.string.csranging_unavailable), actions.onRetry)
                        CsPanel.READING -> ReadingPanel(shown.state)
                    }
                }
            },
            below = {
                NoteBar(
                    text = it,
                    tone = NoteTone.Caution,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            },
        )
        if (panel == CsPanel.READING) {
            SegmentedToggle(
                labels = listOf(stringResource(R.string.csranging_role_initiator), stringResource(R.string.csranging_role_responder)),
                selectedIndex = state.role.ordinal,
                onSelect = { actions.onSelectRole(CsRole.entries[it]) },
                disabledIndices = if (state.running) setOf(1 - state.role.ordinal) else emptySet(),
            )
            val motion = ToolboxTheme.motion
            AnimatedContent(targetState = csBelow(state), transitionSpec = { motion.contentSwap() }, label = "cs-below") { below ->
                SwapPane(ToolboxDimens.SectionGapCompact) {
                    when (below) {
                        CsBelow.CANDIDATES -> CandidateList(state, actions.onPick)
                        CsBelow.READINGS -> ReadingTiles(state)
                        CsBelow.NONE -> Unit
                    }
                }
            }
        }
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
    InstrumentPanel(containerColor = Category.WIRELESS.color.container, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(text, style = ToolboxTheme.typography.cardTitle, color = colors.ink)
        if (onRetry != null) {
            SmallPillButton(text = stringResource(R.string.csranging_retry), onClick = onRetry, containerColor = colors.card)
        }
    }
}

/** 主读数区：距离，下面一把尺子，手机在左边、对方是尺上的圆点。没测出来之前数字的位置写进行到哪一步。 */
@Composable
private fun ReadingPanel(state: CsUiState) {
    val meters = state.session.reading?.meters?.takeUnless { state.phase.showsStep }
    val distance = RangeFormat.distance(meters?.toFloat())
    val step = stepText(state)?.let { stringResource(it) }
    GraphicPanel(
        containerColor = Category.WIRELESS.color.container,
        value = distance,
        unit = stringResource(R.string.csranging_unit_meters),
        description = step ?: stringResource(R.string.csranging_distance_description, distance ?: stringResource(R.string.value_missing)),
        sentence = step,
    ) { Ruler(meters) }
}

/** 尺子：量程跟着距离换档，圆点滑过去；没有读数时只有底槽和刻度。 */
@Composable
private fun Ruler(meters: Double?) {
    val colors = ToolboxTheme.colors
    val pink = Category.WIRELESS.color.container
    val style = ToolboxTheme.typography.numericLabel
    val measurer = rememberTextMeasurer()
    var max by remember { mutableIntStateOf(rulerMax(RULER_START, meters)) }
    LaunchedEffect(meters) { max = rulerMax(max, meters) }
    val last = rememberLastNonNull(meters)
    val along = animateFloatAsState(
        ((last ?: 0.0) / max).toFloat().coerceIn(0f, 1f),
        ToolboxTheme.motion.readingSettle(),
        label = "cs-ruler",
    )
    val presence = rememberPresence(meters != null)
    val labels = List(RULER_DIVISIONS + 1) { rulerLabel(max, it) }
    Canvas(Modifier.fillMaxWidth().height(150.dp)) {
        val start = 46.dp.toPx()
        val length = size.width - 32.dp.toPx() - start
        val y = 52.dp.toPx()
        val bar = 14.dp.toPx()
        val from = Offset(start, y)
        drawLine(colors.card.copy(alpha = 0.5f), from, Offset(start + length, y), bar, StrokeCap.Round)
        val alpha = presence.value
        val peer = Offset(start + length * along.value, y)
        if (alpha > 0f) drawLine(colors.ink, from, peer, bar, StrokeCap.Round, alpha = alpha)
        val phone = 66.dp.toPx()
        deviceGlyph(DeviceGlyph.PHONE, Offset(start - phone / 2, y - phone / 2), phone, colors.ink, pink)
        if (alpha > 0f) {
            drawCircle(colors.ink, 20.dp.toPx(), peer, alpha)
            drawCircle(colors.card, 10.dp.toPx(), peer, alpha)
        }
        labels.forEachIndexed { i, label ->
            val text = measurer.measure(label, style)
            val x = start + length * i / RULER_DIVISIONS - text.size.width / 2
            drawText(text, colors.ink, Offset(x, y + 62.dp.toPx() - text.size.height / 2))
        }
    }
}

/** 刚打开时的量程（米）。 */
private const val RULER_START = 5

/** 数字的位置写的一步；有读数、还没开始时没有。 */
@StringRes
private fun stepText(state: CsUiState): Int? = when (state.phase) {
    CsPhase.SCANNING -> if (state.candidates.isEmpty()) R.string.csranging_state_searching else R.string.csranging_state_scanning
    CsPhase.CONNECTING -> R.string.csranging_state_connecting
    CsPhase.BONDING -> R.string.csranging_state_bonding
    CsPhase.STARTING -> R.string.csranging_state_starting
    CsPhase.ADVERTISING -> R.string.csranging_state_advertising
    CsPhase.FAILED -> R.string.csranging_state_failed.takeIf { state.session.reading == null }
    CsPhase.IDLE, CsPhase.RANGING, CsPhase.PEER_LOST -> null
}

/** 读数区下面那条提示的文字：对端丢失、失败原因。其余时候没有。 */
@Composable
private fun warningText(state: CsUiState): String? = when (state.phase) {
    CsPhase.PEER_LOST -> stringResource(R.string.csranging_status_peer_lost)
    CsPhase.FAILED -> stringResource(failureText(state.session))
    else -> null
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

/** 可信度、实测刷新率，点过一台以后再加上对方是谁。 */
@Composable
private fun ReadingTiles(state: CsUiState) {
    val reading = state.session.reading?.takeUnless { state.phase.showsStep }
    ReadingCardRow {
        ReadingTile(
            stringResource(R.string.csranging_confidence),
            value = null,
            unit = null,
            sentence = when (csConfidence(reading?.confidence)) {
                CsConfidence.HIGH -> stringResource(R.string.csranging_confidence_high)
                CsConfidence.MEDIUM -> stringResource(R.string.csranging_confidence_medium)
                CsConfidence.LOW -> stringResource(R.string.csranging_confidence_low)
                null -> null
            },
        )
        ReadingTile(stringResource(R.string.csranging_rate), RangeFormat.rate(state.rateHz), stringResource(R.string.csranging_unit_rate))
    }
    val peer = state.session.peer ?: return
    ReadingTile(
        stringResource(R.string.csranging_peer),
        value = null,
        unit = null,
        sentence = state.peerName ?: stringResource(R.string.csranging_address_tail, macTail(peer)),
    )
}

/** 候选列表：带本应用标记的在前，最多 20 行，点一台就连。空的时候只在扫描不了（系统限流、失败、定位关着）时写原因。 */
@Composable
private fun CandidateList(state: CsUiState, onPick: (CsCandidate) -> Unit) {
    val notice = when (csEmptyReason(state.phase, state.scan, state.candidates)) {
        CsEmptyReason.THROTTLED -> stringResource(R.string.csranging_empty_throttled)
        CsEmptyReason.FAILED -> state.scanFailure?.let { stringResource(R.string.csranging_empty_failed_code, it) }
            ?: stringResource(R.string.csranging_empty_failed)
        CsEmptyReason.BLOCKED -> stringResource(R.string.csranging_empty_blocked)
        else -> null
    }
    if (notice != null) NoteBar(notice, tone = NoteTone.Caution)
    if (state.candidates.isEmpty()) return
    val rowMotion = rememberRowMotion()
    // 增删时新行淡入、其余的滑到新位置
    LookaheadScope {
        val lookahead = this.takeIf { rowMotion }
        SignalList {
            state.candidates.forEach { row -> key(row.address) { MotionRow(lookahead) { CandidateRow(row) { onPick(row) } } } }
        }
    }
}

/** 一行候选；开着本应用「响应方」的那一台在地址后面注明。 */
@Composable
private fun CandidateRow(row: CsCandidate, onClick: () -> Unit) {
    val name = row.name ?: stringResource(R.string.csranging_unnamed)
    val rssi = csSignedDbm(row.rssiDbm)
    SignalRow(
        level = signalFraction(row.rssiDbm),
        title = name,
        caption = stringResource(if (row.marked) R.string.csranging_address_tail_marked else R.string.csranging_address_tail, row.tail),
        value = rssi,
        description = stringResource(
            if (row.marked) R.string.csranging_row_description_marked else R.string.csranging_row_description,
            name,
            rssi,
        ),
        onClickLabel = stringResource(R.string.csranging_row_action),
        onClick = onClick,
    )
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

@Preview(name = "未开始 · 等读数", widthDp = 390, heightDp = 844)
@Composable
private fun CsIdlePreview() = CsPreview(CsUiState(support = CsSupport.READY))

@Preview(name = "测距中 · 发起方", widthDp = 390, heightDp = 1000)
@Composable
private fun CsRangingPreview() = CsPreview(
    CsUiState(
        support = CsSupport.READY,
        session = CsSession(phase = CsPhase.RANGING, peer = "00:11:22:33:3A:9F", reading = sampleReading),
        peerName = "Pixel 10",
        ageNanos = 200_000_000L,
        rateHz = 4.9,
    ),
)

@Preview(name = "找对端", widthDp = 390, heightDp = 1000)
@Composable
private fun CsScanningPreview() = CsPreview(
    CsUiState(
        support = CsSupport.READY,
        session = CsSession(phase = CsPhase.SCANNING),
        scan = BleScanState.SCANNING,
        candidates = sampleCandidates,
    ),
)

@Preview(name = "正在配对", widthDp = 390, heightDp = 1000)
@Composable
private fun CsBondingPreview() = CsPreview(
    CsUiState(support = CsSupport.READY, session = CsSession(phase = CsPhase.BONDING, peer = "00:11:22:33:3A:9F")),
)

@Preview(name = "失败 · 对端不支持", widthDp = 390, heightDp = 1000)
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
