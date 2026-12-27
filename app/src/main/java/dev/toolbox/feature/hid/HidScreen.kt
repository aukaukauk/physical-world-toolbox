package dev.toolbox.feature.hid

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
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
import dev.toolbox.feature.irlibrary.ContentImportDocument
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.RowChevron
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SignalList
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.flow.map
import java.io.File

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
    val library = appViewModel(key = "hid-scripts") {
        val app = context.applicationContext
        ScriptsViewModel(FileScriptStore(File(app.filesDir, "hidscripts")), app.getString(R.string.hid_script_untitled))
    }
    val scripts by library.state.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(AppPermission.BLUETOOTH_PERIPHERAL)
    val permissionReady = peripheralPermissionReady(gate.state)
    LaunchedEffect(permissionReady) { vm.setPermissionReady(permissionReady) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm, library) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    vm.stop()
                    library.saveDraft()
                }
                // 选文件时本应用退到了后台，连接断了：回来接着连刚才那台。要等到真正回到前台，系统才让注册
                Lifecycle.Event.ON_RESUME -> vm.resumeHost()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.stop()
            library.saveDraft()
        }
    }
    KeepScreenOn(state.link.registered)

    val discoverable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        vm.onDiscoverableResult(result.resultCode)
    }

    // 不按类型过滤：有的文件管理器把 .txt 报成别的类型，过滤了就选不了
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) library.import(ContentImportDocument(context.contentResolver, uri))
    }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) library.export { context.contentResolver.openOutputStream(uri, "wt") }
    }
    fun pickFile(launch: () -> Unit) {
        vm.rememberHost()
        try {
            launch()
        } catch (_: ActivityNotFoundException) {
            library.onPickerMissing()
        }
    }
    BackHandler(enabled = scripts.editing != null, onBack = library::finishEditing)

    HidScreen(
        state = state,
        scripts = scripts,
        permission = gate.state,
        permissionReady = permissionReady,
        actions = HidActions(
            onBack = { if (scripts.editing != null) library.finishEditing() else nav.back() },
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
        scriptActions = ScriptActions(
            onToggle = vm::toggleScript,
            onContinue = vm::continueScript,
            onSelect = library::select,
            onNew = library::startNew,
            onImport = { pickFile { importPicker.launch(arrayOf("*/*")) } },
            onEdit = library::editCurrent,
            onDraftName = library::setDraftName,
            onDraftText = library::setDraftText,
            onFinishEdit = library::finishEditing,
            onExport = { name -> pickFile { exportPicker.launch("$name.txt") } },
            onDelete = library::deleteDraft,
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
 * 蓝牙键鼠页面（无状态）：顶上的方形就是遥控器，翻页和媒体是圆盘，鼠标是触控板，键入是输入框，脚本是一页全文，下面用页签换。
 * 没连上时方形里写现在要做什么，下面列出配对过的设备，点一台就连。
 * 本机不支持、没权限、蓝牙关着时，读数区的位置换成说明；没能开始的原因在读数区下面展开。用法、注意、限制都在说明卡里。
 *
 * 编辑脚本时整页换成编辑页，不管这时连没连着。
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
    scripts: ScriptsUiState = ScriptsUiState(),
    scriptActions: ScriptActions = ScriptActions(),
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var sheet by rememberSaveable { mutableStateOf<ScriptSheet?>(null) }
    val editing = scripts.editing != null
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val panel = hidPanel(state, permissionReady)
    // 连上了、没能开始时的触感（规则见 HidSession.outcomeHaptic）
    TransitionHaptic(state.phase, origin = "hid") { from, to -> HidSession.outcomeHaptic(from, to) }
    ToolScaffold(
        title = stringResource(if (!editing) R.string.tool_bluetooth_hid else if (scripts.editing.original == null) R.string.hid_script_new else R.string.hid_script_edit),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.hid_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        depth = if (editing) 1 else 0,
        bottomBar = if (editing) {
            { EditorBar(scriptActions) { sheet = ScriptSheet.MORE } }
        } else if (panel == HidPanel.UNSUPPORTED) {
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
                                text = stringResource(
                                    when {
                                        state.link.connected -> R.string.hid_disconnect
                                        registered -> R.string.hid_stop
                                        else -> R.string.hid_start
                                    },
                                ),
                                onClick = actions.onToggle,
                                modifier = Modifier.fillMaxWidth(),
                                active = registered,
                                activeContainerColor = category.container,
                                activeContentColor = colors.ink,
                                enabled = hidToggleEnabled(state, permissionReady),
                            )
                        }
                    },
                    secondary = if (panel == HidPanel.MAIN && state.showHosts) {
                        {
                            SecondaryActionButton(
                                stringResource(if (state.discoverable == Discoverable.ON) R.string.hid_discoverable_on else R.string.hid_discoverable),
                                onClick = actions.onRequestDiscoverable,
                            )
                        }
                    } else if (panel == HidPanel.MAIN && state.link.connected && state.tab == HidTab.SCRIPT) {
                        {
                            SecondaryActionButton(
                                stringResource(R.string.hid_script_add),
                                onClick = { sheet = ScriptSheet.ADD },
                                enabled = state.scriptLine == null,
                            )
                        }
                    } else {
                        null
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
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.hid_info_usage)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.hid_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.hid_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.hid_info_failure)),
                    InfoSheetRow(stringResource(R.string.hid_tab_script), stringResource(R.string.hid_info_script)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.hid_limit)),
                ),
            )
            ScriptMenu(sheet, scripts.editing?.name.orEmpty(), scriptActions, onDismiss = { sheet = null })
        },
    ) {
        // 退出编辑的过渡里照旧画刚才那一份
        val draft = rememberLastNonNull(scripts.editing)
        AnimatedContent(targetState = editing, transitionSpec = { motion.pageSwap() }, label = "hid-page") { edit ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                if (edit && draft != null) {
                    FollowedBy(
                        value = scripts.notice,
                        gap = ToolboxDimens.SectionGapCompact,
                        above = { SwapPane(ToolboxDimens.SectionGapCompact) { ScriptEditor(draft, scriptActions) } },
                        below = { NoteBar(text = stringResource(noticeText(it)), tone = NoteTone.Caution) },
                    )
                } else {
                    HidBody(state, scripts, panel, permission, actions, scriptActions)
                }
            }
        }
    }
}

