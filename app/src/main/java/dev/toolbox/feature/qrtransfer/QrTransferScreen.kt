package dev.toolbox.feature.qrtransfer

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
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
import dev.toolbox.core.camera.AnalysisSize
import dev.toolbox.core.camera.CameraConfig
import dev.toolbox.core.camera.CameraLens
import dev.toolbox.core.camera.CameraPanelGate
import dev.toolbox.core.camera.CameraPreview
import dev.toolbox.core.camera.CameraSettings
import dev.toolbox.core.camera.CameraStatus
import dev.toolbox.core.camera.rememberCameraSession
import dev.toolbox.core.camera.viewfinderLabel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.export.Exports
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.feature.barcode.BarcodeLayout
import dev.toolbox.feature.barcode.ModuleGridCanvas
import dev.toolbox.ui.color
import dev.toolbox.ui.components.CameraViewfinder
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.ImmersiveMode
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.WindowBrightness
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import java.io.File

/**
 * 屏幕传文件入口。签名固定，导航图直接调用。
 *
 * 发送：全屏白底连续显示二维码，调亮屏幕、隐藏系统栏、保持亮屏；退后台、离开页面立即停。
 * 接收：后置相机逐帧读码，只在「接收」、有权限、有后置相机、还没收完时打开。
 */
@Composable
fun QrTransferRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val files = remember(context) { AndroidTransferFiles(context) }
    val vm = appViewModel { QrTransferViewModel(files, canReceive = it.hardware.has(Hardware.BACK_CAMERA)) }
    val state by vm.state.collectAsStateWithLifecycle()
    val sendFrame = vm.sendFrame.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(AppPermission.CAMERA)

    val receiving = state.mode == TransferMode.RECEIVE && state.canReceive && gate.state.isReady &&
        !state.receive.progress.phase.finished
    val session = rememberCameraSession(
        config = CameraConfig(lens = CameraLens.BACK, analysis = RECEIVE_ANALYSIS),
        enabled = receiving,
        analyzer = vm.analyzer,
        settings = CameraSettings(zoomRatio = RECEIVE_ZOOM),
    )
    val camera by session.status.collectAsStateWithLifecycle()

    // 退到后台、锁屏、离开页面：发送立即停
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) vm.onBackground() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.onBackground()
        }
    }
    val playing = state.send.playing
    WindowBrightness(1f.takeIf { playing })
    ImmersiveMode(playing)
    KeepScreenOn(playing || receiving)

    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.loadFile { files.read(uri) }
    }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(FILE_MIME)) { uri ->
        if (uri != null) vm.saveReceived { file -> files.copyTo(file, uri) }
    }
    val shareTitle = stringResource(R.string.qrtransfer_share_title)
    val clipLabel = stringResource(R.string.qrtransfer_clip_label)

    QrTransferScreen(
        state = state,
        permission = gate.state,
        camera = camera,
        sendFrame = sendFrame,
        actions = QrTransferActions(
            onBack = nav::back,
            onMode = vm::selectMode,
            onKind = vm::selectKind,
            onText = vm::setText,
            onPickFile = {
                try {
                    openLauncher.launch(arrayOf("*/*"))
                } catch (_: ActivityNotFoundException) {
                    vm.onPickFailed()
                }
            },
            onDensity = vm::selectDensity,
            onFps = vm::selectFps,
            onStart = vm::startSending,
            onStop = vm::stopSending,
            onPermissionAction = gate::performNextAction,
            onRetryCamera = session::retry,
            onRestart = vm::restartReceive,
            onSave = {
                val content = state.receive.progress.content as? TransferContent.File
                if (content != null && state.receive.savedFile != null) {
                    try {
                        saveLauncher.launch(content.name)
                    } catch (_: ActivityNotFoundException) {
                        vm.onSaveFailed()
                    }
                }
            },
            onShare = {
                state.receive.savedFile?.let { file ->
                    try {
                        context.startActivity(Intent.createChooser(Exports.shareIntent(context, file, FILE_MIME), shareTitle))
                    } catch (_: ActivityNotFoundException) {
                        vm.onShareFailed()
                    } catch (_: IllegalArgumentException) {
                        vm.onShareFailed()
                    }
                }
            },
            onCopy = {
                val content = state.receive.progress.content as? TransferContent.Text
                if (content != null) {
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(clipLabel, content.text))
                    vm.onCopied()
                }
            },
        ),
        preview = { CameraPreview(session, Modifier.fillMaxSize()) },
    )
}

