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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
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
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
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
 * 蓝牙遥控入口。签名固定，导航图直接调用。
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
    fun goUp() {
        when {
            scripts.editing != null -> library.finishEditing()
            state.page != null -> vm.openPage(null)
            else -> nav.back()
        }
    }
    BackHandler(enabled = scripts.editing != null || state.page != null, onBack = ::goUp)

    HidScreen(
        state = state,
        scripts = scripts,
        permission = gate.state,
        permissionReady = permissionReady,
        actions = HidActions(
            onBack = ::goUp,
            onPermissionAction = gate::performNextAction,
            onBluetoothSettings = { openBluetoothSettings(context) },
            onToggle = vm::toggle,
            onRequestDiscoverable = { if (!requestDiscoverable(discoverable)) vm.onDiscoverableResult(0) },
            onConnect = vm::connect,
            onStop = vm::stop,
            onOpen = vm::openPage,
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
    val onStop: () -> Unit = {},
    val onOpen: (HidTab) -> Unit = {},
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
 * 蓝牙遥控页面（无状态）。三层：首页（连着谁、五种用法的入口）、一种用法的页、编辑脚本的页。
 * 选设备是一张从底下升起的单子，在哪一层都一样；没连上时各种用法的页也能进，按键是淡的。
 * 本机不支持、没权限、蓝牙关着时，读数区的位置换成说明；没能开始的原因在读数区下面展开。用法、注意、限制都在说明卡里。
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
    val place = if (scripts.editing != null) HidPlace.EDITOR else if (state.page != null) HidPlace.PAGE else HidPlace.HOME
    val category = Category.WIRELESS.color
    val motion = ToolboxTheme.motion
    val panel = hidPanel(state, permissionReady)
    // 连上了、没能开始时的触感（规则见 HidSession.outcomeHaptic）
    TransitionHaptic(state.phase, origin = "hid") { from, to -> HidSession.outcomeHaptic(from, to) }
    ToolScaffold(
        title = when {
            scripts.editing != null -> stringResource(if (scripts.editing.original == null) R.string.hid_script_new else R.string.hid_script_edit)
            state.page != null -> stringArrayResource(R.array.hid_tabs)[state.page.ordinal]
            else -> stringResource(R.string.tool_bluetooth_hid)
        },
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.hid_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        depth = place.ordinal,
        bottomBar = when {
            place == HidPlace.EDITOR -> ({ EditorBar(scriptActions) { sheet = ScriptSheet.MORE } })
            panel == HidPanel.UNSUPPORTED -> null
            // 连上以后，除了首页的「断开」和脚本的「运行」，底下不留按钮，地方都给遥控器
            state.link.connected && state.page != null && state.page != HidTab.SCRIPT -> null
            else -> ({ LinkBar(state, scripts, panel, permissionReady, actions, scriptActions) { sheet = ScriptSheet.ADD } })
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
            HostSheet(
                // 正写着脚本、开着别的卡片时先不打扰
                visible = state.picking && panel == HidPanel.MAIN && place != HidPlace.EDITOR && sheet == null && !showInfo,
                state = state,
                onConnect = actions.onConnect,
                onDiscoverable = actions.onRequestDiscoverable,
                onDismiss = actions.onStop,
            )
            ScriptMenu(sheet, scripts.editing?.name.orEmpty(), scriptActions, onDismiss = { sheet = null })
        },
    ) {
        // 退回上一层的过渡里照旧画刚才那一份
        val draft = rememberLastNonNull(scripts.editing)
        val page = rememberLastNonNull(state.page)
        AnimatedContent(targetState = place, transitionSpec = { motion.pageSwap() }, label = "hid-page") { shown ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                when (shown) {
                    HidPlace.EDITOR -> if (draft != null) {
                        FollowedBy(
                            value = scripts.notice,
                            gap = ToolboxDimens.SectionGapCompact,
                            above = { SwapPane(ToolboxDimens.SectionGapCompact) { ScriptEditor(draft, scriptActions) } },
                            below = { NoteBar(text = stringResource(noticeText(it)), tone = NoteTone.Caution) },
                        )
                    }
                    HidPlace.PAGE -> if (page != null) {
                        TopPanel(state, scripts, panel, permission, actions) { PageStage(page, it, actions, scripts, scriptActions) }
                        if (panel == HidPanel.MAIN) PageExtras(page, state, scripts, actions, scriptActions)
                    }
                    HidPlace.HOME -> {
                        TopPanel(state, scripts, panel, permission, actions) { HomeStage(it) }
                        if (panel == HidPanel.MAIN) ModeTiles(actions.onOpen)
                    }
                }
            }
        }
    }
}

