package dev.toolbox.feature.blescan.link

import android.annotation.SuppressLint
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.bleperipheral.bluetoothAdapter
import dev.toolbox.core.bleperipheral.openBluetoothSettings
import dev.toolbox.core.bleperipheral.peripheralPermissionReady
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.gatt.GattBond
import dev.toolbox.core.gatt.GattCharacteristicInfo
import dev.toolbox.core.gatt.GattClient
import dev.toolbox.core.gatt.GattPhy
import dev.toolbox.core.gatt.GattServiceInfo
import dev.toolbox.core.gatt.shortOrNull
import dev.toolbox.core.gatt.uuid16
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.feature.blescan.DetailLines
import dev.toolbox.feature.blescan.MessagePanel
import dev.toolbox.feature.blescan.ValueGraphic
import dev.toolbox.feature.blescan.ValueRow
import dev.toolbox.feature.blescan.shareTextFile
import dev.toolbox.ui.color
import dev.toolbox.ui.components.GraphicPanel
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SignalList
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.rememberPageSettled
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 连着一台蓝牙设备的页面，从蓝牙扫描的详情点「连接」进来。[address] 是完整的 MAC 地址，[name] 是广播里的名称。 */
@Composable
fun LinkRoute(nav: AppNavigator, address: String, name: String?) {
    val context = LocalContext.current
    val app = context.applicationContext
    val vm = appViewModel { c ->
        val present = c.hardware.has(Hardware.BLUETOOTH_LE) && bluetoothAdapter(app) != null
        LinkViewModel(
            name = name,
            open = if (present) ({ GattClient(app, address) }) else null,
            bluetoothOn = { bluetoothAdapter(app)?.isEnabled == true },
        )
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val log by vm.log.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(AppPermission.BLUETOOTH_CONNECT)
    val ready = peripheralPermissionReady(gate.state)
    val settled by rememberPageSettled()
    LaunchedEffect(ready) { vm.setPermission(ready) }
    LaunchedEffect(settled) { vm.setSettled(settled) }
    // 是用户点「连接」进来的：没有权限直接问，不用再点一次
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(settled) {
        if (settled && !asked && !ready && gate.state.status == PermissionStatus.NotRequested) {
            asked = true
            gate.performNextAction()
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.onForeground()
            try {
                while (true) {
                    vm.pollBluetooth()
                    delay(BLUETOOTH_POLL_MILLIS)
                }
            } finally {
                vm.onBackground()
            }
        }
    }
    KeepScreenOn(state.chars.values.any { it.sub == SubState.ON })
    TransitionHaptic(state.phase, origin = "blelink") { from, to -> linkHaptic(from, to, state.drop) }

    val scope = rememberCoroutineScope()
    val title = stringResource(R.string.blelink_export_title)
    val chooser = stringResource(R.string.blelink_export)
    var exportFailed by remember { mutableStateOf(false) }
    val text = rememberLogText()
    LinkScreen(
        state = state,
        log = log,
        permission = gate.state,
        permissionReady = ready,
        exportFailed = exportFailed,
        actions = LinkActions(
            onBack = nav::back,
            onPermissionAction = gate::performNextAction,
            onBluetoothSettings = { openBluetoothSettings(context) },
            onSelect = vm::select,
            onRead = vm::read,
            onWrite = vm::write,
            onSubscribe = vm::toggleSubscribe,
            onReconnect = vm::reconnect,
            onDisconnect = vm::disconnect,
            onPair = vm::pair,
            onPhy = vm::setPhy,
            onExportLog = {
                val body = logText(vm.log.value, text)
                scope.launch { exportFailed = !shareTextFile(context, listOfNotNull(title, name).joinToString(" "), "txt", "text/plain", chooser, body) }
            },
        ),
    )
}

private const val BLUETOOTH_POLL_MILLIS = 1_000L

class LinkActions(
    val onBack: () -> Unit = {},
    val onPermissionAction: () -> Unit = {},
    val onBluetoothSettings: () -> Unit = {},
    val onSelect: (CharKey) -> Unit = {},
    val onRead: (CharKey) -> Unit = {},
    val onWrite: (CharKey, BleBytes) -> Unit = { _, _ -> },
    val onSubscribe: (CharKey) -> Unit = {},
    val onReconnect: () -> Unit = {},
    val onDisconnect: () -> Unit = {},
    val onPair: () -> Unit = {},
    val onPhy: (GattPhy) -> Unit = {},
    val onExportLog: () -> Unit = {},
)

private enum class PanelKind { ABSENT, PERMISSION, BLUETOOTH_OFF, VALUE }

private fun panelKind(state: LinkUiState, permissionReady: Boolean): PanelKind = when {
    !state.present -> PanelKind.ABSENT
    !permissionReady -> PanelKind.PERMISSION
    !state.bluetoothOn -> PanelKind.BLUETOOTH_OFF
    else -> PanelKind.VALUE
}

/**
 * 连接页（无状态）。最上面是正在看的那个特征：数字画曲线，别的一位画一格；下面每个特征一行，点一行就换到上面。
 * 主按钮对正在看的特征做一件事（订阅、写入或读取），断开以后是「重新连接」；其余的在「更多」里。
 * 断开以后读到的值留着。
 */
@Composable
fun LinkScreen(
    state: LinkUiState,
    log: List<LogEntry>,
    permission: PermissionUiState,
    permissionReady: Boolean,
    actions: LinkActions,
    exportFailed: Boolean = false,
    initialSheet: LinkSheetPage? = null,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var sheet by remember { mutableStateOf(initialSheet) }
    val category = Category.WIRELESS.color
    val kind = panelKind(state, permissionReady)
    // 断开了就没有可设、可写的了；日志还能看
    LaunchedEffect(state.connected) { if (!state.connected && sheet == LinkSheetPage.WRITE) sheet = null }
    ToolScaffold(
        title = state.name ?: stringResource(R.string.blescan_unnamed),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.blelink_info_show),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (kind != PanelKind.VALUE) null else ({ LinkButtons(state, actions, hasLog = log.isNotEmpty()) { sheet = it } }),
        overlay = {
            LinkSheet(sheet, state, log, exportFailed, actions, onPage = { sheet = it })
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.blelink_info_title),
                closeContentDescription = stringResource(R.string.blelink_close),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.blelink_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.blelink_info_usage)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.blelink_info_pairing)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.blelink_info_failure)),
                ),
            )
        },
    ) {
        PanelSwap(target = kind, key = { it }, label = "blelink-panel") { shown ->
            when (shown) {
                PanelKind.ABSENT -> MessagePanel(stringResource(R.string.blelink_absent))
                PanelKind.PERMISSION -> PermissionPrompt(
                    state = permission,
                    rationale = stringResource(R.string.blelink_rationale),
                    onAction = actions.onPermissionAction,
                    containerColor = category.container,
                )
                PanelKind.BLUETOOTH_OFF -> MessagePanel(stringResource(R.string.blelink_off)) {
                    PrimaryActionButton(stringResource(R.string.blelink_open_settings), actions.onBluetoothSettings, Modifier.fillMaxWidth())
                }
                PanelKind.VALUE -> ValuePanel(state)
            }
        }
        if (kind == PanelKind.VALUE && state.order.isNotEmpty()) CharacteristicList(state, actions.onSelect)
    }
}