/** 收到的文件不认类型，一律按二进制交出去；系统按文件名的扩展名再判断。 */
private const val FILE_MIME = "application/octet-stream"

/** 分析帧要大一些，屏幕上的二维码每个模块才有好几个像素。 */
private val RECEIVE_ANALYSIS = AnalysisSize(1280, 960)

/** 两倍变焦：手机隔 20–30 厘米时码能占满取景框的大半；会被夹到设备允许的范围里。 */
private const val RECEIVE_ZOOM = 2f

/** 页面的全部回调。 */
class QrTransferActions(
    val onBack: () -> Unit = {},
    val onMode: (TransferMode) -> Unit = {},
    val onKind: (PayloadKind) -> Unit = {},
    val onText: (String) -> Unit = {},
    val onPickFile: () -> Unit = {},
    val onDensity: (Density) -> Unit = {},
    val onFps: (Int) -> Unit = {},
    val onStart: () -> Unit = {},
    val onStop: () -> Unit = {},
    val onPermissionAction: () -> Unit = {},
    val onRetryCamera: () -> Unit = {},
    val onRestart: () -> Unit = {},
    val onSave: () -> Unit = {},
    val onShare: () -> Unit = {},
    val onCopy: () -> Unit = {},
)

/**
 * 屏幕传文件页面（无状态）。
 *
 * @param camera 相机会话的状态（接收时用）。
 * @param sendFrame 发送中正在显示的一帧。每秒变好几次，只在全屏层里读。
 * @param preview 取景框里的相机画面；预览图里不传。
 */
@Composable
fun QrTransferScreen(
    state: QrTransferUiState,
    permission: PermissionUiState,
    camera: CameraStatus,
    sendFrame: State<SendFrame?>,
    actions: QrTransferActions,
    modifier: Modifier = Modifier,
    preview: @Composable BoxScope.() -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val send = state.send
    val receive = state.receive
    val phase = receive.progress.phase
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    ToggleHaptic(on = send.playing, origin = "qrtransfer")
    TransitionHaptic(phase, origin = "qrtransfer") { from, to -> receiveHaptic(from, to) }

    val receiveMode = state.mode == TransferMode.RECEIVE
    ToolScaffold(
        title = stringResource(R.string.tool_qr_transfer),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.qrtransfer_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = when {
            !receiveMode -> {
                {
                    ToolActionRow(
                        primary = {
                            PrimaryActionButton(
                                text = stringResource(R.string.qrtransfer_start),
                                onClick = {
                                    // 点按钮不会抢走输入框的焦点，不收起的话键盘会留在全屏层上
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    actions.onStart()
                                },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = send.ready,
                            )
                        },
                    )
                }
            }
            !state.canReceive -> null
            else -> {
                { ReceiveActionRow(receive, actions) }
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.qrtransfer_info_title),
                closeContentDescription = stringResource(R.string.qrtransfer_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.qrtransfer_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.qrtransfer_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.qrtransfer_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.qrtransfer_info_failure)),
                ),
            )
            SendingOverlay(visible = send.playing, frame = sendFrame, onStop = actions.onStop)
        },
    ) {
        val slot = when {
            !receiveMode -> Slot.SEND
            !state.canReceive -> Slot.UNSUPPORTED
            else -> Slot.RECEIVE
        }
        PanelSwap(target = slot, key = { it }) { shown ->
            when (shown) {
                Slot.SEND -> SendPanel(send)
                Slot.UNSUPPORTED -> UnsupportedPanel()
                Slot.RECEIVE -> CameraPanelGate(
                    permission = permission,
                    rationale = stringResource(R.string.qrtransfer_rationale),
                    onPermissionAction = actions.onPermissionAction,
                    status = camera,
                    onRetry = actions.onRetryCamera,
                    containerColor = category.container,
                ) {
                    ReceivePanel(receive.progress, camera, preview)
                }
            }
        }

        // 方向开关不放进读数区：接收没有相机权限时读数区整块换成权限提示，开关在里面就切不回发送了
        ControlCard(title = stringResource(R.string.qrtransfer_mode_title)) {
            OptionGroup(
                labels = stringArrayResource(R.array.qrtransfer_modes).toList(),
                selectedIndex = state.mode.ordinal,
                onSelect = { actions.onMode(TransferMode.entries[it]) },
            )
        }

        when (slot) {
            Slot.SEND -> SendControls(send, actions)
            Slot.RECEIVE -> ReceiveDetails(receive, actions.onShare)
            Slot.UNSUPPORTED -> Unit
        }
    }
}