/** 现在在第几层，顺序就是 `ToolScaffold` 的 depth。 */
private enum class HidPlace { HOME, PAGE, EDITOR }

/** 底部的操作行：连接 ↔ 断开；脚本页连上以后是运行 ↔ 停止，旁边总有「添加」。 */
@Composable
private fun LinkBar(
    state: HidUiState,
    scripts: ScriptsUiState,
    panel: HidPanel,
    permissionReady: Boolean,
    actions: HidActions,
    scriptActions: ScriptActions,
    onAdd: () -> Unit,
) {
    val script = state.page == HidTab.SCRIPT && panel == HidPanel.MAIN
    val lines = scripts.current?.lines.orEmpty()
    ToolActionRow(
        primary = {
            if (panel == HidPanel.BLUETOOTH_OFF) {
                PrimaryActionButton(stringResource(R.string.hid_open_settings), actions.onBluetoothSettings, Modifier.fillMaxWidth())
            } else if (script && state.link.connected) {
                RunButton(lines, state.scriptLine, state.scriptWaiting, scriptActions)
            } else {
                // 选设备时单子盖在上面，按钮先不变
                val stage = hidStage(state)
                val active = stage == HidStage.CONNECTED || stage == HidStage.CONNECTING || stage == HidStage.WAIT_NEW_HOST
                PrimaryActionButton(
                    text = stringResource(
                        when (stage) {
                            HidStage.CONNECTED -> R.string.hid_disconnect
                            HidStage.CONNECTING -> R.string.hid_cancel_link
                            HidStage.WAIT_NEW_HOST -> R.string.hid_stop
                            HidStage.IDLE, HidStage.FAILED -> R.string.hid_start
                        },
                    ),
                    onClick = actions.onToggle,
                    modifier = Modifier.fillMaxWidth(),
                    active = active,
                    activeContainerColor = Category.WIRELESS.color.container,
                    activeContentColor = ToolboxTheme.colors.ink,
                    enabled = hidToggleEnabled(state, permissionReady),
                    textKey = stage.takeIf { active },
                )
            }
        },
        secondary = when {
            !script -> null
            state.scriptWaiting -> ({ SecondaryActionButton(stringResource(R.string.hid_stop), { scriptActions.onToggle(lines) }) })
            else -> ({ SecondaryActionButton(stringResource(R.string.hid_script_add), onAdd, enabled = state.scriptLine == null) })
        },
    )
}

/** 最上面的位置：不能用的原因，或者 [stage]；没能开始、脚本没存下这些原因在它下面展开。 */
@Composable
private fun TopPanel(
    state: HidUiState,
    scripts: ScriptsUiState,
    panel: HidPanel,
    permission: PermissionUiState,
    actions: HidActions,
    stage: @Composable (HidUiState) -> Unit,
) = FollowedBy(
    // 平时读数区外不放说明文字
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
                HidPanel.MAIN -> stage(shown.state)
            }
        }
    },
    below = { NoteBar(text = it, tone = NoteTone.Caution) },
)

/** 主读数区换内容时带上画这一份要用的数据。 */
private data class PanelTarget(val kind: HidPanel, val permission: PermissionUiState, val state: HidUiState)