/** 主读数区：没连着时一句状态，连着时是选中的特征的值。 */
@Composable
private fun ValuePanel(state: LinkUiState) {
    val key = state.selected
    val char = key?.let(state::charState)
    val view = char?.view
    val sentence = when {
        state.phase == LinkPhase.IDLE || state.phase == LinkPhase.CONNECTING -> stringResource(R.string.blelink_connecting)
        !state.connected -> dropText(state.drop)
        state.order.isEmpty() -> stringResource(R.string.blelink_empty)
        view == null -> char?.error?.let { errorText(it) }
        view.kind != ValueKind.NUMBER -> headText(view)
        else -> null
    }
    val number = view?.main?.takeIf { sentence == null && view.kind == ValueKind.NUMBER }
    val unit = view?.unit.orEmpty()
    val said = sentence ?: number?.let { it + unit } ?: stringResource(R.string.blelink_no_value)
    GraphicPanel(
        containerColor = Category.WIRELESS.color.container,
        value = number,
        unit = unit,
        description = stringResource(R.string.blelink_panel_description, key?.takeIf { state.connected }?.let { rowTitle(state, it) } ?: state.name.orEmpty(), said),
        sentence = sentence,
    ) {
        ValueGraphic(
            value = char?.value.takeIf { state.connected },
            trace = if (state.connected && view?.kind == ValueKind.NUMBER) char.trace else emptyList(),
        )
    }
}