private enum class Slot { SEND, RECEIVE, UNSUPPORTED }

// ── 发送 ──

@Composable
private fun SendPanel(send: SendUiState) {
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val blocks = send.blocks
    val seconds = send.roundSeconds?.let(QrTransferFormat::wholeSeconds)
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(
            stringResource(
                when {
                    send.loading -> R.string.qrtransfer_chip_loading
                    send.status == SendStatus.READY -> R.string.qrtransfer_chip_ready
                    send.status == SendStatus.TOO_LARGE -> R.string.qrtransfer_chip_too_large
                    else -> R.string.qrtransfer_chip_empty
                },
            ),
        )
        val description = if (blocks != null && seconds != null) {
            stringResource(R.string.qrtransfer_blocks_description, blocks, seconds)
        } else {
            stringResource(R.string.qrtransfer_blocks_missing)
        }
        HeroReading(
            value = blocks?.toString() ?: missing,
            unit = stringResource(R.string.qrtransfer_unit_blocks),
            style = typography.readingPanelCompact,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        Text(
            text = sendSummary(send, seconds),
            style = typography.bodyStrong,
            color = colors.ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun sendSummary(send: SendUiState, seconds: Int?): String {
    val data = send.dataBytes
    return when {
        send.status == SendStatus.TOO_LARGE -> stringResource(R.string.qrtransfer_issue_too_large)
        send.kind == PayloadKind.FILE && send.fileIssue == FileIssue.UNREADABLE && send.file == null ->
            stringResource(R.string.qrtransfer_issue_unreadable)
        data == null || seconds == null -> stringResource(
            if (send.kind == PayloadKind.TEXT) R.string.qrtransfer_issue_empty_text else R.string.qrtransfer_issue_empty_file,
        )
        send.kind == PayloadKind.TEXT -> stringResource(R.string.qrtransfer_summary_text, QrTransferFormat.bytes(data), seconds)
        else -> stringResource(R.string.qrtransfer_summary_file, safeFileName(send.file?.name.orEmpty()), QrTransferFormat.bytes(data), seconds)
    }
}

@Composable
private fun SendControls(send: SendUiState, actions: QrTransferActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.qrtransfer_content_title)) {
        OptionGroup(
            labels = stringArrayResource(R.array.qrtransfer_kinds).toList(),
            selectedIndex = send.kind.ordinal,
            onSelect = { actions.onKind(PayloadKind.entries[it]) },
        )
        key(send.kind) {
            when (send.kind) {
                PayloadKind.TEXT -> TransferTextField(initial = send.text, onText = actions.onText)
                PayloadKind.FILE -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = send.file?.name ?: stringResource(R.string.qrtransfer_no_file),
                        style = typography.bodyStrong,
                        color = if (send.file != null) colors.ink else colors.inkSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    SmallPillButton(
                        text = stringResource(R.string.qrtransfer_pick_file),
                        onClick = actions.onPickFile,
                        enabled = !send.loading,
                        containerColor = colors.track,
                    )
                }
            }
        }
        val (note, alert) = contentNote(send)
        if (note != null) Text(note, style = typography.note, color = if (alert) colors.alert else colors.inkSecondary)
    }

    ControlCard(title = stringResource(R.string.qrtransfer_rate_title)) {
        LabeledOptions(
            label = stringResource(R.string.qrtransfer_density_label),
            labels = stringArrayResource(R.array.qrtransfer_densities).toList(),
            selectedIndex = send.density.ordinal,
            onSelect = { actions.onDensity(Density.entries[it]) },
        )
        LabeledOptions(
            label = stringResource(R.string.qrtransfer_speed_label),
            labels = TransferSpeed.options.map { it.toString() },
            selectedIndex = TransferSpeed.options.indexOf(send.fps).coerceAtLeast(0),
            onSelect = { actions.onFps(TransferSpeed.options[it]) },
        )
        Text(
            stringResource(
                R.string.qrtransfer_rate_note,
                QrTransferFormat.kbPerSecond(QrTransferFormat.maxBytesPerSecond(send.density, send.fps)),
            ),
            style = typography.note,
            color = colors.inkSecondary,
        )
    }

    NoteBar(text = stringResource(R.string.qrtransfer_send_usage), label = stringResource(R.string.ui_note_usage))
    NoteBar(text = stringResource(R.string.qrtransfer_send_limit), label = stringResource(R.string.ui_note_limit))
}