/** 键鼠页的正文：读数区、下面的列表或按键。 */
@Composable
private fun HidBody(
    state: HidUiState,
    scripts: ScriptsUiState,
    panel: HidPanel,
    permission: PermissionUiState,
    actions: HidActions,
    scriptActions: ScriptActions,
) {
    val motion = ToolboxTheme.motion
    FollowedBy(
        // 没能开始：读数区下面展开一条深色提示写明原因；平时读数区外不放说明文字
        value = (failureText(state) ?: scripts.notice?.let { stringResource(noticeText(it)) }).takeIf { panel == HidPanel.MAIN },
        gap = ToolboxDimens.SectionGapCompact,
        above = {
            // 只按种类换；带着当时的数据，退场的那一份照旧画退场前的样子
            PanelSwap(target = PanelTarget(panel, permission, state), key = { it.kind }) { shown ->
                when (shown.kind) {
                    HidPanel.UNSUPPORTED -> MessagePanel(R.string.hid_unsupported_text)
                    HidPanel.PROMPT -> PermissionPrompt(
                        state = shown.permission,
                        rationale = stringResource(R.string.hid_rationale),
                        onAction = actions.onPermissionAction,
                        containerColor = Category.WIRELESS.color.container,
                    )
                    // 蓝牙关着：底栏换成「打开蓝牙设置」
                    HidPanel.BLUETOOTH_OFF -> MessagePanel(R.string.hid_bluetooth_off_text)
                    HidPanel.MAIN -> MainStage(shown.state, actions, scripts, scriptActions)
                }
            }
        },
        below = { NoteBar(text = it, tone = NoteTone.Caution) },
    )
    if (panel == HidPanel.MAIN) {
        // 等设备时是列表，连上以后是页签和其余按键；切页签时页签自己不动，只换下面的
        AnimatedContent(
            targetState = belowKind(state),
            transitionSpec = { motion.contentSwap() },
            label = "hid-below",
        ) { below ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                when (below) {
                    BelowKind.NONE -> Unit
                    BelowKind.HOSTS -> HostList(state, actions.onConnect)
                    BelowKind.KEYS -> {
                        SegmentedToggle(
                            labels = stringArrayResource(R.array.hid_tabs).toList(),
                            selectedIndex = state.tab.ordinal,
                            onSelect = { actions.onSelectTab(HidTab.entries[it]) },
                        )
                        AnimatedContent(targetState = state.tab, transitionSpec = { motion.contentSwap() }, label = "hid-tab") { tab ->
                            SwapPane(ToolboxDimens.SectionGapCompact) {
                                if (tab == HidTab.SCRIPT) {
                                    ScriptList(scripts, enabled = state.scriptLine == null, onSelect = scriptActions.onSelect, onEdit = scriptActions.onEdit)
                                } else {
                                    TabExtras(tab, state, actions)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 方形下面放哪一种。 */
private enum class BelowKind { NONE, HOSTS, KEYS }

private fun belowKind(state: HidUiState): BelowKind = when {
    state.link.connected -> BelowKind.KEYS
    state.showHosts && state.shownHosts.isNotEmpty() -> BelowKind.HOSTS
    else -> BelowKind.NONE
}

/** 主读数区换内容时带上画这一份要用的数据。 */
private data class PanelTarget(val kind: HidPanel, val permission: PermissionUiState, val state: HidUiState)

/** 不能用时代替读数区的一句原因。 */
@Composable
private fun MessagePanel(@StringRes text: Int) {
    InstrumentPanel(containerColor = Category.WIRELESS.color.container) {
        Text(stringResource(text), style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
    }
}

/** 主读数区的方形：底不动，里面的内容按种类淡出淡入。连接状态变了读屏念出来。 */
@Composable
private fun MainStage(state: HidUiState, actions: HidActions, scripts: ScriptsUiState, scriptActions: ScriptActions) {
    val motion = ToolboxTheme.motion
    val spoken = stateText(state)
    InstrumentStage(
        containerColor = Category.WIRELESS.color.container,
        modifier = Modifier.semantics {
            contentDescription = spoken
            liveRegion = LiveRegionMode.Polite
        },
    ) {
        AnimatedContent(
            targetState = hidStage(state),
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { motion.contentSwap() },
            contentAlignment = Alignment.Center,
            label = "hid-stage",
        ) { stage ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when (stage) {
                    HidStage.IDLE -> StatusRing { PointerArrow() }
                    HidStage.FAILED -> StatusRing { StatusText(R.string.hid_state_failed) }
                    HidStage.PICK_HOST -> StatusRing { StatusText(R.string.hid_pick_host) }
                    HidStage.WAIT_NEW_HOST -> StatusRing {
                        StatusText(R.string.hid_wait_new_host)
                        state.bluetoothName?.let { LocalName(it) }
                    }
                    HidStage.CONNECTING -> StatusRing { StatusText(R.string.hid_state_connecting_short) }
                    HidStage.PRESENTER -> PresenterPad(actions)
                    HidStage.MEDIA -> MediaPad(actions)
                    HidStage.MOUSE -> TouchArea(state, actions)
                    HidStage.TYPING -> TypingArea(state, actions)
                    HidStage.SCRIPT -> ScriptArea(scripts, state.scriptLine, state.scriptWaiting, scriptActions)
                }
            }
        }
    }
}

/** 没连上时的圆环，中间一句话；读屏由外层念，这里不再念。 */
@Composable
private fun StatusRing(content: @Composable () -> Unit) {
    val card = ToolboxTheme.colors.card
    Box(Modifier.fillMaxSize().clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(card, size.minDimension * 0.44f, alpha = 0.34f)
            drawCircle(card, size.minDimension * 0.31f, style = Stroke(3.dp.toPx()))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) { content() }
    }
}

@Composable
private fun StatusText(@StringRes text: Int) =
    Text(stringResource(text), style = ToolboxTheme.typography.unitLarge, color = ToolboxTheme.colors.ink)

/** 本机的蓝牙名：在电脑上要选的就是它。 */
@Composable
private fun LocalName(name: String) = Text(
    name,
    style = ToolboxTheme.typography.bodyStrong,
    color = ToolboxTheme.colors.ink,
    textAlign = TextAlign.Center,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
    modifier = Modifier.widthIn(max = 180.dp),
)

@Composable
private fun stateText(state: HidUiState): String {
    val link = state.link
    val host = link.hostName ?: link.hostAddress?.let { stringResource(R.string.hid_address_tail, macTail(it)) }
    return when (hidHint(link)) {
        HidHint.IDLE -> stringResource(R.string.hid_state_idle)
        HidHint.REGISTERING -> stringResource(R.string.hid_state_registering)
        HidHint.WAITING -> state.bluetoothName?.let { stringResource(R.string.hid_state_waiting, it) }
            ?: stringResource(R.string.hid_state_waiting_unnamed)
        HidHint.CONNECTING -> host?.let { stringResource(R.string.hid_state_connecting, it) }
            ?: stringResource(R.string.hid_state_connecting_unnamed)
        HidHint.CONNECTED -> host?.let { stringResource(R.string.hid_state_connected, it) }
            ?: stringResource(R.string.hid_state_connected_unnamed)
        HidHint.FAILED_BUSY, HidHint.FAILED_TIMEOUT -> stringResource(R.string.hid_state_failed)
    }
}

/** 读数区下面那条提示的文字：没能开始的原因。其余时候没有。 */
@Composable
private fun failureText(state: HidUiState): String? = when (hidHint(state.link)) {
    HidHint.FAILED_BUSY -> stringResource(R.string.hid_failed_busy)
    HidHint.FAILED_TIMEOUT -> stringResource(R.string.hid_failed_timeout)
    else -> null
}

// ── 连到哪台设备 ──

/** 配对过的设备，点一台就连；正在连时别的行没有作用，不给点。 */
@Composable
private fun HostList(state: HidUiState, onConnect: (HidHost) -> Unit) {
    val connecting = state.link.hostAddress.takeIf { state.phase == HidPhase.CONNECTING }
    SignalList {
        state.shownHosts.forEach { host ->
            key(host.address) {
                HostRow(host, connecting = host.address == connecting, enabled = state.phase == HidPhase.WAITING_HOST) { onConnect(host) }
            }
        }
    }
}

/** 一台配对过的设备：名称、地址末两段。 */
@Composable
private fun HostRow(host: HidHost, connecting: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val name = host.name ?: stringResource(R.string.hid_host_unnamed)
    val tail = stringResource(R.string.hid_address_tail, macTail(host.address))
    val caption = if (connecting) stringResource(R.string.hid_host_connecting) else tail
    val description = stringResource(R.string.hid_host_description, name, caption)
    Row(
        modifier = Modifier
            .pressable(
                enabled = enabled,
                onClickLabel = stringResource(R.string.hid_host_action).takeIf { enabled },
                onClick = onClick,
            )
            .semantics { contentDescription = description }
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(name, style = typography.cardTitle, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(caption, style = typography.label, color = colors.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        RowChevron(Modifier.graphicsLayer { rotationZ = -90f })
    }
}

// ── 圆盘：翻页、媒体 ──

@Composable
private fun PresenterPad(actions: HidActions) {
    val ink = ToolboxTheme.colors.ink
    RoundPad(
        center = PadKey(R.string.hid_slideshow_start, { actions.onKey(HidKeys.F5, 0) }) { PadText(R.string.hid_pad_start, large = true) },
        top = PadKey(R.string.hid_blank_screen, { actions.onKey(HidKeys.PERIOD, 0) }) { PadText(R.string.hid_blank_screen) },
        bottom = PadKey(R.string.hid_slideshow_end, { actions.onKey(HidKeys.ESCAPE, 0) }) { PadText(R.string.hid_pad_end) },
        left = PadKey(R.string.hid_page_up, { actions.onKey(HidKeys.PAGE_UP, 0) }) { PadIcon { chevron(ink, center, -1f, 18.dp.toPx(), 8.dp.toPx()) } },
        right = PadKey(R.string.hid_page_down, { actions.onKey(HidKeys.PAGE_DOWN, 0) }) { PadIcon { chevron(ink, center, 1f, 18.dp.toPx(), 8.dp.toPx()) } },
    )
}

@Composable
private fun MediaPad(actions: HidActions) {
    val ink = ToolboxTheme.colors.ink
    val onInk = ToolboxTheme.colors.onInk
    RoundPad(
        center = PadKey(R.string.hid_play_pause, { actions.onMedia(ConsumerKeys.PLAY_PAUSE) }) { PadIcon { playPause(onInk) } },
        top = PadKey(R.string.hid_volume_up, { actions.onMedia(ConsumerKeys.VOLUME_UP) }) { PadIcon { bar(ink); bar(ink, upright = true) } },
        bottom = PadKey(R.string.hid_volume_down, { actions.onMedia(ConsumerKeys.VOLUME_DOWN) }) { PadIcon { bar(ink) } },
        left = PadKey(R.string.hid_previous_track, { actions.onMedia(ConsumerKeys.PREVIOUS_TRACK) }) { PadIcon { doubleChevron(ink, -1f) } },
        right = PadKey(R.string.hid_next_track, { actions.onMedia(ConsumerKeys.NEXT_TRACK) }) { PadIcon { doubleChevron(ink, 1f) } },
    )
}

/** 圆盘上的一个键：[label] 念给读屏，[face] 是画出来的样子。 */
private class PadKey(@StringRes val label: Int, val onClick: () -> Unit, val face: @Composable () -> Unit)

/** 圆盘：中间一个大圆键，四边各一个键。四边的可点区域比图案大得多，不看屏幕也按得到。 */
@Composable
private fun RoundPad(center: PadKey, top: PadKey, bottom: PadKey, left: PadKey, right: PadKey) {
    val colors = ToolboxTheme.colors
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val pad = maxWidth * 0.86f
        val core = pad * 0.4f
        val band = (pad - core) / 2
        val shift = (pad - band) / 2
        Box(Modifier.size(pad).clip(CircleShape).background(colors.card))
        PadButton(top, Modifier.offset(y = -shift).size(pad * 0.42f, band))
        PadButton(bottom, Modifier.offset(y = shift).size(pad * 0.42f, band))
        PadButton(left, Modifier.offset(x = -shift).size(band, pad * 0.42f))
        PadButton(right, Modifier.offset(x = shift).size(band, pad * 0.42f))
        PadButton(center, Modifier.size(core), Modifier.clip(CircleShape).background(colors.inkFill))
    }
}

@Composable
private fun PadButton(key: PadKey, modifier: Modifier, face: Modifier = Modifier) {
    val label = stringResource(key.label)
    Box(
        modifier
            .pressable(onClick = key.onClick)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                onClick { key.onClick(); true }
            }
            .then(face),
        contentAlignment = Alignment.Center,
    ) { key.face() }
}

@Composable
private fun PadText(@StringRes text: Int, large: Boolean = false) = Text(
    stringResource(text),
    style = if (large) ToolboxTheme.typography.unitLarge else ToolboxTheme.typography.unitMedium,
    color = if (large) ToolboxTheme.colors.onInk else ToolboxTheme.colors.ink,
    maxLines = 1,
)

@Composable
private fun PadIcon(draw: DrawScope.() -> Unit) = Canvas(Modifier.size(56.dp), draw)

/** 尖头：[side] 为 1 朝右、−1 朝左，[reach] 是上下各伸出多少。 */
private fun DrawScope.chevron(color: Color, at: Offset, side: Float, reach: Float, width: Float) = drawPath(
    Path().apply {
        moveTo(at.x - side * reach / 2, at.y - reach)
        lineTo(at.x + side * reach / 2, at.y)
        lineTo(at.x - side * reach / 2, at.y + reach)
    },
    color,
    style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round),
)

private fun DrawScope.doubleChevron(color: Color, side: Float) {
    val apart = 8.dp.toPx()
    for (x in listOf(-apart, apart)) chevron(color, center + Offset(x, 0f), side, 15.dp.toPx(), 7.dp.toPx())
}

/** 加减号的一笔。 */
private fun DrawScope.bar(color: Color, upright: Boolean = false) {
    val half = 15.dp.toPx()
    val reach = if (upright) Offset(0f, half) else Offset(half, 0f)
    drawLine(color, center - reach, center + reach, 7.dp.toPx(), StrokeCap.Round)
}

private fun DrawScope.playPause(color: Color) {
    val w = size.width
    drawPath(
        Path().apply {
            moveTo(w * 0.1f, w * 0.24f)
            lineTo(w * 0.5f, w * 0.5f)
            lineTo(w * 0.1f, w * 0.76f)
            close()
        },
        color,
    )
    for (x in listOf(0.62f, 0.82f)) {
        drawRoundRect(color, Offset(w * x, w * 0.24f), Size(w * 0.11f, w * 0.52f), CornerRadius(2.dp.toPx()))
    }
}

// ── 页签下面的 ──

/** 圆盘上放不下的按键和设置，最下面是连到了哪台设备。 */
@Composable
private fun TabExtras(tab: HidTab, state: HidUiState, actions: HidActions) {
    when (tab) {
        HidTab.PRESENTER, HidTab.TYPING, HidTab.SCRIPT -> Unit
        HidTab.MEDIA -> ReadingCardRow {
            WideKey(R.string.hid_mute, Modifier.whiteTile()) { actions.onMedia(ConsumerKeys.MUTE) }
            // 对方开着相机时，音量加就是快门
            WideKey(R.string.hid_shutter, Modifier.whiteTile()) { actions.onMedia(ConsumerKeys.VOLUME_UP) }
        }
        HidTab.MOUSE -> {
            SegmentedToggle(
                labels = stringArrayResource(R.array.hid_pointer_modes).toList(),
                selectedIndex = state.pointerMode.ordinal,
                onSelect = { actions.onPointerMode(PointerMode.entries[it]) },
                disabledIndices = if (state.hasGyroscope) emptySet() else setOf(PointerMode.AIR.ordinal),
            )
            SegmentedToggle(
                labels = stringArrayResource(R.array.hid_speeds).toList(),
                selectedIndex = state.speed.ordinal,
                onSelect = { actions.onSpeed(PointerSpeed.entries[it]) },
            )
        }
    }
    if (tab != HidTab.MOUSE) {
        val link = state.link
        // 断开后这一块淡出的时候名字已经没了，接着写原来那台
        val host = rememberLastNonNull(link.hostName ?: link.hostAddress?.let { stringResource(R.string.hid_address_tail, macTail(it)) })
        ReadingTile(stringResource(R.string.hid_connected_to), null, null, sentence = host ?: stringResource(R.string.hid_host_unnamed))
    }
}

/** 一个只写字的按键，占满给它的宽度。 */
@Composable
private fun WideKey(@StringRes label: Int, modifier: Modifier, onClick: () -> Unit) {
    Box(
        Modifier.pressable(onClick = onClick).then(modifier).height(WideKeyHeight),
        contentAlignment = Alignment.Center,
    ) { Text(stringResource(label), style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink) }
}

private val WideKeyHeight = 68.dp

// ── 鼠标 ──

/** 触控区占方形的大半，左右键在它下面。空中鼠标要按住再转手机，这一句写在箭头下面。 */
@Composable
private fun TouchArea(state: HidUiState, actions: HidActions) {
    val colors = ToolboxTheme.colors
    val shape = ToolboxTheme.shapes.tile
    val air = state.pointerMode == PointerMode.AIR
    val latest = rememberUpdatedState(actions)
    val hint = stringResource(if (air) R.string.hid_air_hint else R.string.hid_touchpad_hint)
    Column(Modifier.fillMaxSize().padding(StageInset), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(shape)
                .background(colors.card.copy(alpha = 0.34f))
                .pointerArea(air, latest)
                .clearAndSetSemantics { contentDescription = hint },
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PointerArrow()
                if (air) Text(stringResource(R.string.hid_air_short), style = ToolboxTheme.typography.bodyStrong, color = colors.ink)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val key = Modifier.fillMaxWidth().clip(shape).background(colors.card)
            Box(Modifier.weight(1f)) { WideKey(R.string.hid_left_button, key) { actions.onClick(MOUSE_LEFT) } }
            Box(Modifier.weight(1f)) { WideKey(R.string.hid_right_button, key) { actions.onClick(MOUSE_RIGHT) } }
        }
    }
}

internal val StageInset = 20.dp

/** 鼠标箭头，纯装饰。 */
@Composable
private fun PointerArrow() {
    val ink = ToolboxTheme.colors.ink
    Canvas(Modifier.size(56.dp, 80.dp)) {
        val k = 46.dp.toPx()
        val o = Offset((size.width - k) / 2, (size.height - 1.6f * k) / 2)
        val arrow = Path().apply {
            ARROW.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(o.x + x * k, o.y + y * k) else lineTo(o.x + x * k, o.y + y * k) }
            close()
        }
        drawPath(arrow, ink)
        drawPath(arrow, ink, style = Stroke(8.dp.toPx(), join = StrokeJoin.Round))
    }
}

private val ARROW = listOf(0f to 0f, 0f to 1.42f, 0.33f to 1.1f, 0.56f to 1.6f, 0.78f to 1.5f, 0.55f to 1.01f, 1f to 1f)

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

// ── 键入 ──

/** 输入框占满方形，下面是发送；发送期间按钮上写进度。能发哪些字符写在说明卡里。 */
@Composable
private fun TypingArea(state: HidUiState, actions: HidActions) {
    val total = state.typingTotal
    Column(Modifier.fillMaxSize().padding(StageInset), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TypingField(state.typingText, readOnly = state.typing, onText = actions.onTypingText, modifier = Modifier.weight(1f))
        PrimaryActionButton(
            text = if (state.typing) stringResource(R.string.hid_typing_stop, state.typingSent, total) else stringResource(R.string.hid_typing_send),
            onClick = actions.onToggleTyping,
            modifier = Modifier.fillMaxWidth(),
            enabled = state.typing || total > 0,
            textKey = state.typing,
        )
    }
}

/** 要发的文字：多行，占满给它的地方，再长就在框里滚。发送期间只读：发出去的是按下「发送」那一刻的文字。 */
@Composable
private fun TypingField(initial: String, readOnly: Boolean, onText: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = rememberTextFieldState(initial)
    val update by rememberUpdatedState(onText)
    val description = stringResource(R.string.hid_typing_field)
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { update(it) }
    }
    Box(
        modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(colors.card)
            .padding(horizontal = 20.dp, vertical = 18.dp),
    ) {
        if (field.text.isEmpty()) {
            Text(stringResource(R.string.hid_typing_hint), style = typography.unitMedium, color = colors.inkSecondary)
        }
        BasicTextField(
            state = field,
            readOnly = readOnly,
            textStyle = typography.unitMedium.copy(color = colors.ink),
            lineLimits = TextFieldLineLimits.MultiLine(),
            cursorBrush = SolidColor(colors.ink),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
            // 点框里哪儿都能开始写
            modifier = Modifier
                .fillMaxSize()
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

@Preview(name = "蓝牙键鼠 · 未开始", widthDp = 390, heightDp = 844)
@Composable
private fun HidIdlePreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 等待主机", widthDp = 390, heightDp = 1000)
@Composable
private fun HidWaitingPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.WAITING_HOST).copy(discoverable = Discoverable.ON), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 已连接 · 翻页", widthDp = 390, heightDp = 1000)
@Composable
private fun HidPresenterPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.PRESENTER), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 已连接 · 媒体", widthDp = 390, heightDp = 1100)
@Composable
private fun HidMediaPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.MEDIA), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 已连接 · 鼠标", widthDp = 390, heightDp = 1200)
@Composable
private fun HidMousePreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.MOUSE), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 选设备", widthDp = 390, heightDp = 1000)
@Composable
private fun HidPickPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.WAITING_HOST), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 空中鼠标", widthDp = 390, heightDp = 1200)
@Composable
private fun HidAirPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.MOUSE).copy(pointerMode = PointerMode.AIR), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 已连接 · 键入", widthDp = 390, heightDp = 1000)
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