/** 不能用时代替读数区的一句原因。 */
@Composable
private fun MessagePanel(@StringRes text: Int) {
    InstrumentPanel(containerColor = Category.WIRELESS.color.container) {
        Text(stringResource(text), style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
    }
}

/** 首页最上面那块：一台电脑，写着连没连、连着谁。连接状态变了读屏念出来。 */
@Composable
private fun HomeStage(state: HidUiState) {
    val spoken = stateText(state)
    InstrumentPanel(
        containerColor = Category.WIRELESS.color.container,
        modifier = Modifier.semantics {
            contentDescription = spoken
            liveRegion = LiveRegionMode.Polite
        },
        contentPadding = PaddingValues(vertical = 38.dp),
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { LinkedComputer(state) }
    }
}

/** 一种用法的遥控器占的那块：没连上时是淡的、按不动；正在连、等新设备时换成那台电脑。鼠标页的高一些。 */
@Composable
private fun PageStage(page: HidTab, state: HidUiState, actions: HidActions, scripts: ScriptsUiState, scriptActions: ScriptActions) {
    val motion = ToolboxTheme.motion
    val spoken = stateText(state)
    val content: @Composable () -> Unit = {
        AnimatedContent(
            targetState = padFace(state),
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { motion.contentSwap() },
            contentAlignment = Alignment.Center,
            label = "hid-stage",
        ) { face ->
            // 脚本没连上也要能看清、能改，不变淡
            val dim = face == PadFace.DIM && page != HidTab.SCRIPT
            Box(Modifier.fillMaxSize().then(if (dim) Modifier.alpha(DIM_ALPHA) else Modifier), contentAlignment = Alignment.Center) {
                val lit = face == PadFace.LIT
                if (face == PadFace.LINK) {
                    LinkedComputer(state)
                } else {
                    when (page) {
                        HidTab.PRESENTER -> PresenterPad(actions, lit)
                        HidTab.MEDIA -> MediaPad(actions, lit)
                        HidTab.MOUSE -> TouchArea(state, actions, lit)
                        HidTab.TYPING -> TypingArea(state, actions, lit)
                        HidTab.SCRIPT -> ScriptArea(scripts, state.scriptLine, scriptActions)
                    }
                }
            }
        }
    }
    val speaking = Modifier.semantics {
        contentDescription = spoken
        liveRegion = LiveRegionMode.Polite
    }
    if (page == HidTab.MOUSE) {
        InstrumentPanel(Category.WIRELESS.color.container, speaking, contentPadding = PaddingValues()) {
            Box(Modifier.fillMaxWidth().height(MouseStageHeight)) { content() }
        }
    } else {
        InstrumentStage(containerColor = Category.WIRELESS.color.container, modifier = speaking) { content() }
    }
}

private val MouseStageHeight = 510.dp

/** 没连上时遥控器的不透明度。 */
private const val DIM_ALPHA = 0.45f

private enum class PadFace { DIM, LINK, LIT }

private fun padFace(state: HidUiState): PadFace = when (hidStage(state)) {
    HidStage.CONNECTED -> PadFace.LIT
    HidStage.CONNECTING, HidStage.WAIT_NEW_HOST -> PadFace.LINK
    HidStage.IDLE, HidStage.FAILED -> PadFace.DIM
}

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

// ── 圆盘：翻页、媒体 ──

@Composable
private fun PresenterPad(actions: HidActions, enabled: Boolean) {
    val ink = ToolboxTheme.colors.ink
    RoundPad(
        enabled = enabled,
        center = PadKey(R.string.hid_slideshow_start, { actions.onKey(HidKeys.F5, 0) }) { PadText(R.string.hid_pad_start, large = true) },
        top = PadKey(R.string.hid_blank_screen, { actions.onKey(HidKeys.PERIOD, 0) }) { PadText(R.string.hid_blank_screen) },
        bottom = PadKey(R.string.hid_slideshow_end, { actions.onKey(HidKeys.ESCAPE, 0) }) { PadText(R.string.hid_pad_end) },
        left = PadKey(R.string.hid_page_up, { actions.onKey(HidKeys.PAGE_UP, 0) }) { PadIcon { chevron(ink, center, -1f, 18.dp.toPx(), 8.dp.toPx()) } },
        right = PadKey(R.string.hid_page_down, { actions.onKey(HidKeys.PAGE_DOWN, 0) }) { PadIcon { chevron(ink, center, 1f, 18.dp.toPx(), 8.dp.toPx()) } },
    )
}

@Composable
private fun MediaPad(actions: HidActions, enabled: Boolean) {
    val ink = ToolboxTheme.colors.ink
    val onInk = ToolboxTheme.colors.onInk
    RoundPad(
        enabled = enabled,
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
private fun RoundPad(enabled: Boolean, center: PadKey, top: PadKey, bottom: PadKey, left: PadKey, right: PadKey) {
    val colors = ToolboxTheme.colors
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val pad = maxWidth * 0.86f
        val core = pad * 0.4f
        val band = (pad - core) / 2
        val shift = (pad - band) / 2
        Box(Modifier.size(pad).clip(CircleShape).background(colors.card))
        PadButton(top, enabled, Modifier.offset(y = -shift).size(pad * 0.42f, band))
        PadButton(bottom, enabled, Modifier.offset(y = shift).size(pad * 0.42f, band))
        PadButton(left, enabled, Modifier.offset(x = -shift).size(band, pad * 0.42f))
        PadButton(right, enabled, Modifier.offset(x = shift).size(band, pad * 0.42f))
        PadButton(center, enabled, Modifier.size(core), Modifier.clip(CircleShape).background(colors.inkFill))
    }
}

@Composable
private fun PadButton(key: PadKey, enabled: Boolean, modifier: Modifier, face: Modifier = Modifier) {
    val label = stringResource(key.label)
    Box(
        modifier
            .pressable(enabled = enabled, onClick = key.onClick)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                if (enabled) onClick { key.onClick(); true } else disabled()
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

// ── 遥控器下面的 ──

/** 遥控器上放不下的按键和设置；脚本页是全部脚本。 */
@Composable
private fun PageExtras(page: HidTab, state: HidUiState, scripts: ScriptsUiState, actions: HidActions, scriptActions: ScriptActions) {
    val connected = state.link.connected
    when (page) {
        HidTab.PRESENTER, HidTab.TYPING -> Unit
        HidTab.MEDIA -> ReadingCardRow {
            WideKey(R.string.hid_mute, Modifier.whiteTile(), connected) { actions.onMedia(ConsumerKeys.MUTE) }
            // 对方开着相机时，音量加就是快门
            WideKey(R.string.hid_shutter, Modifier.whiteTile(), connected) { actions.onMedia(ConsumerKeys.VOLUME_UP) }
        }
        // 没连上时底部有「连接」，两排放不下：快慢连上以后再展开
        HidTab.MOUSE -> FollowedBy(
            value = Unit.takeIf { connected },
            gap = ToolboxDimens.SectionGapCompact,
            above = {
                SegmentedToggle(
                    labels = stringArrayResource(R.array.hid_pointer_modes).toList(),
                    selectedIndex = state.pointerMode.ordinal,
                    onSelect = { actions.onPointerMode(PointerMode.entries[it]) },
                    disabledIndices = if (state.hasGyroscope) emptySet() else setOf(PointerMode.AIR.ordinal),
                )
            },
            below = {
                SegmentedToggle(
                    labels = stringArrayResource(R.array.hid_speeds).toList(),
                    selectedIndex = state.speed.ordinal,
                    onSelect = { actions.onSpeed(PointerSpeed.entries[it]) },
                )
            },
        )
        HidTab.SCRIPT -> ScriptList(scripts, enabled = state.scriptLine == null, onSelect = scriptActions.onSelect, onEdit = scriptActions.onEdit)
    }
}

/** 一个只写字的按键，占满给它的宽度。 */
@Composable
private fun WideKey(@StringRes label: Int, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.pressable(enabled = enabled, onClick = onClick).then(modifier).height(WideKeyHeight),
        contentAlignment = Alignment.Center,
    ) {
        val ink = ToolboxTheme.colors.ink
        Text(stringResource(label), style = ToolboxTheme.typography.cardTitle, color = if (enabled) ink else ink.copy(alpha = DIM_ALPHA))
    }
}

private val WideKeyHeight = 68.dp

// ── 鼠标 ──

/** 触控区占大半，左右键在它下面。空中鼠标要按住再转手机，这一句写在箭头下面。 */
@Composable
private fun TouchArea(state: HidUiState, actions: HidActions, enabled: Boolean) {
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
                .then(if (enabled) Modifier.pointerArea(air, latest) else Modifier)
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
            Box(Modifier.weight(1f)) { WideKey(R.string.hid_left_button, key, true) { actions.onClick(MOUSE_LEFT) } }
            Box(Modifier.weight(1f)) { WideKey(R.string.hid_right_button, key, true) { actions.onClick(MOUSE_RIGHT) } }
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
        pointerArrow(ink, Offset((size.width - k) / 2, (size.height - 1.6f * k) / 2), k, 8.dp.toPx())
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

// ── 键入 ──

/** 输入框占满方形，下面是发送；发送期间按钮上写进度。能发哪些字符写在说明卡里。 */
@Composable
private fun TypingArea(state: HidUiState, actions: HidActions, enabled: Boolean) {
    val total = state.typingTotal
    Column(Modifier.fillMaxSize().padding(StageInset), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TypingField(state.typingText, readOnly = state.typing || !enabled, onText = actions.onTypingText, modifier = Modifier.weight(1f))
        PrimaryActionButton(
            text = if (state.typing) stringResource(R.string.hid_typing_stop, state.typingSent, total) else stringResource(R.string.hid_typing_send),
            onClick = actions.onToggleTyping,
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled && (state.typing || total > 0),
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
    HidHost("工作笔记本", "4C:11:AE:02:3A:9F", HostKind.COMPUTER),
    HidHost("客厅电视盒子", "D8:3B:BF:6E:11:C0", HostKind.AUDIO),
    HidHost(null, "70:B3:D5:12:7E:04"),
)

private fun previewState(
    phase: HidPhase = HidPhase.IDLE,
    page: HidTab? = null,
    failure: HidFailure? = null,
): HidUiState {
    val named = phase == HidPhase.CONNECTED || phase == HidPhase.CONNECTING
    return HidUiState(
        link = HidLinkState(
            phase = phase,
            proxyReady = true,
            failure = failure,
            hostName = if (named) previewHosts[0].name else null,
            hostAddress = if (named) previewHosts[0].address else null,
        ),
        hasGyroscope = true,
        bluetoothName = "Pixel 8",
        hosts = previewHosts,
        page = page,
        typingText = if (page == HidTab.TYPING) "Hello, world!" else "",
        typingSent = if (page == HidTab.TYPING) 5 else 0,
        typing = page == HidTab.TYPING,
        typingSending = if (page == HidTab.TYPING) typeableCount("Hello, world!") else 0,
    )
}

@Preview(name = "蓝牙遥控 · 未连接", widthDp = 390, heightDp = 844)
@Composable
private fun HidIdlePreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(), granted, true, HidActions())
}

@Preview(name = "蓝牙遥控 · 等新设备", widthDp = 390, heightDp = 1000)
@Composable
private fun HidWaitingPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.WAITING_HOST).copy(discoverable = Discoverable.ON), granted, true, HidActions())
}

@Preview(name = "蓝牙遥控 · 正在连接", widthDp = 390, heightDp = 844)
@Composable
private fun HidConnectingPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTING), granted, true, HidActions())
}