/** 内容卡最后一行：大小，或问题（问题用警示色）。 */
@Composable
private fun contentNote(send: SendUiState): Pair<String?, Boolean> = when (send.kind) {
    PayloadKind.TEXT -> when {
        send.textBytes > TransferContainer.MAX_DATA_BYTES -> stringResource(R.string.qrtransfer_issue_too_large) to true
        send.text.isEmpty() -> null to false
        else -> stringResource(R.string.qrtransfer_text_size, QrTransferFormat.bytes(send.textBytes)) to false
    }
    PayloadKind.FILE -> when {
        send.loading -> stringResource(R.string.qrtransfer_file_loading) to false
        send.fileIssue == FileIssue.TOO_LARGE -> stringResource(R.string.qrtransfer_file_too_large) to true
        send.fileIssue == FileIssue.UNREADABLE -> stringResource(R.string.qrtransfer_file_unreadable) to true
        send.file != null -> stringResource(R.string.qrtransfer_file_size, QrTransferFormat.bytes(send.file.size)) to false
        else -> null to false
    }
}

@Composable
private fun LabeledOptions(label: String, labels: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary)
        OptionGroup(labels = labels, selectedIndex = selectedIndex, onSelect = onSelect, modifier = Modifier.fillMaxWidth())
    }
}

/**
 * 多行文字框：浅灰底、自绘占位字，内容经 snapshotFlow 推给 ViewModel。
 * 不进 saved state：文字最多几百 KB，写进系统保存的状态里会超出上限；转屏时 ViewModel 还在，初值照样取得回来。
 */
@Composable
private fun TransferTextField(initial: String, onText: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = remember { TextFieldState(initial) }
    val update by rememberUpdatedState(onText)
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { update(it) }
    }
    val hint = stringResource(R.string.qrtransfer_text_hint)
    val description = stringResource(R.string.qrtransfer_text_field)
    Box(
        Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.card)
            .background(colors.track)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        if (field.text.isEmpty()) {
            Text(hint, style = typography.cardTitle, color = colors.inkSecondary)
        }
        BasicTextField(
            state = field,
            textStyle = typography.cardTitle.copy(color = colors.ink),
            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
            cursorBrush = SolidColor(colors.ink),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Default),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = description },
        )
    }
}

/**
 * 全屏播放：白底 + 当前这一帧的二维码 + 底部一行「第几帧 · 共几块 · 点任意处停止」。点任意处、按返回停止。
 * 白底、黑码不跟主题：扫码要最大对比。帧只在这里读，每秒换几次只重组这一层。
 */
@Composable
private fun SendingOverlay(visible: Boolean, frame: State<SendFrame?>, onStop: () -> Unit) {
    BackHandler(enabled = visible, onBack = onStop)
    val motion = ToolboxTheme.motion
    AnimatedVisibility(visible = visible, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
        val stopLabel = stringResource(R.string.qrtransfer_playing_stop)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.White)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClickLabel = stopLabel,
                    onClick = onStop,
                )
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
                .padding(OverlayMargin),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val current = frame.value
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (current != null) {
                    ModuleGridCanvas(
                        grid = current.grid,
                        quiet = BarcodeLayout.QR_QUIET,
                        modifier = Modifier.fillMaxSize(),
                        contentDescription = stringResource(R.string.qrtransfer_playing_description, current.k),
                    )
                }
            }
            Text(
                text = if (current != null) stringResource(R.string.qrtransfer_playing_line, current.seq + 1, current.k) else "",
                style = ToolboxTheme.typography.sectionLabel,
                color = ToolboxTheme.colors.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
    }
}

private val OverlayMargin = 16.dp

// ── 接收 ──

