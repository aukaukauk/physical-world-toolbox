package dev.toolbox.feature.qrtransfer

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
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
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import java.io.File

/**
 * 屏幕传输入口。签名固定，导航图直接调用。
 *
 * 发送：在读数区里连续显示彩点码或二维码，保持亮屏；退后台、离开页面立即停。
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

    val receiving = cameraWanted(state, gate.state.isReady)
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
    KeepScreenOn(state.send.playing || receiving)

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
            onPaste = {
                context.getSystemService(ClipboardManager::class.java)?.primaryClip
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.coerceToText(context)
                    ?.toString()
            },
            onPickFile = {
                try {
                    openLauncher.launch(arrayOf("*/*"))
                } catch (_: ActivityNotFoundException) {
                    vm.onPickFailed()
                }
            },
            onCode = vm::selectCode,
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

/** 分析帧要大一些，屏幕上的码每个点才有好几个像素。 */
private val RECEIVE_ANALYSIS = AnalysisSize(1280, 960)

/** 两倍变焦：手机隔 20–30 厘米时码能占满取景框的大半；会被夹到设备允许的范围里。 */
private const val RECEIVE_ZOOM = 2f

/** 页面的全部回调。 */
class QrTransferActions(
    val onBack: () -> Unit = {},
    val onMode: (TransferMode) -> Unit = {},
    val onKind: (PayloadKind) -> Unit = {},
    val onText: (String) -> Unit = {},
    /** 读剪贴板里的文字；没有时为 null。 */
    val onPaste: () -> String? = { null },
    val onPickFile: () -> Unit = {},
    val onCode: (CodeKind) -> Unit = {},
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
 * 屏幕传输页面（无状态）。
 *
 * @param camera 相机会话的状态（接收时用）。
 * @param sendFrame 发送中正在显示的一帧。每秒变好几次，只在画码的那一小块里读。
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

    // 输入框的内容放在这一层：粘贴按钮（不管放在哪）都能改它；切到文件再切回来也还在
    val textField = remember { TextFieldState(send.text) }
    val onText by rememberUpdatedState(actions.onText)
    LaunchedEffect(textField) {
        snapshotFlow { textField.text.toString() }.collect { onText(it) }
    }
    // 整段换成剪贴板里的文字；剪贴板空着时什么也不做
    val paste = { actions.onPaste()?.takeIf { it.isNotEmpty() }?.let { textField.setTextAndPlaceCursorAtEnd(it) } ?: Unit }

    val slot = transferSlot(state)
    ToolScaffold(
        title = stringResource(R.string.tool_qr_transfer),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.qrtransfer_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (slot == TransferSlot.UNSUPPORTED) {
            null
        } else {
            {
                TransferActionRow(
                    send = send,
                    receive = receiveButtons(receive).takeIf { slot == TransferSlot.RECEIVE },
                    actions = actions,
                    onStart = {
                        // 点按钮不会抢走输入框的焦点，不收起的话键盘会挡住码
                        focus.clearFocus()
                        keyboard?.hide()
                        actions.onStart()
                    },
                )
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
        },
    ) {
        PanelSwap(target = slot, key = { it }) { shown ->
            when (shown) {
                TransferSlot.SEND -> CodePanel(send, sendFrame)
                TransferSlot.UNSUPPORTED -> UnsupportedPanel()
                TransferSlot.RECEIVE -> CameraPanelGate(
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
        ControlCard {
            OptionGroup(
                labels = stringArrayResource(R.array.qrtransfer_modes).toList(),
                selectedIndex = state.mode.ordinal,
                onSelect = { actions.onMode(TransferMode.entries[it]) },
            )
        }

        val motion = ToolboxTheme.motion
        AnimatedContent(targetState = slot, transitionSpec = { motion.contentSwap() }, label = "qrtransfer-details") { shown ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                when (shown) {
                    TransferSlot.SEND -> SendControls(send, actions, textField, paste)
                    TransferSlot.RECEIVE -> ReceiveDetails(receive, actions.onShare)
                    TransferSlot.UNSUPPORTED -> Unit
                }
            }
        }
    }
}

// ── 发送 ──

/**
 * 发送的读数区：一直画着码。没在播放时是第 0 帧（点开始后的第一帧就是它），播放中每秒换几次；
 * 还不能发时同一块地方写原因，读数区不变大小。帧只在这里读，每秒换几次只重组这一块。
 * 码直接画在读数区的底色上，不全屏、不调亮度：深色配浅色底色对比够。
 * 彩点码外圈本来就要留一圈底色，读数区的边距因此收窄，码画得大一点。
 */
@Composable
private fun CodePanel(send: SendUiState, frame: State<SendFrame?>) {
    val colors = ToolboxTheme.colors
    InstrumentPanel(containerColor = Category.LIGHT_COLOR.color.container, contentPadding = PaddingValues(CODE_PADDING)) {
        val latest = frame.value
        val latestIssue = sendIssue(send)
        // 有码 ↔ 没有码、换了一种码、换了一种原因才过渡；一帧一帧的码直接换
        val swap = rememberValueSwap(if (latest != null) latest.image::class else latestIssue, latest to latestIssue)
        val (current, issue) = swap.shown
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .graphicsLayer { alpha = swap.alpha() },
            contentAlignment = Alignment.Center,
        ) {
            if (current != null) {
                val description = stringResource(
                    if (send.playing) R.string.qrtransfer_playing_description else R.string.qrtransfer_code_description,
                    current.k,
                )
                when (val image = current.image) {
                    is CodeImage.Dots -> DotCodeCanvas(image.colors, CODE_PADDING, description, Modifier.fillMaxSize())
                    is CodeImage.Qr -> ModuleGridCanvas(
                        grid = image.grid,
                        quiet = BarcodeLayout.QR_QUIET,
                        modifier = Modifier.fillMaxSize(),
                        contentDescription = description,
                        background = Color.Transparent,
                    )
                }
            } else if (issue != null) {
                Text(issue, style = ToolboxTheme.typography.bodyStrong, color = colors.ink, textAlign = TextAlign.Center)
            }
        }
    }
}

/** 读数区里码四周的边距。 */
private val CODE_PADDING = 16.dp

/** 还不能发的原因；能发、正在读文件时为 null。 */
@Composable
private fun sendIssue(send: SendUiState): String? = when {
    send.loadingFile -> null
    send.status == SendStatus.READY -> null
    send.status == SendStatus.TOO_LARGE -> stringResource(
        if (send.kind == PayloadKind.FILE) R.string.qrtransfer_file_too_large else R.string.qrtransfer_text_too_large,
    )
    send.kind == PayloadKind.FILE && send.fileIssue == FileIssue.UNREADABLE && send.file == null ->
        stringResource(R.string.qrtransfer_issue_unreadable)
    // 文字没写时发默认内容，不会走到这里；只剩还没选文件
    else -> stringResource(R.string.qrtransfer_issue_empty_file)
}

/**
 * 内容卡。没有「文字 / 文件」切换：平时是输入框，下面「粘贴」「选择文件」；选了文件就发文件，
 * 文件那一行有「改发文字」回到输入框（写过的文字还在）。
 */
@Composable
private fun SendControls(send: SendUiState, actions: QrTransferActions, textField: TextFieldState, paste: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    ControlCard {
        val note = contentNote(send)
        val showNote = note == ContentNote.NO_PICKER || note == ContentNote.FILE_UNREADABLE && send.file != null
        FollowedBy(
            value = if (showNote) contentNoteText(note, send) else null,
            gap = CARD_GAP,
            above = {
                AnimatedContent(
                    targetState = send,
                    modifier = Modifier.fillMaxWidth(),
                    transitionSpec = { motion.contentSwap() },
                    contentKey = { it.kind },
                    label = "qrtransfer-kind",
                ) { shown ->
                    SwapPane(0.dp) {
                        when (shown.kind) {
                            PayloadKind.TEXT -> Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextFieldBox(textField, Modifier.fillMaxWidth())
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SmallPillButton(stringResource(R.string.qrtransfer_paste), paste, containerColor = colors.track)
                                    SmallPillButton(stringResource(R.string.qrtransfer_pick_file), actions.onPickFile, containerColor = colors.track)
                                }
                            }
                            PayloadKind.FILE -> FileRow(shown, actions)
                        }
                    }
                }
            },
        ) { text -> Text(text, style = typography.note, color = colors.alert) }
    }

    ControlCard {
        FollowedBy(
            value = send.density.takeIf { send.code == CodeKind.QR },
            gap = CARD_GAP,
            above = {
                LabeledOptions(
                    label = stringResource(R.string.qrtransfer_code_label),
                    labels = stringArrayResource(R.array.qrtransfer_codes).toList(),
                    selectedIndex = send.code.ordinal,
                    onSelect = { actions.onCode(CodeKind.entries[it]) },
                )
            },
        ) { density ->
            LabeledOptions(
                label = stringResource(R.string.qrtransfer_density_label),
                labels = stringArrayResource(R.array.qrtransfer_densities).toList(),
                selectedIndex = density.ordinal,
                onSelect = { actions.onDensity(Density.entries[it]) },
            )
        }
        LabeledOptions(
            label = stringResource(R.string.qrtransfer_speed_label),
            labels = TransferSpeed.options.map { it.toString() },
            selectedIndex = TransferSpeed.options.indexOf(send.fps).coerceAtLeast(0),
            onSelect = { actions.onFps(TransferSpeed.options[it]) },
        )
    }

    val missing = stringResource(R.string.value_missing)
    ReadingCardRow {
        ReadingCard(
            stringResource(R.string.qrtransfer_card_size),
            send.dataBytes?.takeIf { send.status == SendStatus.READY }?.let(QrTransferFormat::bytes) ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            stringResource(R.string.qrtransfer_card_round),
            send.roundSeconds?.let { stringResource(R.string.qrtransfer_seconds, QrTransferFormat.wholeSeconds(it)) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            stringResource(R.string.qrtransfer_card_max_rate),
            stringResource(R.string.qrtransfer_kbps, QrTransferFormat.kbPerSecond(QrTransferFormat.maxBytesPerSecond(send.blockSize, send.fps))),
            size = ReadingCardSize.Small,
        )
    }
}

/** 选好的文件：名字、大小，右边「改发文字」「换文件」。 */
@Composable
private fun FileRow(send: SendUiState, actions: QrTransferActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = send.file?.name ?: stringResource(R.string.qrtransfer_no_file),
                style = typography.bodyStrong,
                color = if (send.file != null) colors.ink else colors.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            send.file?.takeIf { send.fileIssue == null }?.let {
                Text(QrTransferFormat.bytes(it.size), style = typography.label, color = colors.inkSecondary)
            }
        }
        SmallPillButton(
            stringResource(R.string.qrtransfer_back_to_text),
            { actions.onKind(PayloadKind.TEXT) },
            containerColor = colors.track,
        )
        SmallPillButton(
            text = stringResource(R.string.qrtransfer_change_file),
            onClick = actions.onPickFile,
            enabled = !send.loading,
            containerColor = colors.track,
        )
    }
}