@Preview(name = "蓝牙遥控 · 已连接", widthDp = 390, heightDp = 844)
@Composable
private fun HidConnectedPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED), granted, true, HidActions())
}

@Preview(name = "蓝牙遥控 · 没连上的翻页", widthDp = 390, heightDp = 844)
@Composable
private fun HidPresenterDimPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(page = HidTab.PRESENTER), granted, true, HidActions())
}

@Preview(name = "蓝牙遥控 · 没连上的鼠标", widthDp = 390, heightDp = 844)
@Composable
private fun HidMouseDimPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(page = HidTab.MOUSE), granted, true, HidActions())
}

@Preview(name = "蓝牙遥控 · 没连上的脚本", widthDp = 390, heightDp = 1200)
@Composable
private fun HidScriptDimPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(page = HidTab.SCRIPT), granted, true, HidActions(), scripts = previewScripts())
}

@Preview(name = "蓝牙遥控 · 已连接 · 翻页", widthDp = 390, heightDp = 1000)
@Composable
private fun HidPresenterPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.PRESENTER), granted, true, HidActions())
}

@Preview(name = "蓝牙遥控 · 已连接 · 媒体", widthDp = 390, heightDp = 1100)
@Composable
private fun HidMediaPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.MEDIA), granted, true, HidActions())
}