@Composable
private fun UnsupportedPanel() {
    InstrumentPanel(containerColor = Category.LIGHT_COLOR.color.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(R.string.qrtransfer_status_unsupported))
        Text(
            stringResource(R.string.qrtransfer_unsupported_text),
            style = ToolboxTheme.typography.bodyStrong,
            color = ToolboxTheme.colors.ink,
        )
    }
}

@Composable
private fun ReceivePanel(progress: ReceiveProgress, camera: CameraStatus, preview: @Composable BoxScope.() -> Unit) {
    val category = Category.LIGHT_COLOR.color
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        CameraViewfinder(
            // 收完后相机关了，不再写「正在打开摄像头」
            label = if (progress.phase.finished) null else stringResource(viewfinderLabel(camera)),
            contentDescription = stringResource(R.string.qrtransfer_viewfinder_description),
            content = preview,
        )
        StatusChip(
            text = stringResource(
                when (progress.phase) {
                    ReceivePhase.WAITING -> R.string.qrtransfer_chip_waiting
                    ReceivePhase.RECEIVING -> R.string.qrtransfer_chip_receiving
                    ReceivePhase.SOLVING -> R.string.qrtransfer_chip_solving
                    ReceivePhase.DONE -> R.string.qrtransfer_chip_done
                    ReceivePhase.FAILED -> R.string.qrtransfer_chip_failed
                },
            ),
            tone = if (progress.phase == ReceivePhase.FAILED) ChipTone.Alert else ChipTone.Ink,
        )
        val percent = progress.percent
        val description = if (percent != null) {
            stringResource(R.string.qrtransfer_percent_description, percent)
        } else {
            stringResource(R.string.qrtransfer_percent_missing)
        }
        HeroReading(
            value = percent?.toString() ?: missing,
            unit = stringResource(R.string.unit_percent),
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        Text(
            text = receiveLine(progress),
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
        )
    }
}

@Composable
private fun receiveLine(progress: ReceiveProgress): String = when (progress.phase) {
    ReceivePhase.DONE -> stringResource(
        R.string.qrtransfer_line_done,
        when (val c = progress.content) {
            is TransferContent.File -> "${c.name} · ${QrTransferFormat.bytes(c.data.size)}"
            else -> stringResource(R.string.qrtransfer_received_text)
        },
    )
    ReceivePhase.FAILED -> stringResource(R.string.qrtransfer_line_failed)
    ReceivePhase.SOLVING -> stringResource(R.string.qrtransfer_line_solving, progress.k)
    ReceivePhase.WAITING, ReceivePhase.RECEIVING -> when {
        progress.stalled -> stringResource(R.string.qrtransfer_line_stalled)
        progress.phase == ReceivePhase.WAITING -> stringResource(R.string.qrtransfer_line_waiting)
        progress.bytesPerSecond != null && progress.remainingSeconds != null -> stringResource(
            R.string.qrtransfer_line_progress,
            progress.rank,
            progress.k,
            QrTransferFormat.kbPerSecond(progress.bytesPerSecond),
            QrTransferFormat.wholeSeconds(progress.remainingSeconds),
        )
        else -> stringResource(R.string.qrtransfer_line_progress_no_rate, progress.rank, progress.k)
    }
}

@Composable
private fun ReceiveDetails(receive: ReceiveUiState, onShare: () -> Unit) {
    val progress = receive.progress
    // 收完、校验失败、途中换了内容时，读数卡下面展开一块；块间距跟着一起展开
    val extra = receive.takeIf { progress.phase.finished || progress.switched }
    FollowedBy(
        value = extra,
        gap = ToolboxDimens.SectionGapCompact,
        above = {
            ReadingCardRow {
                ReadingCard(stringResource(R.string.qrtransfer_frames_useful), progress.useful.toString(), dark = true, size = ReadingCardSize.Small)
                ReadingCard(stringResource(R.string.qrtransfer_frames_duplicate), progress.duplicate.toString(), size = ReadingCardSize.Small)
                ReadingCard(stringResource(R.string.qrtransfer_frames_foreign), progress.foreign.toString(), size = ReadingCardSize.Small)
            }
        },
        below = { shown -> ReceiveResult(shown, onShare) },
    )
    NoteBar(text = stringResource(R.string.qrtransfer_receive_usage), label = stringResource(R.string.ui_note_usage))
}