/** 白卡片里各块的间距，和 [ControlCard] 自己的一样。 */
private val CARD_GAP = 10.dp

/** 内容卡最后一行的文字；[ContentNote.NONE] 时为 null。 */
@Composable
private fun contentNoteText(note: ContentNote, send: SendUiState): String? = when (note) {
    ContentNote.NONE -> null
    ContentNote.TEXT_SIZE -> stringResource(R.string.qrtransfer_text_size, QrTransferFormat.bytes(send.textBytes))
    ContentNote.TEXT_TOO_LARGE -> stringResource(R.string.qrtransfer_text_too_large)
    ContentNote.FILE_LOADING -> stringResource(R.string.qrtransfer_file_loading)
    ContentNote.NO_PICKER -> stringResource(R.string.qrtransfer_file_no_picker)
    ContentNote.FILE_TOO_LARGE -> stringResource(R.string.qrtransfer_file_too_large)
    ContentNote.FILE_UNREADABLE -> stringResource(R.string.qrtransfer_file_unreadable)
    ContentNote.FILE_SIZE -> send.file?.let { stringResource(R.string.qrtransfer_file_size, QrTransferFormat.bytes(it.size)) }
}

@Composable
private fun LabeledOptions(label: String, labels: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary)
        OptionGroup(labels = labels, selectedIndex = selectedIndex, onSelect = onSelect, modifier = Modifier.fillMaxWidth())
    }
}