@Composable
private fun CharacteristicList(state: LinkUiState, onSelect: (CharKey) -> Unit) {
    SignalList {
        state.order.forEach { item ->
            key(item) {
                val info = state.info(item)
                if (info != null) CharacteristicRow(state, item, info) { onSelect(item) }
            }
        }
    }
}

@Composable
private fun CharacteristicRow(state: LinkUiState, item: CharKey, info: GattCharacteristicInfo, onClick: () -> Unit) {
    val char = state.charState(item)
    val view = char.view
    val service = state.services[item.service].uuid
    val title = rowTitle(state, item)
    val caption = (listOf(serviceName(service)) + propertyNames(info)).joinToString(" · ")
    val selected = item == state.selected
    val value = view?.let { it.main + it.unit.orEmpty() } ?: stringResource(R.string.blelink_no_value)
    ValueRow(
        title = title,
        caption = caption,
        view = view,
        selected = selected,
        description = listOf(title, value, caption).joinToString("，"),
        onClickLabel = stringResource(R.string.blelink_row_action),
        onClick = onClick,
    )
    if (selected) {
        val lines = buildList<Pair<String, String>> {
            char.error?.let { add(stringResource(R.string.blelink_log_failed) to errorText(it)) }
            view?.more?.forEach { add(it.label to it.value + (it.unit?.let { u -> "\u00A0" + u } ?: "")) }
            // 上面那一格和行里都写不下的，这里写全
            if (view != null && isShortened(view)) add(stringResource(R.string.blelink_value) to view.main)
            add(stringResource(R.string.blelink_uuid) to wrappedId(info.uuid))
        }
        DetailLines(lines)
    }
}

@Composable
private fun propertyNames(info: GattCharacteristicInfo): List<String> = listOfNotNull(
    if (info.canRead) stringResource(R.string.blelink_prop_read) else null,
    if (info.canAnyWrite) stringResource(R.string.blelink_prop_write) else null,
    if (info.canSubscribe) stringResource(R.string.blelink_prop_notify) else null,
)

/** 行里的名称：设备自己起的、标准的；都没有时写「特征 0xFFE1」或者「自定义 6E400002」。 */
@Composable
internal fun rowTitle(state: LinkUiState, key: CharKey): String {
    val info = state.info(key) ?: return ""
    return state.charState(key).label ?: characteristicTitle(info.uuid)
}

@Composable
internal fun characteristicTitle(uuid: UUID): String = characteristicName(uuid)
    ?: stringResource(if (uuid.shortOrNull() != null) R.string.blelink_unknown else R.string.blelink_custom, briefId(uuid))