@Preview(name = "蓝牙键鼠 · 没能开始", widthDp = 390, heightDp = 844)
@Composable
private fun HidFailedPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.FAILED, failure = HidFailure.REFUSED), granted, true, HidActions())
}

@Preview(name = "蓝牙键鼠 · 360 dp 大字", widthDp = 360, heightDp = 1900, fontScale = 1.3f)
@Composable
private fun HidLargeTextPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.MEDIA), granted, true, HidActions())
}

private fun previewScripts(selected: String = "打开记事本", extra: List<StoredScript> = emptyList(), editing: ScriptDraft? = null) = ScriptsUiState(
    loaded = true,
    scripts = (extra + STARTER_SCRIPTS).map { HidScript(it.name, it.text, parseDucky(it.text)) },
    selected = selected,
    editing = editing,
)

@Preview(name = "蓝牙键鼠 · 脚本", widthDp = 390, heightDp = 1200)
@Composable
private fun HidScriptPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.SCRIPT), granted, true, HidActions(), scripts = previewScripts())
}

@Preview(name = "蓝牙键鼠 · 脚本运行中", widthDp = 390, heightDp = 1200)
@Composable
private fun HidScriptRunningPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.SCRIPT).copy(scriptLine = 4), granted, true, HidActions(), scripts = previewScripts())
}