@Composable
private fun ReceiveResult(receive: ReceiveUiState, onShare: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val progress = receive.progress
    when (progress.phase) {
        ReceivePhase.DONE -> ControlCard(title = stringResource(R.string.qrtransfer_result_title)) {
            when (val content = progress.content) {
                is TransferContent.Text -> {
                    val shown = QrTransferFormat.previewText(content.text)
                    Text(shown, style = typography.body, color = colors.ink)
                    if (shown.length < content.text.length) {
                        Text(stringResource(R.string.qrtransfer_result_truncated), style = typography.note, color = colors.inkSecondary)
                    }
                }
                is TransferContent.File -> ReceivedFile(content, ready = receive.savedFile != null, onShare = onShare)
                null -> Unit
            }
            outcomeText(receive.outcome)?.let { (text, alert) ->
                Text(text, style = typography.note, color = if (alert) colors.alert else colors.inkSecondary)
            }
        }
        ReceivePhase.FAILED -> ControlCard(title = stringResource(R.string.qrtransfer_result_title)) {
            Text(stringResource(R.string.qrtransfer_result_failed), style = typography.bodyStrong, color = colors.ink)
        }
        else -> if (progress.switched) {
            NoteBar(text = stringResource(R.string.qrtransfer_switched), label = stringResource(R.string.ui_note_caution))
        }
    }
}

@Composable
private fun ReceivedFile(content: TransferContent.File, ready: Boolean, onShare: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(content.name, style = typography.bodyStrong, color = colors.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                stringResource(R.string.qrtransfer_result_file_size, QrTransferFormat.bytes(content.data.size)),
                style = typography.label,
                color = colors.inkSecondary,
            )
        }
        SmallPillButton(
            text = stringResource(R.string.qrtransfer_share),
            onClick = onShare,
            enabled = ready,
            containerColor = colors.track,
        )
    }
    Text(stringResource(R.string.qrtransfer_result_cache_note), style = typography.note, color = colors.inkSecondary)
}

/** 结果卡最后一行：保存、分享、写缓存的结果（失败用警示色）。复制的结果写在按钮上，这里不重复。 */
@Composable
private fun outcomeText(outcome: ReceiveOutcome?): Pair<String, Boolean>? = when (outcome) {
    ReceiveOutcome.SAVED -> stringResource(R.string.qrtransfer_outcome_saved) to false
    ReceiveOutcome.SAVE_FAILED -> stringResource(R.string.qrtransfer_outcome_save_failed) to true
    ReceiveOutcome.SHARE_FAILED -> stringResource(R.string.qrtransfer_outcome_share_failed) to true
    ReceiveOutcome.WRITE_FAILED -> stringResource(R.string.qrtransfer_outcome_write_failed) to true
    ReceiveOutcome.COPIED, null -> null
}

/**
 * 接收的底部按钮。没收完：「重新接收」（收到过帧才可点）；收完：文件「保存到…」/ 文字「复制」，次按钮「再收一个」。
 * 同一个调用，次按钮按状态给 null。
 */
@Composable
private fun ReceiveActionRow(receive: ReceiveUiState, actions: QrTransferActions) {
    val progress = receive.progress
    val done = progress.phase == ReceivePhase.DONE
    val content = progress.content
    ToolActionRow(
        primary = {
            when {
                done && content is TransferContent.File -> PrimaryActionButton(
                    text = stringResource(R.string.qrtransfer_save),
                    onClick = actions.onSave,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = receive.savedFile != null,
                )
                done -> PrimaryActionButton(
                    text = stringResource(
                        if (receive.outcome == ReceiveOutcome.COPIED) R.string.qrtransfer_copied else R.string.qrtransfer_copy,
                    ),
                    onClick = actions.onCopy,
                    modifier = Modifier.fillMaxWidth(),
                )
                else -> PrimaryActionButton(
                    text = stringResource(R.string.qrtransfer_restart),
                    onClick = actions.onRestart,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = progress.anyFrame || progress.phase == ReceivePhase.FAILED,
                )
            }
        },
        secondary = if (done) {
            { SecondaryActionButton(stringResource(R.string.qrtransfer_again), actions.onRestart) }
        } else {
            null
        },
    )
}

// ── 预览 ──

private val PreviewGranted = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Granted)
private val PreviewOpen = CameraStatus.Opening