@Preview(name = "蓝牙遥控 · 已连接 · 鼠标", widthDp = 390, heightDp = 1200)
@Composable
private fun HidMousePreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.MOUSE), granted, true, HidActions())
}

@Preview(name = "蓝牙遥控 · 选设备", widthDp = 390, heightDp = 1000)
@Composable
private fun HidPickPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.WAITING_HOST), granted, true, HidActions())
}

@Preview(name = "蓝牙遥控 · 空中鼠标", widthDp = 390, heightDp = 1200)
@Composable
private fun HidAirPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.MOUSE).copy(pointerMode = PointerMode.AIR), granted, true, HidActions())
}

@Preview(name = "蓝牙遥控 · 已连接 · 键入", widthDp = 390, heightDp = 1000)
@Composable
private fun HidTypingPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.TYPING), granted, true, HidActions())
}

@Preview(name = "蓝牙遥控 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun HidUnsupportedPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(HidUiState(link = HidLinkState(phase = HidPhase.UNSUPPORTED)), granted, true, HidActions())
}

@Preview(name = "蓝牙遥控 · 没权限", widthDp = 390, heightDp = 1000)
@Composable
private fun HidPromptPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(
        previewState(),
        PermissionUiState(AppPermission.BLUETOOTH_PERIPHERAL, PermissionStatus.NotRequested),
        false,
        HidActions(),
    )
}