@Preview(name = "蓝牙键鼠 · 脚本等按键", widthDp = 390, heightDp = 1200)
@Composable
private fun HidScriptWaitingPreview() = ToolboxTheme(reducedMotion = true) {
    val script = StoredScript("登录后继续", "ID 1234:abcd\nGUI r\nSTRING 你好 hello\nWAIT_FOR_BUTTON_PRESS\nENTER")
    HidScreen(
        previewState(HidPhase.CONNECTED, HidTab.SCRIPT).copy(scriptLine = 3, scriptWaiting = true),
        granted,
        true,
        HidActions(),
        scripts = previewScripts(script.name, listOf(script)),
    )
}

@Preview(name = "蓝牙键鼠 · 脚本有不认识的行", widthDp = 390, heightDp = 1200)
@Composable
private fun HidScriptUnknownPreview() = ToolboxTheme(reducedMotion = true) {
    val script = StoredScript("payload", "DELAY 500\nVAR \$A = 1\nIF (\$A == 1) THEN\n  ENTER\nEND_IF")
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.SCRIPT), granted, true, HidActions(), scripts = previewScripts(script.name, listOf(script)))
}

@Preview(name = "蓝牙键鼠 · 编辑脚本", widthDp = 390, heightDp = 1000)
@Composable
private fun HidScriptEditPreview() = ToolboxTheme(reducedMotion = true) {
    val script = STARTER_SCRIPTS.first()
    HidScreen(
        previewState(HidPhase.CONNECTED, HidTab.SCRIPT),
        granted,
        true,
        HidActions(),
        scripts = previewScripts(editing = ScriptDraft(script.name, script.name, script.text)),
    )
}