@Composable
private fun LinkButtons(state: LinkUiState, actions: LinkActions, hasLog: Boolean, onSheet: (LinkSheetPage) -> Unit) {
    val key = state.selected
    val info = key?.let(state::info)
    val op = info?.let(::primaryOp)
    val char = key?.let(state::charState) ?: CharState()
    val subscribed = char.sub != SubState.OFF
    val connecting = state.phase == LinkPhase.IDLE || state.phase == LinkPhase.CONNECTING
    ToolActionRow(
        primary = {
            PrimaryActionButton(
                text = stringResource(
                    when {
                        connecting -> R.string.blelink_cancel
                        !state.connected -> R.string.blelink_reconnect
                        op == OpKind.SUBSCRIBE -> if (subscribed) R.string.blelink_unsubscribe else R.string.blelink_subscribe
                        op == OpKind.WRITE -> R.string.blelink_write
                        op == OpKind.READ -> R.string.blelink_read
                        else -> R.string.blelink_disconnect
                    },
                ),
                onClick = {
                    when {
                        connecting -> actions.onDisconnect()
                        !state.connected -> actions.onReconnect()
                        key == null || op == null -> actions.onDisconnect()
                        op == OpKind.SUBSCRIBE -> actions.onSubscribe(key)
                        op == OpKind.WRITE -> onSheet(LinkSheetPage.WRITE)
                        else -> actions.onRead(key)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                active = state.connected && op == OpKind.SUBSCRIBE && subscribed,
                activeContainerColor = Category.WIRELESS.color.container,
                activeContentColor = ToolboxTheme.colors.ink,
                enabled = state.phase != LinkPhase.IDLE,
            )
        },
        secondary = if (state.connected || (hasLog && !connecting)) {
            ({ SecondaryActionButton(stringResource(R.string.blelink_more), onClick = { onSheet(LinkSheetPage.MORE) }) })
        } else {
            null
        },
    )
}

@Composable
internal fun dropText(drop: LinkDrop?): String = when (drop?.kind) {
    null, DropKind.USER, DropKind.BACKGROUND -> stringResource(R.string.blelink_drop_user)
    DropKind.REMOTE -> stringResource(R.string.blelink_drop_remote)
    DropKind.OUT_OF_RANGE -> stringResource(R.string.blelink_drop_range)
    DropKind.TIMEOUT -> stringResource(R.string.blelink_drop_timeout)
    DropKind.NOT_ESTABLISHED -> stringResource(R.string.blelink_drop_refused)
    DropKind.BLUETOOTH_OFF -> stringResource(R.string.blelink_drop_bluetooth)
    DropKind.NO_PERMISSION -> stringResource(R.string.blelink_drop_permission)
    DropKind.OTHER -> drop.code?.let { stringResource(R.string.blelink_drop_code, it) } ?: stringResource(R.string.blelink_drop_refused)
}

@Composable
internal fun errorText(error: OpError): String = when (error.kind) {
    OpFailure.NO_PERMISSION -> stringResource(R.string.blelink_error_permission)
    OpFailure.NEEDS_PAIRING -> stringResource(R.string.blelink_error_pairing)
    OpFailure.DENIED -> stringResource(R.string.blelink_error_denied)
    OpFailure.INVALID_LENGTH -> stringResource(R.string.blelink_error_length)
    OpFailure.TIMEOUT -> stringResource(R.string.blelink_error_timeout)
    OpFailure.DISCONNECTED -> stringResource(R.string.blelink_error_dropped)
    OpFailure.OTHER -> error.code?.let { stringResource(R.string.blelink_error_code, it) } ?: stringResource(R.string.blelink_error_other)
}

// ── 预览 ──

private const val READ = 0x02
private const val WRITE = 0x08
private const val NOTIFY = 0x10

private fun ch(uuid: UUID, properties: Int) = GattCharacteristicInfo(uuid, properties, emptyList())

private val NUS_RX: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")

private val previewServices = listOf(
    GattServiceInfo(uuid16(0x1800), true, listOf(ch(uuid16(0x2A00), READ))),
    GattServiceInfo(uuid16(0x180D), true, listOf(ch(uuid16(0x2A37), NOTIFY), ch(uuid16(0x2A38), READ))),
    GattServiceInfo(uuid16(0x180F), true, listOf(ch(uuid16(0x2A19), READ or NOTIFY))),
    GattServiceInfo(uuid16(0x180A), true, listOf(ch(uuid16(0x2A29), READ), ch(uuid16(0x2A26), READ))),
    GattServiceInfo(UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E"), true, listOf(ch(NUS_RX, READ or WRITE))),
)

private fun got(uuid: UUID, vararg bytes: Int, trace: List<Float> = emptyList(), sub: SubState = SubState.OFF): CharState {
    val value = BleBytes(ByteArray(bytes.size) { bytes[it].toByte() })
    return CharState(value = value, view = valueView(uuid, value), trace = trace, sub = sub)
}

private fun ascii(text: String) = text.map { it.code }.toIntArray()

private val beats = listOf(68, 69, 71, 70, 72, 75, 79, 82, 80, 77, 76, 78, 81, 84, 83, 79, 75, 73, 72, 72).map { it.toFloat() }

private val previewState = LinkUiState(
    name = "心率带",
    phase = LinkPhase.CONNECTED,
    attempted = true,
    rssiDbm = -58,
    mtu = 247,
    phy = GattPhy.LE_2M,
    phyOptions = GattPhy.entries,
    bond = GattBond.NONE,
    services = previewServices,
    order = displayOrder(previewServices),
    selected = CharKey(1, 0),
    chars = mapOf(
        CharKey(0, 0) to got(uuid16(0x2A00), *ascii("Heart Strap")),
        CharKey(1, 0) to got(uuid16(0x2A37), 0x10, 72, 0x2C, 0x03, trace = beats, sub = SubState.ON),
        CharKey(1, 1) to got(uuid16(0x2A38), 1),
        CharKey(2, 0) to got(uuid16(0x2A19), 86),
        CharKey(3, 0) to got(uuid16(0x2A29), *ascii("Example")),
        CharKey(3, 1) to got(uuid16(0x2A26), *ascii("2.1.4")),
        CharKey(4, 0) to got(NUS_RX, 0x01, 0x3F, 0xA2),
    ),
)

@SuppressLint("ComposableNaming")
@Composable
private fun show(state: LinkUiState, ready: Boolean = true, sheet: LinkSheetPage? = null, log: List<LogEntry> = previewLog) {
    val status = if (ready) PermissionStatus.Granted else PermissionStatus.NotRequested
    ToolboxTheme(reducedMotion = true) {
        LinkScreen(state, log, PermissionUiState(AppPermission.BLUETOOTH_CONNECT, status), ready, LinkActions(), initialSheet = sheet)
    }
}

private val previewLog = listOf(
    LogEntry(1, 1_000, LogKind.CONNECTING),
    LogEntry(2, 2_140, LogKind.CONNECTED, detail = "7"),
    LogEntry(3, 2_310, LogKind.MTU, detail = "247"),
    LogEntry(4, 2_420, LogKind.READ, "佩戴部位", "01"),
    LogEntry(5, 3_020, LogKind.SUBSCRIBED, "心率"),
    LogEntry(6, 4_020, LogKind.NOTIFIED, "心率", "10 48 2C 03"),
)

@Preview(name = "连接 · 订阅中", widthDp = 390, heightDp = 844)
@Composable
private fun LinkLivePreview() = show(previewState)

@Preview(name = "连接 · 自定义特征", widthDp = 390, heightDp = 844)
@Composable
private fun LinkCustomPreview() = show(previewState.copy(selected = CharKey(4, 0)))

@Preview(name = "连接 · 写入", widthDp = 390, heightDp = 844)
@Composable
private fun LinkWritePreview() = show(previewState.copy(selected = CharKey(4, 0)), sheet = LinkSheetPage.WRITE)

@Preview(name = "连接 · 更多", widthDp = 390, heightDp = 844)
@Composable
private fun LinkMorePreview() = show(previewState, sheet = LinkSheetPage.MORE)

@Preview(name = "连接 · 日志", widthDp = 390, heightDp = 844)
@Composable
private fun LinkLogPreview() = show(previewState, sheet = LinkSheetPage.LOG)

@Preview(name = "连接 · 正在连接", widthDp = 390, heightDp = 844)
@Composable
private fun LinkConnectingPreview() = show(LinkUiState(name = "心率带", phase = LinkPhase.CONNECTING), log = emptyList())

@Preview(name = "连接 · 断开了", widthDp = 390, heightDp = 844)
@Composable
private fun LinkDroppedPreview() = show(previewState.copy(phase = LinkPhase.DISCONNECTED, drop = LinkDrop(DropKind.OUT_OF_RANGE, 8)))

@Preview(name = "连接 · 没有权限", widthDp = 390, heightDp = 844)
@Composable
private fun LinkPermissionPreview() = show(LinkUiState(name = "心率带"), ready = false)

@Preview(name = "连接 · 窄屏大字", widthDp = 360, heightDp = 900, fontScale = 1.3f)
@Composable
private fun LinkLargeFontPreview() = show(previewState)