@Preview(name = "蓝牙遥控 · 蓝牙关闭", widthDp = 390, heightDp = 1000)
@Composable
private fun HidBluetoothOffPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.BLUETOOTH_OFF), granted, true, HidActions())
}

@Preview(name = "蓝牙遥控 · 没能开始", widthDp = 390, heightDp = 844)
@Composable
private fun HidFailedPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.FAILED, failure = HidFailure.REFUSED), granted, true, HidActions())
}

@Preview(name = "蓝牙遥控 · 360 dp 大字", widthDp = 360, heightDp = 1900, fontScale = 1.3f)
@Composable
private fun HidLargeTextPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.MEDIA), granted, true, HidActions())
}

private fun previewScripts(selected: String = "Win 打开记事本", extra: List<StoredScript> = emptyList(), editing: ScriptDraft? = null) = ScriptsUiState(
    loaded = true,
    scripts = (extra + STARTER_SCRIPTS).map { HidScript(it.name, it.text, parseDucky(it.text)) },
    selected = selected,
    editing = editing,
)

@Preview(name = "蓝牙遥控 · 脚本", widthDp = 390, heightDp = 1200)
@Composable
private fun HidScriptPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.SCRIPT), granted, true, HidActions(), scripts = previewScripts())
}

@Preview(name = "蓝牙遥控 · 脚本运行中", widthDp = 390, heightDp = 1200)
@Composable
private fun HidScriptRunningPreview() = ToolboxTheme(reducedMotion = true) {
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.SCRIPT).copy(scriptLine = 4), granted, true, HidActions(), scripts = previewScripts())
}

@Preview(name = "蓝牙遥控 · 脚本等按键", widthDp = 390, heightDp = 1200)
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

@Preview(name = "蓝牙遥控 · 脚本有不认识的行", widthDp = 390, heightDp = 1200)
@Composable
private fun HidScriptUnknownPreview() = ToolboxTheme(reducedMotion = true) {
    val script = StoredScript("payload", "DELAY 500\nVAR \$A = 1\nIF (\$A == 1) THEN\n  ENTER\nEND_IF")
    HidScreen(previewState(HidPhase.CONNECTED, HidTab.SCRIPT), granted, true, HidActions(), scripts = previewScripts(script.name, listOf(script)))
}

@Preview(name = "蓝牙遥控 · 编辑脚本", widthDp = 390, heightDp = 1000)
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