/**
 * 多行文字框：浅灰底、自绘占位字。空着时占位字就是默认要发的仓库网址（读数区画的也是它）。
 * 不进 saved state：文字最多几百 KB，写进系统保存的状态里会超出上限；转屏时 ViewModel 还在，初值照样取得回来。
 */
@Composable
private fun TextFieldBox(field: TextFieldState, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val description = stringResource(R.string.qrtransfer_text_field)
    Box(
        modifier
            .clip(ToolboxTheme.shapes.card)
            .background(colors.track)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        if (field.text.isEmpty()) {
            Text(SendUiState.SAMPLE_TEXT, style = typography.cardTitle, color = colors.inkSecondary)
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

// ── 接收 ──

@Composable
private fun UnsupportedPanel() {
    InstrumentPanel(containerColor = Category.LIGHT_COLOR.color.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
            contentDescription = stringResource(R.string.qrtransfer_viewfinder_description),
            content = preview,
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
    }
}

@Composable
private fun ReceiveDetails(receive: ReceiveUiState, onShare: () -> Unit) {
    val progress = receive.progress
    val missing = stringResource(R.string.value_missing)
    // 收完、校验失败时，读数卡下面展开结果卡；块间距跟着一起展开
    val extra = receive.takeIf { progress.phase.finished }
    FollowedBy(
        value = extra,
        gap = ToolboxDimens.SectionGapCompact,
        above = {
            ReadingCardRow {
                ReadingCard(
                    stringResource(R.string.qrtransfer_card_received),
                    if (progress.k > 0) stringResource(R.string.qrtransfer_blocks_ratio, progress.rank, progress.k) else missing,
                    size = ReadingCardSize.Small,
                )
                ReadingCard(
                    stringResource(R.string.qrtransfer_card_rate),
                    progress.bytesPerSecond?.takeIf { !progress.phase.finished }
                        ?.let { stringResource(R.string.qrtransfer_kbps, QrTransferFormat.kbPerSecond(it)) } ?: missing,
                    size = ReadingCardSize.Small,
                )
                ReadingCard(
                    stringResource(R.string.qrtransfer_card_remaining),
                    progress.remainingSeconds?.takeIf { !progress.phase.finished }
                        ?.let { stringResource(R.string.qrtransfer_seconds, QrTransferFormat.wholeSeconds(it)) } ?: missing,
                    size = ReadingCardSize.Small,
                )
            }
        },
        below = { shown -> ReceiveResult(shown, onShare) },
    )
}

@Composable
private fun ReceiveResult(receive: ReceiveUiState, onShare: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val progress = receive.progress
    when (progress.phase) {
        ReceivePhase.DONE -> ControlCard {
            FollowedBy(
                value = outcomeText(receive.outcome),
                gap = CARD_GAP,
                above = {
                    Column(verticalArrangement = Arrangement.spacedBy(CARD_GAP)) {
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
                    }
                },
            ) { (text, alert) ->
                Text(text, style = typography.note, color = if (alert) colors.alert else colors.inkSecondary)
            }
        }
        ReceivePhase.FAILED -> ControlCard {
            Text(stringResource(R.string.qrtransfer_result_failed), style = typography.bodyStrong, color = colors.ink)
        }
        else -> Unit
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
 * 底部按钮：发送时是开始 / 停止（[receive] 为 null），接收时按 [receiveButtons] 的结果画。
 * 发送和接收共用同一个调用，换方向时按钮原地换字；次按钮不要时给 null。
 */
@Composable
private fun TransferActionRow(send: SendUiState, receive: ReceiveButtons?, actions: QrTransferActions, onStart: () -> Unit) {
    val text = when (receive?.primary) {
        null -> if (send.playing) R.string.qrtransfer_playing_stop else R.string.qrtransfer_start
        ReceivePrimary.RESTART -> R.string.qrtransfer_restart
        ReceivePrimary.SAVE -> R.string.qrtransfer_save
        ReceivePrimary.COPY -> if (receive.copied) R.string.qrtransfer_copied else R.string.qrtransfer_copy
    }
    ToolActionRow(
        primary = {
            PrimaryActionButton(
                text = stringResource(text),
                textKey = text,
                active = receive == null && send.playing,
                activeContainerColor = Category.LIGHT_COLOR.color.container,
                activeContentColor = ToolboxTheme.colors.ink,
                onClick = when (receive?.primary) {
                    null -> if (send.playing) actions.onStop else onStart
                    ReceivePrimary.RESTART -> actions.onRestart
                    ReceivePrimary.SAVE -> actions.onSave
                    ReceivePrimary.COPY -> actions.onCopy
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = receive?.enabled ?: (send.playing || send.ready),
            )
        },
        secondary = if (receive?.again == true) {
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
private fun QrTransferSendReadyPreview() = QrTransferPreviewFrame(
    QrTransferUiState(send = PreviewFileSend),
    frame = previewFrame(TransferContent.File("report.pdf", ByteArray(88_400))),
)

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
    frame = previewFrame(TransferContent.Text("你好，世界")),
)

/** 预览图里画的一帧：内容的第 0 帧。 */
private fun previewFrame(content: TransferContent, code: CodeKind = CodeKind.DOTS): SendFrame? {
    val stream = TransferContainer.pack(content) ?: return null
    val encoder = FountainEncoder(stream, SendUiState(code = code).blockSize, sessionId = 7)
    return CodeImage.of(code, encoder.frame(0).toBytes())?.let { SendFrame(it, 0, encoder.k) }
}

@Preview(name = "发送 · 默认内容", widthDp = 390, heightDp = 1500)
@Composable
private fun QrTransferSendSamplePreview() = QrTransferPreviewFrame(
    QrTransferUiState(),
    frame = previewFrame(TransferContent.Text(SendUiState.SAMPLE_TEXT)),
)

@Preview(name = "发送 · 二维码", widthDp = 390, heightDp = 1500)
@Composable
private fun QrTransferSendQrPreview() = QrTransferPreviewFrame(
    QrTransferUiState(send = SendUiState(code = CodeKind.QR)),
    frame = previewFrame(TransferContent.Text(SendUiState.SAMPLE_TEXT), CodeKind.QR),
)

@Preview(name = "发送 · 播放中", widthDp = 390, heightDp = 1500)
@Composable
private fun QrTransferPlayingPreview() = QrTransferPreviewFrame(
    QrTransferUiState(send = SendUiState(text = "你好，世界", textBytes = 15, playing = true)),
    frame = previewFrame(TransferContent.Text("你好，世界")),
)