@Composable
private fun QrTransferPreviewFrame(
    state: QrTransferUiState,
    permission: PermissionUiState = PreviewGranted,
    frame: SendFrame? = null,
) {
    ToolboxTheme(reducedMotion = true) {
        QrTransferScreen(
            state = state,
            permission = permission,
            camera = PreviewOpen,
            sendFrame = remember { mutableStateOf(frame) },
            actions = QrTransferActions(),
        )
    }
}

private val PreviewFileSend = SendUiState(kind = PayloadKind.FILE, file = PickedFile("report.pdf", 88_400))

@Preview(name = "发送 · 就绪", widthDp = 390, heightDp = 1300)
@Composable
private fun QrTransferSendReadyPreview() = QrTransferPreviewFrame(QrTransferUiState(send = PreviewFileSend))

@Preview(name = "发送 · 内容太大", widthDp = 390, heightDp = 1300)
@Composable
private fun QrTransferSendTooLargePreview() = QrTransferPreviewFrame(
    QrTransferUiState(send = SendUiState(kind = PayloadKind.FILE, file = PickedFile("video.mp4", 0), fileIssue = FileIssue.TOO_LARGE)),
)

@Preview(name = "接收 · 等待", widthDp = 390, heightDp = 1100)
@Composable
private fun QrTransferReceiveWaitingPreview() = QrTransferPreviewFrame(QrTransferUiState(mode = TransferMode.RECEIVE))

@Preview(name = "接收 · 进行中", widthDp = 390, heightDp = 1100)
@Composable
private fun QrTransferReceivingPreview() = QrTransferPreviewFrame(
    QrTransferUiState(
        mode = TransferMode.RECEIVE,
        receive = ReceiveUiState(
            progress = ReceiveProgress(
                phase = ReceivePhase.RECEIVING, rank = 96, k = 178, blockSize = 483, streamLen = 85_900,
                useful = 96, duplicate = 211, foreign = 0, bytesPerSecond = 2_900.0, remainingSeconds = 27.4,
            ),
        ),
    ),
)

@Preview(name = "接收 · 收完（文件）", widthDp = 390, heightDp = 1300)
@Composable
private fun QrTransferReceivedFilePreview() = QrTransferPreviewFrame(
    QrTransferUiState(
        mode = TransferMode.RECEIVE,
        receive = ReceiveUiState(
            progress = ReceiveProgress(
                phase = ReceivePhase.DONE, rank = 178, k = 178, blockSize = 483, streamLen = 85_900, useful = 178, duplicate = 402,
                content = TransferContent.File("report.pdf", ByteArray(85_884)),
            ),
            savedFile = File("report.pdf"),
        ),
    ),
)

@Preview(name = "接收 · 没有相机", widthDp = 390, heightDp = 844)
@Composable
private fun QrTransferNoCameraPreview() = QrTransferPreviewFrame(QrTransferUiState(canReceive = false, mode = TransferMode.RECEIVE))

@Preview(name = "接收 · 没有权限", widthDp = 390, heightDp = 1000)
@Composable
private fun QrTransferNoPermissionPreview() = QrTransferPreviewFrame(
    QrTransferUiState(mode = TransferMode.RECEIVE),
    permission = PermissionUiState(AppPermission.CAMERA, PermissionStatus.NotRequested),
)

@Preview(name = "360 dp 大字", widthDp = 360, heightDp = 1600, fontScale = 1.3f)
@Composable
private fun QrTransferLargeFontPreview() = QrTransferPreviewFrame(
    QrTransferUiState(send = SendUiState(text = "你好，世界", textBytes = 15)),
)

@Preview(name = "全屏播放", widthDp = 390, heightDp = 844)
@Composable
private fun QrTransferPlayingPreview() {
    val stream = TransferContainer.pack(TransferContent.Text("你好，世界")) ?: ByteArray(TransferContainer.FIXED_BYTES)
    val encoder = FountainEncoder(stream, Density.MEDIUM.blockSize, sessionId = 7)
    val grid = QrFrameCodec.toGrid(encoder.frame(0).toBytes())
    QrTransferPreviewFrame(
        QrTransferUiState(send = SendUiState(text = "你好，世界", textBytes = 15, playing = true)),
        frame = grid?.let { SendFrame(it, 0, encoder.k) },
    )
}
