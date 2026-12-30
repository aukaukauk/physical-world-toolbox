package dev.toolbox.feature.usb

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.ui.color
import dev.toolbox.ui.components.CameraViewfinder
import dev.toolbox.ui.components.CameraViewfinderPlaceholder
import dev.toolbox.ui.components.CircleIconButton
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.LinkRow
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.rememberRowFades
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PasteClearButton
import dev.toolbox.ui.components.PasteClearWidth
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.ScrollingOptionGroup
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SettingGroup
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.TitleFit
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ValueRow
import dev.toolbox.ui.components.controlColorState
import dev.toolbox.ui.components.filled
import dev.toolbox.ui.components.icon
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberPacedText
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.theme.JetBrainsMono
import dev.toolbox.ui.theme.NoLigatures
import dev.toolbox.ui.theme.SmoothCornerShape
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.roundToInt

/**
 * USB 页面（无状态）。
 *
 * 上面一块写接的是什么，右边一根竖着的线：插上时往上推，读得到这台设备时灯亮。下面是「设备」「串口」「摄像头」几栏，
 * 设备没有的不列；完整的描述符在「全部描述符」那一层。没接设备时写接上什么能做什么，底部不放按钮。
 *
 * @param terminal 串口在收数据时每秒变二十次：直接传状态，只有写它的那一块去读，整页不跟着重组。
 * @param cameraPreview 外接相机的预览画面，铺满给的 Modifier；预览里给空的。
 */
@Composable
fun UsbScreen(
    state: UsbUiState,
    terminal: State<TerminalUi>,
    previewStatus: PreviewStatus,
    cameraPermission: PermissionUiState,
    onBack: () -> Unit,
    onSelectDevice: (String) -> Unit,
    onTab: (UsbTab) -> Unit,
    onPrimary: () -> Unit,
    onSend: (String) -> Unit,
    onCoding: (LineCoding) -> Unit,
    onMode: (TerminalMode) -> Unit,
    onEnding: (LineEnding) -> Unit,
    onClear: () -> Unit,
    onSelectCamera: (String) -> Unit,
    onCameraPermission: () -> Unit,
    onRetryPreview: () -> Unit,
    modifier: Modifier = Modifier,
    cameraPreview: @Composable (ExternalCameraInfo, Modifier) -> Unit = { _, _ -> },
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf(false) }
    val category = Category.DEVICE.color
    val motion = ToolboxTheme.motion
    val device = state.device
    // 看描述符的时候设备被拔掉：退回上一层，再插上也不自动进去
    LaunchedEffect(device == null) { if (device == null && state.loaded) details = false }
    val deeper = details && device != null
    val primary = state.primary.takeIf { !deeper || it == UsbPrimary.AUTHORIZE }
    BackHandler(enabled = deeper) { details = false }
    // 终端铺满屏幕。设备拔掉、换到别的栏时退出
    var fullTerminal by rememberSaveable { mutableStateOf(false) }
    val terminalShown = !deeper && state.shownTab == UsbTab.TERMINAL && state.chip?.supported == true
    LaunchedEffect(terminalShown) { if (!terminalShown && state.loaded) fullTerminal = false }
    val cover = remember { MutableTransitionState(fullTerminal && terminalShown) }
    cover.targetState = fullTerminal && terminalShown
    val pageTerminal = rememberUncovered(terminal, cover)
    // 页面里和全屏的发送框是同一份内容，进出全屏时打了一半的字还在
    val sendField = rememberTextFieldState()
    ToolScaffold(
        title = stringResource(if (deeper) R.string.usb_details else R.string.tool_usb),
        onBack = { if (deeper) details = false else onBack() },
        backContentDescription = stringResource(if (deeper) R.string.usb_details_back else R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.usb_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        depth = if (deeper) 1 else 0,
        bottomBar = if (primary != null) ({ PrimaryButton(primary, onPrimary) }) else null,
        overlay = {
            FullTerminal(
                cover = cover,
                state = state,
                terminal = terminal,
                field = sendField,
                onSend = onSend,
                onClear = onClear,
                onExit = { fullTerminal = false },
            )
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.tool_usb),
                what = stringResource(R.string.usb_info_what),
                principle = stringResource(R.string.usb_info_principle),
                usage = stringResource(R.string.usb_info_usage),
            )
        },
    ) {
        // 退场的那一份还要画一会儿：设备已经拔掉时用最后一次的
        val shownDevice = rememberLastNonNull(device)
        AnimatedContent(targetState = deeper, transitionSpec = { motion.pageSwap() }, label = "usb-depth") { inDetails ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                if (inDetails) {
                    if (shownDevice != null) DescriptorPane(state, shownDevice)
                    return@SwapPane
                }
                DevicePanel(state, previewStatus)
                val body = when {
                    !state.loaded -> UsbBody.LOADING
                    device != null -> UsbBody.DEVICE
                    state.hostSupported -> UsbBody.EMPTY
                    else -> UsbBody.UNSUPPORTED
                }
                AnimatedContent(targetState = body, transitionSpec = { motion.contentSwap() }, label = "usb-body") { shown ->
                    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
                        when (shown) {
                            UsbBody.LOADING -> Unit
                            UsbBody.EMPTY -> DeviceKinds()
                            UsbBody.UNSUPPORTED ->
                                NoteBar(stringResource(R.string.usb_unsupported_message), label = stringResource(R.string.ui_note_limit))
                            UsbBody.DEVICE -> if (shownDevice != null) {
                                DeviceBody(state, shownDevice, onSelectDevice, onTab, onDetails = { details = true }) { tab ->
                                    when (tab) {
                                        UsbTab.DESCRIPTORS -> Unit
                                        UsbTab.TERMINAL -> TerminalSection(
                                            state = state,
                                            terminal = pageTerminal,
                                            field = sendField,
                                            onSend = onSend,
                                            onCoding = onCoding,
                                            onMode = onMode,
                                            onEnding = onEnding,
                                            onClear = onClear,
                                            onExpand = { fullTerminal = true },
                                        )
                                        UsbTab.CAMERA -> CameraSection(
                                            state = state,
                                            status = previewStatus,
                                            permission = cameraPermission,
                                            onSelectCamera = onSelectCamera,
                                            onPermission = onCameraPermission,
                                            onRetry = onRetryPreview,
                                            preview = cameraPreview,
                                        )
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

/** 上面那块下面放什么。 */
private enum class UsbBody { LOADING, EMPTY, UNSUPPORTED, DEVICE }

/**
 * 页面里那块终端的内容。全屏的终端（[cover]）完全盖上来以后停在盖住前的样子，看不见的那一份不跟着收数据重排；
 * 一开始退出就换成最新的。
 */
@Composable
private fun rememberUncovered(terminal: State<TerminalUi>, cover: MutableTransitionState<Boolean>): State<TerminalUi> =
    remember(terminal, cover) {
        var last = Snapshot.withoutReadObservation { terminal.value }
        derivedStateOf {
            val covered = cover.isIdle && cover.currentState
            if (!covered) last = terminal.value
            last
        }
    }

/** 接着设备时的内容：接了几台时先选一台，再是各栏。[section] 画「设备」以外的那几栏。 */
@Composable
private fun DeviceBody(
    state: UsbUiState,
    device: UsbDeviceSnapshot,
    onSelectDevice: (String) -> Unit,
    onTab: (UsbTab) -> Unit,
    onDetails: () -> Unit,
    section: @Composable (UsbTab) -> Unit,
) {
    val motion = ToolboxTheme.motion
    // 接上第二台设备时设备列表展开出来，拔到只剩一台时收起。和下面的块间距放在展开的那一块里，收起到最后不跳
    val pickerDevices = rememberLastNonNull(state.devices.takeIf { it.size > 1 })
    val tabs = state.tabs
    val shownTabs = rememberLastNonNull(tabs.takeIf { it.size > 1 })
    Column {
        AnimatedVisibility(visible = state.devices.size > 1, enter = motion.expandEnter(), exit = motion.collapseExit()) {
            Box(Modifier.padding(bottom = ToolboxDimens.SectionGapCompact)) {
                pickerDevices?.let { DevicePicker(it, state.selected, onSelectDevice) }
            }
        }
        // 只有「设备」一栏时不放切换
        AnimatedVisibility(visible = tabs.size > 1, enter = motion.expandEnter(), exit = motion.collapseExit()) {
            Box(Modifier.padding(bottom = ToolboxDimens.SectionGapCompact)) {
                shownTabs?.let { list ->
                    SegmentedToggle(
                        labels = list.map { stringResource(it.label) },
                        selectedIndex = list.indexOf(state.shownTab).coerceAtLeast(0),
                        onSelect = { onTab(list[it]) },
                    )
                }
            }
        }
        // 切分页：旧的淡出、新的淡入，高度跟着过渡。终端输出、预览画面本身不加动画
        AnimatedContent(targetState = state.shownTab, transitionSpec = { motion.contentSwap() }, label = "usb-tab") { tab ->
            Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
                if (tab == UsbTab.DESCRIPTORS) DeviceSummary(state, device, onDetails) else section(tab)
            }
        }
    }
}

private val UsbTab.label: Int
    @StringRes get() = when (this) {
        UsbTab.DESCRIPTORS -> R.string.usb_tab_device
        UsbTab.TERMINAL -> R.string.usb_tab_terminal
        UsbTab.CAMERA -> R.string.usb_tab_camera
    }

// ── 底部按钮 ──

@Composable
private fun PrimaryButton(action: UsbPrimary, onClick: () -> Unit) {
    val text = stringResource(
        when (action) {
            UsbPrimary.AUTHORIZE -> R.string.usb_action_authorize
            UsbPrimary.OPEN_SERIAL -> R.string.usb_action_open_serial
            UsbPrimary.OPENING_SERIAL -> R.string.usb_action_opening
            UsbPrimary.CLOSE_SERIAL -> R.string.usb_action_close_serial
            UsbPrimary.OPEN_PREVIEW -> R.string.usb_action_open_preview
            UsbPrimary.CLOSE_PREVIEW -> R.string.usb_action_close_preview
        },
    )
    // 「进行中」（串口开着、预览开着）和稿子一样换成分类色底、深字
    PrimaryActionButton(
        text = text,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        active = action == UsbPrimary.CLOSE_SERIAL || action == UsbPrimary.CLOSE_PREVIEW,
        activeContainerColor = Category.DEVICE.color.container,
        activeContentColor = ToolboxTheme.colors.ink,
        enabled = action != UsbPrimary.OPENING_SERIAL,
    )
}

// ── 主读数区 ──

/** 接的是什么，右边一根竖着的线。 */
@Composable
private fun DevicePanel(state: UsbUiState, previewStatus: PreviewStatus) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val device = state.device
    val name = device?.let { UsbClassify.displayName(it) ?: stringResource(R.string.usb_device_unnamed) }
    val title = when {
        !state.loaded -> null
        name != null -> name
        state.hostSupported -> stringResource(R.string.usb_none_title)
        else -> stringResource(R.string.usb_unsupported_title)
    }
    val note = when {
        device != null -> device.manufacturer?.takeIf { it.isNotBlank() && it != name }
            ?: stringResource(R.string.usb_vid_pid, UsbVersions.hex4(device.vendorId), UsbVersions.hex4(device.productId))
        else -> null
    }
    val status = stringResource(
        when {
            !state.loaded -> R.string.usb_status_loading
            device == null -> if (state.hostSupported) R.string.usb_status_none else R.string.usb_status_unsupported
            state.serial == SerialStatus.Open -> R.string.usb_status_serial
            state.previewOn && previewStatus == PreviewStatus.Streaming -> R.string.usb_status_preview
            device.hasPermission -> R.string.usb_status_ready
            else -> R.string.usb_status_need_auth
        },
    )
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 200.dp)
            .background(Category.DEVICE.color.container, ToolboxTheme.shapes.panel),
        // 字在线的左边上下居中，插拔时位置不变
        contentAlignment = Alignment.CenterStart,
    ) {
        Cable(
            plugged = device != null,
            lit = device?.hasPermission == true,
            modifier = Modifier
                .matchParentSize()
                .clearAndSetSemantics { contentDescription = status },
        )
        Column(
            Modifier.padding(start = ToolboxDimens.PanelPadding, top = ToolboxDimens.PanelPadding, end = CableSpace, bottom = ToolboxDimens.PanelPadding),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (title != null) {
                Text(
                    TitleFit.breakable(title),
                    style = typography.displayTitle,
                    color = colors.ink,
                    modifier = Modifier.semantics { heading() },
                )
            }
            if (note != null) Text(TitleFit.breakable(note), style = typography.bodyStrong, color = colors.ink)
        }
    }
}

/** 右边留给线的宽度。 */
private val CableSpace = 124.dp

/** 竖着的一根线，插头朝上，线从底边出去。[plugged] 时往上推；[lit] 时灯亮。 */
@Composable
private fun Cable(plugged: Boolean, lit: Boolean, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val push = animateFloatAsState(if (plugged) 1f else 0f, motion.control(), label = "usb-plug")
    val light = controlColorState(if (lit) colors.inkFill else colors.ink.copy(alpha = 0.25f), motion.stateChange(), label = "usb-light")
    val metal = colors.card.copy(alpha = 0.5f)
    Canvas(modifier) {
        val u = 1.dp.toPx()
        val cx = size.width - 71 * u
        val top = (44 - 20 * push.value) * u
        val outline = Stroke(3 * u)
        fun part(y: Float, width: Float, height: Float, radius: Float, color: Color) {
            val at = Offset(cx - width / 2 * u, top + y * u)
            val area = Size(width * u, height * u)
            val corner = CornerRadius(radius * u)
            drawRoundRect(color, at, area, corner)
            drawRoundRect(colors.ink, at, area, corner, style = outline)
        }
        drawLine(colors.ink, Offset(cx, top + 127 * u), Offset(cx, size.height), 10 * u)
        part(y = 98f, width = 26f, height = 30f, radius = 7f, color = metal)
        part(y = 0f, width = 50f, height = 44f, radius = 10f, color = metal)
        part(y = 30f, width = 76f, height = 82f, radius = 18f, color = colors.card)
        drawCircle(light.value, 6 * u, Offset(cx, top + 71 * u))
    }
}

// ── 没接设备 ──

/** 接上什么能做什么。 */
@Composable
private fun DeviceKinds() {
    ReadingCardRow {
        KindTile(R.string.usb_kind_board, R.string.usb_kind_board_note)
        KindTile(R.string.usb_kind_camera, R.string.usb_kind_camera_note)
    }
    KindTile(R.string.usb_kind_other, R.string.usb_kind_other_note)
}

@Composable
private fun KindTile(@StringRes title: Int, @StringRes note: Int) {
    Column(
        Modifier
            .whiteTile()
            .semantics(mergeDescendants = true) { }
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(stringResource(title), style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
        Text(stringResource(note), style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary)
    }
}

// ── 「设备」一栏 ──

/** 速度、最多取多少电、有哪些接口，和进描述符的一行。 */
@Composable
private fun DeviceSummary(state: UsbUiState, device: UsbDeviceSnapshot, onDetails: () -> Unit) {
    val speed = UsbClassify.speed(device, state.details)
    ReadingCardRow {
        ReadingTile(
            label = stringResource(R.string.usb_speed),
            value = speed.rate,
            unit = stringResource(if (speed.gigabit) R.string.usb_unit_gbps else R.string.usb_unit_mbps),
        )
        ReadingTile(
            label = stringResource(R.string.usb_max_power),
            value = UsbClassify.maxPowerMilliAmps(device, state.details)?.toString(),
            unit = stringResource(R.string.usb_unit_ma),
        )
    }
    SettingGroup {
        // 同一个接口的备用设置只列一次
        device.interfaces.distinctBy { it.id }.forEach {
            ValueRow(classLabel(it.interfaceClass), stringResource(R.string.usb_iface_header, it.id))
        }
        LinkRow(stringResource(R.string.usb_details), onClick = onDetails)
    }
    if (state.permissionDenied && !device.hasPermission) {
        NoteBar(stringResource(R.string.usb_note_denied), label = stringResource(R.string.ui_note_caution))
    }
}

/** 「全部描述符」那一层。 */
@Composable
private fun DescriptorPane(state: UsbUiState, device: UsbDeviceSnapshot) {
    DescriptorCard(state, device)
    InterfacesCard(device)
    if (!device.hasPermission) NoteBar(stringResource(R.string.usb_note_auth), label = stringResource(R.string.ui_note_usage))
    NoteBar(stringResource(R.string.usb_note_speed), label = stringResource(R.string.ui_note_reference))
}

// ── 设备列表（接了不止一台时） ──

@Composable
private fun DevicePicker(devices: List<UsbDeviceSnapshot>, selected: String?, onSelect: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val category = Category.DEVICE.color
    ControlCard(
        title = stringResource(R.string.usb_devices_title),
        trailing = { Text(stringResource(R.string.usb_devices_count, devices.size), style = typography.label, color = colors.inkSecondary) },
    ) {
        val fades = rememberRowFades()
        val rowMotion = rememberRowMotion()
        // 插拔时新设备淡入，其余的滑到新位置
        LookaheadScope {
            val lookahead = this.takeIf { rowMotion }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                devices.forEach { d ->
                    // 键是系统的设备名（/dev/bus/usb/…），插拔、重新排列时行跟着设备走
                    key(d.name) {
                        val isSelected = d.name == selected
                        // 选中的底色过渡过去，不是一下跳过去
                        val background by controlColorState(
                            if (isSelected) category.container else colors.track,
                            ToolboxTheme.motion.controlColor(),
                            label = "usb-device",
                        )
                        fades.MotionRow(lookahead) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .pressable(role = Role.RadioButton, onClick = { onSelect(d.name) })
                                    .semantics(mergeDescendants = true) { this.selected = isSelected }
                                    .filled(ToolboxTheme.shapes.row) { background }
                                    .heightIn(min = ToolboxDimens.MinTouchTarget)
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    TitleFit.breakable(UsbClassify.displayName(d) ?: stringResource(R.string.usb_device_unnamed)),
                                    style = typography.segment,
                                    color = colors.ink,
                                )
                                Text(
                                    stringResource(R.string.usb_vid_pid, UsbVersions.hex4(d.vendorId), UsbVersions.hex4(d.productId)),
                                    style = typography.numericCaption,
                                    color = colors.inkSecondary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ── 描述符 ──

@Composable
private fun classLabel(code: Int): String = UsbClass.of(code)?.let { stringResource(it.label) } ?: stringResource(R.string.usb_class_unknown)

@Composable
private fun DescriptorCard(state: UsbUiState, d: UsbDeviceSnapshot) {
    val details = state.details
    val parsed = details?.descriptors
    val deviceDescriptor = parsed?.device
    val missing = stringResource(R.string.value_missing)
    // 授权后才读得到的项：读完了没有就是「—」
    val afterAuth = when {
        details != null -> missing
        d.hasPermission || state.detailsLoading -> stringResource(R.string.usb_desc_loading)
        else -> stringResource(R.string.usb_desc_after_auth)
    }
    val chip = state.chip
    val rows = buildList {
        add(stringResource(R.string.usb_desc_vendor_id) to UsbVersions.hex4(d.vendorId))
        add(stringResource(R.string.usb_desc_product_id) to UsbVersions.hex4(d.productId))
        add(stringResource(R.string.usb_desc_class) to stringResource(R.string.usb_class_value, UsbVersions.hex2(d.deviceClass), classLabel(d.deviceClass)))
        val primary = UsbClassify.primaryClass(d)
        if (primary != d.deviceClass) add(stringResource(R.string.usb_desc_function) to classLabel(primary))
        add(stringResource(R.string.usb_desc_manufacturer) to (d.manufacturer ?: missing))
        add(stringResource(R.string.usb_desc_product) to (d.product ?: missing))
        add(stringResource(R.string.usb_desc_serial) to (details?.serial ?: afterAuth))
        add(
            stringResource(R.string.usb_desc_device_version) to
                (d.version ?: deviceDescriptor?.let { UsbVersions.device(it.deviceVersion) } ?: missing),
        )
        add(stringResource(R.string.usb_desc_usb_version) to (deviceDescriptor?.let { UsbVersions.usb(it.usbVersion) } ?: afterAuth))
        add(
            stringResource(R.string.usb_desc_ep0) to
                (deviceDescriptor?.let { stringResource(R.string.usb_desc_bytes, ep0Bytes(it)) } ?: afterAuth),
        )
        add(stringResource(R.string.usb_desc_interfaces) to d.interfaceCount.toString())
        add(stringResource(R.string.usb_desc_endpoints) to stringResource(R.string.usb_desc_endpoints_value, d.endpointCount))
        add(
            stringResource(R.string.usb_desc_max_power) to
                (UsbClassify.maxPowerMilliAmps(d, details)?.let { stringResource(R.string.usb_desc_max_power_value, it) } ?: missing),
        )
        d.configurations.firstOrNull()?.let { c ->
            val supply = stringResource(if (c.selfPowered) R.string.usb_desc_self_powered else R.string.usb_desc_bus_powered)
            add(stringResource(R.string.usb_desc_power) to if (c.remoteWakeup) stringResource(R.string.usb_desc_remote_wakeup, supply) else supply)
        }
        if (d.configurations.size > 1) add(stringResource(R.string.usb_desc_configs) to d.configurations.size.toString())
        if (chip != null) {
            val label = stringResource(chip.label)
            add(stringResource(R.string.usb_desc_serial_chip) to if (chip.supported) label else stringResource(R.string.usb_desc_chip_unsupported, label))
        }
        parsed?.let { p ->
            add(
                stringResource(R.string.usb_desc_raw) to when {
                    p.truncated -> stringResource(R.string.usb_desc_raw_truncated, p.byteCount)
                    p.skipped > 0 -> stringResource(R.string.usb_desc_raw_skipped, p.byteCount, p.skipped)
                    else -> stringResource(R.string.usb_desc_bytes, p.byteCount)
                },
            )
        }
    }
    ControlCard(title = stringResource(R.string.usb_desc_title)) {
        Column {
            rows.forEach { (label, value) -> DescriptorRow(label, value) }
        }
    }
}

/** 端点 0 的包长：USB 3 设备写的是 2 的幂次（9 → 512）。 */
private fun ep0Bytes(d: DeviceDescriptor): Int =
    if (d.usbVersion >= 0x0300 && d.maxPacketSize0 in 0..15) 1 shl d.maxPacketSize0 else d.maxPacketSize0

/** 一行：左边项目名、右边值，上面一条浅灰分隔线（稿子的样子）。 */
@Composable
private fun DescriptorRow(label: String, value: String) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind { drawLine(colors.background, Offset(0f, 0f), Offset(size.width, 0f), 2.dp.toPx()) }
            .heightIn(min = 34.dp)
            .padding(vertical = 7.dp)
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = typography.label.copy(fontSize = 13.sp), color = colors.inkSecondary)
        Text(
            TitleFit.breakable(value),
            style = typography.numericLabel,
            color = colors.ink,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun InterfacesCard(d: UsbDeviceSnapshot) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.usb_iface_title)) {
        d.interfaces.forEach { i ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind { drawLine(colors.background, Offset(0f, 0f), Offset(size.width, 0f), 2.dp.toPx()) }
                    .padding(top = 8.dp)
                    .semantics(mergeDescendants = true) { },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    if (i.alternateSetting == 0) {
                        stringResource(R.string.usb_iface_header, i.id)
                    } else {
                        stringResource(R.string.usb_iface_header_alt, i.id, i.alternateSetting)
                    },
                    style = typography.segment,
                    color = colors.ink,
                )
                Text(
                    stringResource(
                        R.string.usb_iface_class,
                        classLabel(i.interfaceClass),
                        UsbVersions.hex2(i.interfaceClass),
                        UsbVersions.hex2(i.interfaceSubclass),
                        UsbVersions.hex2(i.interfaceProtocol),
                    ),
                    style = typography.label,
                    color = colors.inkSecondary,
                )
                i.name?.let { Text(TitleFit.breakable(it), style = typography.label, color = colors.inkSecondary) }
                if (i.endpoints.isEmpty()) {
                    Text(stringResource(R.string.usb_iface_no_endpoints), style = typography.label, color = colors.ink)
                }
                i.endpoints.forEach { ep -> Text(endpointText(ep), style = typography.label, color = colors.ink) }
            }
        }
    }
}

@Composable
private fun endpointText(ep: EndpointDescriptor): String {
    val direction = stringResource(if (ep.isIn) R.string.usb_ep_in else R.string.usb_ep_out)
    val type = stringResource(
        when (ep.type) {
            EndpointType.CONTROL -> R.string.usb_ep_control
            EndpointType.ISOCHRONOUS -> R.string.usb_ep_isochronous
            EndpointType.BULK -> R.string.usb_ep_bulk
            EndpointType.INTERRUPT -> R.string.usb_ep_interrupt
        },
    )
    val address = UsbVersions.hex2(ep.address)
    return if (ep.type == EndpointType.INTERRUPT || ep.type == EndpointType.ISOCHRONOUS) {
        stringResource(R.string.usb_ep_line_interval, address, direction, type, ep.packetSize, ep.interval)
    } else {
        stringResource(R.string.usb_ep_line, address, direction, type, ep.packetSize)
    }
}

// ── 串口终端 ──

private val TerminalText =
    TextStyle(fontFamily = JetBrainsMono, fontFeatureSettings = NoLigatures, fontSize = 13.sp, lineHeight = 17.sp)

@Composable
private fun TerminalSection(
    state: UsbUiState,
    terminal: State<TerminalUi>,
    field: TextFieldState,
    onSend: (String) -> Unit,
    onCoding: (LineCoding) -> Unit,
    onMode: (TerminalMode) -> Unit,
    onEnding: (LineEnding) -> Unit,
    onClear: () -> Unit,
    onExpand: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val chip = state.chip ?: return
    if (!chip.supported) {
        ControlCard(title = stringResource(R.string.usb_term_title)) {
            Text(
                stringResource(R.string.usb_term_chip_unsupported, stringResource(chip.label)),
                style = typography.note,
                color = colors.ink,
            )
        }
        return
    }
    val settings = state.settings
    val open = state.serial == SerialStatus.Open
    ControlCard(
        title = stringResource(R.string.usb_term_title),
        trailing = { Text(settings.coding.summary, style = typography.label, color = colors.inkSecondary) },
    ) {
        TerminalScreen(terminal, open, Modifier.height(210.dp))
        TerminalBar(terminal, onClear, TerminalIcons.Expand, stringResource(R.string.usb_term_expand), onExpand)
        TerminalInputArea(state, field, onSend)
    }
    SerialSettingsCard(settings, onCoding, onMode, onEnding)
}

/** 终端画面下面一行：清屏在最左，进出全屏在最右，中间是收发了多少。两个按钮分在两头，不会点错。 */
@Composable
private fun TerminalBar(terminal: State<TerminalUi>, onClear: () -> Unit, icon: ImageVector, iconDescription: String, onIcon: () -> Unit) {
    val colors = ToolboxTheme.colors
    val written by rememberStructure(terminal) { terminal.value.lines.isNotEmpty() }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SmallPillButton(
            text = stringResource(R.string.usb_term_clear),
            onClick = onClear,
            enabled = written,
            containerColor = colors.track,
        )
        TerminalCounters(terminal, Modifier.weight(1f))
        // 可点区域比圆大一圈：往右挪出那一圈，圆和上面的画面右边对齐
        CircleIconButton(
            icon = icon,
            onClick = onIcon,
            contentDescription = iconDescription,
            modifier = Modifier.offset(x = 5.dp),
            containerColor = colors.track,
            size = 38.dp,
            iconSize = 18.dp,
        )
    }
}

/** 收发了多少。数据一直在来时只有这一行字跟着变，一秒最多几次。 */
@Composable
private fun TerminalCounters(terminal: State<TerminalUi>, modifier: Modifier = Modifier) {
    val resources = LocalResources.current
    val text = rememberPacedText {
        resources.getString(R.string.usb_term_counters, UsbFormat.bytes(terminal.value.rxBytes), UsbFormat.bytes(terminal.value.txBytes))
    }
    Text(
        text(),
        style = ToolboxTheme.typography.numericCaption,
        color = ToolboxTheme.colors.inkSecondary,
        modifier = modifier,
    )
}

/** 发送框；没授权、串口出了问题时写一句说明。 */
@Composable
private fun TerminalInputArea(state: UsbUiState, field: TextFieldState, onSend: (String) -> Unit, focus: FocusRequester? = null) {
    val typography = ToolboxTheme.typography
    val colors = ToolboxTheme.colors
    if (state.device?.hasPermission == true) {
        SendRow(state.settings, open = state.serial == SerialStatus.Open, field = field, onSend = onSend, focus = focus)
    } else {
        Text(stringResource(R.string.usb_term_need_auth), style = typography.note, color = colors.ink)
    }
    serialProblem(state.serial)?.let { Text(it, style = typography.note, color = colors.ink) }
}

/**
 * 竖屏铺满的终端：画面占满剩下的高度，发送框在最下面。按返回或缩小图标退出。
 * 键盘弹出时发送框贴着键盘，清屏那一行收起来，高度让给画面；收起键盘再出现。
 *
 * @param cover 淡入淡出到哪了，页面要看它有没有完全盖住（[rememberUncovered]）。
 */
@Composable
private fun FullTerminal(
    cover: MutableTransitionState<Boolean>,
    state: UsbUiState,
    terminal: State<TerminalUi>,
    field: TextFieldState,
    onSend: (String) -> Unit,
    onClear: () -> Unit,
    onExit: () -> Unit,
    keyboardUp: Boolean = rememberKeyboardUp(),
) {
    BackHandler(enabled = cover.targetState, onBack = onExit)
    val motion = ToolboxTheme.motion
    AnimatedVisibility(visibleState = cover, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
        // 正在打字时进全屏：光标跟过来，键盘不收
        val focus = remember { FocusRequester() }
        val typing = remember { keyboardUp }
        LaunchedEffect(Unit) { if (typing) focus.requestFocus() }
        Column(
            modifier = Modifier
                .fillMaxSize()
                // 吃掉落在空白处的点击和拖动，不碰到后面的页面
                .pointerInput(Unit) {}
                .background(ToolboxTheme.colors.background)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(12.dp),
        ) {
            TerminalScreen(terminal, open = state.serial == SerialStatus.Open, modifier = Modifier.weight(1f))
            Spacer(Modifier.height(8.dp))
            AnimatedVisibility(visible = !keyboardUp, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                Box(Modifier.padding(bottom = 8.dp)) {
                    TerminalBar(terminal, onClear, TerminalIcons.Shrink, stringResource(R.string.usb_term_shrink), onExit)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TerminalInputArea(state, field, onSend, focus)
            }
        }
    }
}

/** 键盘是不是弹着（正在弹出、收起也算）。只在有和没有之间变化时重组。 */
@Composable
private fun rememberKeyboardUp(): Boolean {
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    return remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }.value
}

internal object TerminalIcons {
    /** 两个角往外的箭头。 */
    val Expand: ImageVector by lazy {
        icon("TerminalExpand") {
            stroke(2.4f) {
                moveTo(14f, 4f); lineTo(20f, 4f); lineTo(20f, 10f)
                moveTo(20f, 4f); lineTo(13.6f, 10.4f)
                moveTo(10f, 20f); lineTo(4f, 20f); lineTo(4f, 14f)
                moveTo(4f, 20f); lineTo(10.4f, 13.6f)
            }
        }
    }

    /** 两个箭头往中间收。 */
    val Shrink: ImageVector by lazy {
        icon("TerminalShrink") {
            stroke(2.4f) {
                moveTo(13.6f, 4.4f); lineTo(13.6f, 10.4f); lineTo(19.6f, 10.4f)
                moveTo(20f, 4f); lineTo(13.6f, 10.4f)
                moveTo(4.4f, 13.6f); lineTo(10.4f, 13.6f); lineTo(10.4f, 19.6f)
                moveTo(4f, 20f); lineTo(10.4f, 13.6f)
            }
        }
    }
}

@Composable
private fun serialProblem(status: SerialStatus): String? = when (status) {
    is SerialStatus.Failed -> stringResource(
        when (status.reason) {
            CdcAcmPort.Failure.NO_LAYOUT -> R.string.usb_term_failed_layout
            CdcAcmPort.Failure.OPEN -> R.string.usb_term_failed_open
            CdcAcmPort.Failure.CLAIM -> R.string.usb_term_failed_claim
            CdcAcmPort.Failure.LINE_CODING -> R.string.usb_term_failed_coding
        },
    )
    SerialStatus.Lost -> stringResource(R.string.usb_term_lost)
    else -> null
}

/**
 * 深色的终端画面：最新的一行贴着底边，往上翻能看之前的（最多 500 行）。
 * 停在最底下时跟着新来的行走，翻上去就停住，翻回最底下再接着跟（[TailFollow]）。
 * 翻到头就停住，不带着外面的页面滑；一屏装得下、没什么可翻时照常滑页面。
 *
 * 收到的行比画面宽时字号整体缩小，表格和字符画不会因为折行错位；看不清就双指放大，放大以后左右拖。
 */
@Composable
private fun TerminalScreen(terminal: State<TerminalUi>, open: Boolean, modifier: Modifier = Modifier) {
    // 点一次「清屏」换一份新的：以前翻到哪里不算了，从最底下看起
    val cleared by rememberStructure(terminal) { terminal.value.cleared }
    val list = key(cleared) { rememberLazyListState() }
    val across = rememberScrollState()
    val tail = remember(list) { TailFollow() }
    val stopAtEnds = remember(list) { StopAtEnds { list.canScrollForward || list.canScrollBackward } }
    val colors = ToolboxTheme.colors
    val txColor = Category.POSITION.color.container
    var zoom by remember { mutableFloatStateOf(1f) }
    // 放大时手指中间的那个字留在原处
    var acrossTarget by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(zoom) { across.scrollTo(acrossTarget.roundToInt()) }
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.inkFill, SmoothCornerShape(18.dp))
            .pinchZoom { change, centroid ->
                val next = (zoom * change).coerceIn(1f, MAX_ZOOM)
                acrossTarget = ((across.value + centroid.x) * next / zoom - centroid.x).coerceAtLeast(0f)
                zoom = next
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        val lines = terminal.value.lines
        if (lines.isEmpty()) {
            Text(
                stringResource(if (open) R.string.usb_term_empty else R.string.usb_term_closed),
                style = TerminalText,
                color = colors.onViewfinder,
                modifier = Modifier.align(Alignment.BottomStart),
            )
        } else {
            val pages = remember(list) { TerminalLayout() }
            // 新数据通常只换首尾两组。先按当前滚动位置分组，接收宽度沿用未变组的结果。
            val updated = remember(list, lines) {
                pages.shown.next(lines, pinned = list.firstVisibleItemIndex == 0)
            }
            val fitted = rememberFittedText(updated.longest, constraints.maxWidth)
            val style = remember(fitted, zoom) { if (zoom == 1f) fitted else fitted.scaledBy(zoom) }
            val row = with(LocalDensity.current) { style.lineHeight.toPx() }
            val geometry = remember(style, constraints.maxWidth, LocalDensity.current) { Any() }
            val blocks = remember(list, lines, geometry) {
                if (pages.geometry == null || pages.geometry === geometry) return@remember updated
                // 可用宽度、字号或缩放变了，按上一遍实际排版的行高重找锚点。
                val index = list.firstVisibleItemIndex
                val anchor = if (index > 0) {
                    pages.shown.position(index, list.firstVisibleItemScrollOffset).anchor
                } else null
                pages.shown.next(lines, pinned = index == 0, anchor = anchor)
            }
            // 列表按行认位置：底下多出几行，它停在原来那一行上，新的落到底边下面。要跟时赶在排版之前改停到最底下，
            // 和新行同一帧到位，不用动画去追
            SideEffect {
                val index = list.firstVisibleItemIndex
                val offset = list.firstVisibleItemScrollOffset
                val position = pages.shown.position(index, offset)
                pages.shown = blocks
                val follow = tail.shouldFollow(
                    first = lines.first().id,
                    last = lines.last().id,
                    below = position.below,
                    cut = position.cut,
                    row = row,
                    scrolling = list.isScrollInProgress,
                    backToEnd = list.lastScrolledBackward,
                    now = SystemClock.uptimeMillis(),
                )
                // 正好停在最底下的自己会跟（下面那条线），不去动它：一动，页面带着这里滑的惯性就断了
                if (follow && (index > 0 || offset > 0)) {
                    list.requestScrollToItem(0)
                } else if (pages.geometry !== geometry && position.anchor != null && position.cut != offset) {
                    val target = blocks.reversed.indexOfFirst { it.lines.last().id == position.anchor }
                    if (target >= 0) list.requestScrollToItem(target + 1, position.cut)
                }
                pages.geometry = geometry
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(stopAtEnds)
                    .horizontalScroll(across)
                    .width(maxWidth * zoom),
                state = list,
                reverseLayout = true,
            ) {
                // 最底下垫一条看不见的线：停在底下时列表认的是它，新行插在它上面，画面自然跟着走
                item(key = "end") { Spacer(Modifier.height(1.dp)) }
                items(blocks.reversed, key = { it.key }) { group ->
                    TerminalGroup(group, style, txColor)
                }
            }
        }
    }
}

/** 每个文本仍由自己的 Text 以原约束度量和绘制。只把它们作为一个列表项按原高度排在一起。 */
@Composable
private fun TerminalGroup(group: TerminalBlocks.Group, style: TextStyle, txColor: Color) {
    val colors = ToolboxTheme.colors
    Layout(content = {
        for (line in group.lines) {
            key(line.id) {
                TerminalRow(
                    line = line,
                    style = style,
                    color = when (line.kind) {
                        LineKind.RX -> colors.track
                        LineKind.TX -> txColor
                        LineKind.INFO -> colors.onViewfinder
                    },
                )
            }
        }
    }) { measurables, constraints ->
        var width = 0
        var height = 0
        val rows = measurables.mapIndexed { index, measurable ->
            val row = measurable.measure(constraints)
            if (!isLookingAhead) group.heights[index] = row.height
            width = maxOf(width, row.width)
            height += row.height
            row
        }
        layout(width, height) {
            var y = 0
            for (row in rows) {
                row.placeRelative(0, y)
                y += row.height
            }
        }
    }
}

/** 滚动时没变的行可以跳过。没有 ANSI 颜色时不创建带标注的字符串，事件文案仍跟随语言设置。 */
@Composable
private fun TerminalRow(line: TerminalLine, style: TextStyle, color: Color) {
    if (line.spans.isEmpty()) {
        Text(text = lineText(line), style = style, color = color)
    } else {
        Text(text = coloredText(line), style = style, color = color)
    }
}

/** 终端最多放大几倍。 */
private const val MAX_ZOOM = 3f

/** 放得下 [longest] 列的字号，不比原来的大。按真实宽度量，量出来超一点就再缩一点。 */
@Composable
private fun rememberFittedText(longest: Int, widthPx: Int): TextStyle {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    fun measured(columns: Int, style: TextStyle) =
        measurer.measure("0".repeat(columns), style, softWrap = false, density = density).size.width
    val base = remember(widthPx, density) { widthPx * MEASURE_COLUMNS / measured(MEASURE_COLUMNS, TerminalText) }
    val columns = TerminalFit.columns(longest, base)
    return remember(columns, widthPx, density) {
        val scale = if (columns <= base) 1f else TerminalFit.scale { measured(columns, TerminalText.scaledBy(it)) <= widthPx }
        TerminalText.scaledBy(scale)
    }
}

private const val MEASURE_COLUMNS = 80

private fun TextStyle.scaledBy(factor: Float): TextStyle = copy(fontSize = fontSize * factor, lineHeight = lineHeight * factor)

/** 双指捏合。只在有两根手指时吃掉事件，单指照常滚动。 */
private fun Modifier.pinchZoom(onZoom: (change: Float, centroid: Offset) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) {
                val change = event.calculateZoom()
                if (change != 1f) onZoom(change, event.calculateCentroid())
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}

/** 带颜色的一行。颜色和底色太接近时提亮。 */
@Composable
private fun coloredText(line: TerminalLine): AnnotatedString {
    val text = lineText(line)
    val ground = ToolboxTheme.colors.inkFill.toArgb() and 0xFFFFFF
    return remember(line, text, ground) {
        AnnotatedString(
            text,
            line.spans.map { AnnotatedString.Range(SpanStyle(color = Color(AnsiColors.readable(it.rgb, ground) or OPAQUE)), it.start, it.end) },
        )
    }
}

private const val OPAQUE = 0xFF shl 24

/** [scrollable] 时吃掉列表滑到头以后剩下的滑动和惯性，不交给外面。 */
private class StopAtEnds(private val scrollable: () -> Boolean) : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (scrollable()) available else Offset.Zero

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        if (scrollable()) available else Velocity.Zero
}

@Composable
private fun lineText(line: TerminalLine): String = when (line.event) {
    null -> line.text
    TerminalEvent.OPENED -> stringResource(R.string.usb_term_event_opened, line.text)
    TerminalEvent.CLOSED -> stringResource(R.string.usb_term_event_closed)
    TerminalEvent.BACKGROUND -> stringResource(R.string.usb_term_event_background)
    TerminalEvent.LOST -> stringResource(R.string.usb_term_event_lost)
    TerminalEvent.CODING_CHANGED -> stringResource(R.string.usb_term_event_coding, line.text)
    TerminalEvent.CODING_REJECTED -> stringResource(R.string.usb_term_event_coding_rejected, line.text)
    TerminalEvent.WRITE_FAILED -> stringResource(R.string.usb_term_event_write_failed)
}

/** 输入框 + 「发送」。十六进制写错时下面说怎么写，按钮不可用；发出去以后清空。 */
@Composable
private fun SendRow(
    settings: SerialSettings,
    open: Boolean,
    field: TextFieldState,
    onSend: (String) -> Unit,
    focus: FocusRequester? = null,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val text = field.text.toString()
    val hex = settings.mode == TerminalMode.HEX
    val valid = remember(hex, text) { hex && TerminalInput.validHex(text) }
    val hexInvalid = hex && !valid && text.isNotBlank()
    val canSend = open && if (hex) valid else text.isNotEmpty() || settings.ending != LineEnding.NONE
    val description = stringResource(R.string.usb_term_input_description)
    val send = {
        if (canSend) {
            onSend(text)
            field.clearText()
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 44.dp)
                .border(2.dp, colors.track, SmoothCornerShape(14.dp)),
            contentAlignment = Alignment.CenterStart,
        ) {
            val inset = Modifier.padding(start = 12.dp, end = PasteClearWidth, top = 11.dp, bottom = 11.dp)
            if (field.text.isEmpty()) {
                Text(
                    stringResource(if (hex) R.string.usb_term_input_hex else R.string.usb_term_input_text),
                    style = TerminalText.copy(fontSize = 14.sp),
                    color = colors.inkSecondary,
                    modifier = inset,
                )
            }
            BasicTextField(
                state = field,
                textStyle = TerminalText.copy(fontSize = 14.sp, color = colors.ink),
                lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(colors.ink),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Send),
                onKeyboardAction = { send() },
                modifier = Modifier
                    .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
                    .fillMaxWidth()
                    .then(inset)
                    .semantics { contentDescription = description },
            )
            PasteClearButton(field, Modifier.align(Alignment.CenterEnd), height = 44.dp, singleLine = true)
        }
        SendButton(enabled = canSend, onClick = send)
    }
    if (hexInvalid) Text(stringResource(R.string.usb_term_hex_invalid), style = typography.label, color = colors.ink)
}

/** 「发送」：深色胶囊，44 高（可点区域 48）。 */
@Composable
private fun SendButton(enabled: Boolean, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    Box(
        modifier = Modifier
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .pressable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.usb_term_send),
            style = ToolboxTheme.typography.pillButton.copy(fontSize = 14.sp, fontWeight = FontWeight.ExtraBold),
            color = if (enabled) colors.onInk else colors.inkSecondary,
            modifier = Modifier
                .background(if (enabled) colors.inkFill else colors.track, ToolboxTheme.shapes.pill)
                .heightIn(min = 44.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun SerialSettingsCard(
    settings: SerialSettings,
    onCoding: (LineCoding) -> Unit,
    onMode: (TerminalMode) -> Unit,
    onEnding: (LineEnding) -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val coding = settings.coding
    ControlCard(title = stringResource(R.string.usb_term_settings)) {
        Text(stringResource(R.string.usb_term_baud), style = typography.label, color = colors.inkSecondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LineCoding.BAUD_RATES.forEach { baud ->
                ChoiceChip(baud.toString(), selected = baud == coding.baudRate, onClick = { onCoding(coding.copy(baudRate = baud)) })
            }
        }
        Text(stringResource(R.string.usb_term_frame), style = typography.label, color = colors.inkSecondary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LineCoding.FRAMES.forEach { frame ->
                val selected = frame.dataBits == coding.dataBits && frame.parity == coding.parity && frame.stopBits == coding.stopBits
                ChoiceChip(frame.frameLabel, selected = selected, onClick = { onCoding(frame.copy(baudRate = coding.baudRate)) })
            }
        }
        Text(stringResource(R.string.usb_term_mode), style = typography.label, color = colors.inkSecondary)
        OptionGroup(
            labels = listOf(stringResource(R.string.usb_term_mode_text), stringResource(R.string.usb_term_mode_hex)),
            selectedIndex = settings.mode.ordinal,
            onSelect = { onMode(TerminalMode.entries[it]) },
        )
        if (settings.mode == TerminalMode.TEXT) {
            Text(stringResource(R.string.usb_term_ending), style = typography.label, color = colors.inkSecondary)
            ScrollingOptionGroup(
                labels = listOf(
                    stringResource(R.string.usb_term_ending_none),
                    stringResource(R.string.usb_term_ending_cr),
                    stringResource(R.string.usb_term_ending_lf),
                    stringResource(R.string.usb_term_ending_crlf),
                ),
                selectedIndex = settings.ending.ordinal,
                onSelect = { onEnding(LineEnding.entries[it]) },
            )
        }
    }
}

/** 单选小胶囊（波特率、帧格式）：选中深底白字，没选中浅灰底。可点区域 48 高。 */
@Composable
private fun ChoiceChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    Box(
        modifier = Modifier
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .pressable(role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = ToolboxTheme.typography.pillButton,
            color = if (selected) colors.onInk else colors.ink,
            modifier = Modifier
                .background(if (selected) colors.inkFill else colors.track, ToolboxTheme.shapes.pill)
                .heightIn(min = 38.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

// ── UVC 摄像头 ──

@Composable
private fun CameraSection(
    state: UsbUiState,
    status: PreviewStatus,
    permission: PermissionUiState,
    onSelectCamera: (String) -> Unit,
    onPermission: () -> Unit,
    onRetry: () -> Unit,
    preview: @Composable (ExternalCameraInfo, Modifier) -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val camera = state.camera
    if (camera != null && !permission.isReady) {
        PermissionPrompt(
            state = permission,
            rationale = stringResource(R.string.usb_camera_rationale),
            onAction = onPermission,
            containerColor = Category.DEVICE.color.container,
        )
    }
    ControlCard(title = stringResource(R.string.usb_camera_title)) {
        if (camera == null) {
            Text(stringResource(R.string.usb_camera_none), style = typography.note, color = colors.ink)
            return@ControlCard
        }
        if (state.cameras.size > 1) {
            OptionGroup(
                labels = state.cameras.map { stringResource(R.string.usb_camera_name, it.id) },
                selectedIndex = state.cameras.indexOf(camera),
                onSelect = { onSelectCamera(state.cameras[it].id) },
            )
        }
        if (permission.isReady) {
            val description = stringResource(
                when {
                    !state.previewOn -> R.string.usb_camera_label_off
                    status == PreviewStatus.Streaming -> R.string.usb_camera_label_live
                    else -> R.string.usb_camera_label_opening
                },
            )
            // 画面上只在关着预览时写一句；打开中、有画面时不写字，读屏照样念状态
            CameraViewfinder(
                height = 220.dp,
                label = description.takeIf { !state.previewOn },
                contentDescription = description,
                outside = colors.card,
            ) {
                preview(camera, Modifier.matchParentSize())
                if (status != PreviewStatus.Streaming) CameraViewfinderPlaceholder(Modifier.matchParentSize())
            }
        }
        camera.preview?.let { size ->
            Text(
                if (camera.previewFps != null) {
                    stringResource(R.string.usb_camera_mode, size.width, size.height, camera.previewFps)
                } else {
                    stringResource(R.string.usb_camera_mode_no_fps, size.width, size.height)
                },
                style = typography.numericLabel.copy(fontSize = 13.sp),
                color = colors.inkSecondary,
            )
        }
        if (status is PreviewStatus.Failed && state.previewOn) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(
                        when (status.reason) {
                            PreviewFailure.IN_USE -> R.string.usb_camera_failed_in_use
                            PreviewFailure.DISABLED -> R.string.usb_camera_failed_disabled
                            PreviewFailure.DISCONNECTED -> R.string.usb_camera_failed_disconnected
                            PreviewFailure.ERROR -> R.string.usb_camera_failed_error
                        },
                    ),
                    style = typography.note,
                    color = colors.ink,
                    modifier = Modifier.weight(1f),
                )
                SmallPillButton(stringResource(R.string.usb_camera_retry), onClick = onRetry, containerColor = colors.track)
            }
        }
        Text(stringResource(R.string.usb_camera_format_note), style = typography.note, color = colors.inkSecondary)
    }
}

// ── 预览 ──

private val previewSerial = UsbDeviceSnapshot(
    name = "/dev/bus/usb/001/002",
    vendorId = 0x2E8A,
    productId = 0x000A,
    deviceClass = 0xEF,
    deviceSubclass = 0x02,
    deviceProtocol = 0x01,
    manufacturer = "Raspberry Pi",
    product = "Pico",
    version = "1.00",
    configurations = listOf(UsbConfigInfo(1, 250, selfPowered = false, remoteWakeup = true, interfaceCount = 2)),
    interfaces = listOf(
        UsbInterfaceInfo(0, 0, 0x02, 0x02, 0x00, "Board CDC", listOf(EndpointDescriptor(0x81, 0x03, 8, 16))),
        UsbInterfaceInfo(
            1, 0, 0x0A, 0x00, 0x00, null,
            listOf(EndpointDescriptor(0x02, 0x02, 64, 0), EndpointDescriptor(0x82, 0x02, 64, 0)),
        ),
    ),
    hasPermission = true,
)

private val previewCh340 = UsbDeviceSnapshot(
    name = "/dev/bus/usb/001/003",
    vendorId = 0x1A86,
    productId = 0x7523,
    deviceClass = 0xFF,
    deviceSubclass = 0,
    deviceProtocol = 0,
    product = "USB Serial",
    configurations = listOf(UsbConfigInfo(1, 98, selfPowered = false, remoteWakeup = false, interfaceCount = 1)),
    interfaces = listOf(
        UsbInterfaceInfo(
            0, 0, 0xFF, 0x01, 0x02, null,
            listOf(EndpointDescriptor(0x82, 0x02, 32, 0), EndpointDescriptor(0x02, 0x02, 32, 0), EndpointDescriptor(0x81, 0x03, 8, 1)),
        ),
    ),
)

private val previewLines = listOf(
    TerminalLine(0, LineKind.INFO, "115200 · 8N1", TerminalEvent.OPENED),
    TerminalLine(1, LineKind.TX, "> AT␍␊"),
    TerminalLine(2, LineKind.RX, "OK"),
    TerminalLine(3, LineKind.RX, "T=23.41 H=48"),
    TerminalLine(4, LineKind.RX, "T=23.44 H=49"),
)

@Composable
private fun UsbPreviewFrame(
    state: UsbUiState,
    terminal: TerminalUi = TerminalUi(),
    permission: PermissionStatus = PermissionStatus.Granted,
) {
    ToolboxTheme(reducedMotion = true) {
        UsbScreen(
            state = state,
            terminal = rememberUpdatedState(terminal),
            previewStatus = PreviewStatus.Idle,
            cameraPermission = PermissionUiState(AppPermission.CAMERA, permission),
            onBack = {},
            onSelectDevice = {},
            onTab = {},
            onPrimary = {},
            onSend = {},
            onCoding = {},
            onMode = {},
            onEnding = {},
            onClear = {},
            onSelectCamera = {},
            onCameraPermission = {},
            onRetryPreview = {},
        )
    }
}

private val previewWebcam = previewCh340.copy(
    name = "/dev/bus/usb/001/005",
    vendorId = 0x1B3F,
    productId = 0x2247,
    deviceClass = 0xEF,
    product = "USB Camera",
    configurations = listOf(UsbConfigInfo(1, 500, selfPowered = false, remoteWakeup = false, interfaceCount = 2)),
    interfaces = listOf(
        UsbInterfaceInfo(0, 0, 0x0E, 0x01, 0x00, null, listOf(EndpointDescriptor(0x83, 0x03, 16, 6))),
        UsbInterfaceInfo(1, 0, 0x0E, 0x02, 0x00, null),
        UsbInterfaceInfo(1, 1, 0x0E, 0x02, 0x00, null, listOf(EndpointDescriptor(0x81, 0x05, 0x1400, 1))),
    ),
    hasPermission = true,
)

private fun previewState(vararg devices: UsbDeviceSnapshot, tab: UsbTab = UsbTab.DESCRIPTORS) =
    UsbUiState(loaded = true, devices = devices.toList(), selected = devices.first().name, tab = tab)

@Preview(name = "USB · 设备", widthDp = 373, heightDp = 812)
@Composable
private fun UsbDevicePreview() = UsbPreviewFrame(previewState(previewSerial))

@Preview(name = "USB · 两台 · 没授权", widthDp = 390, heightDp = 1000)
@Composable
private fun UsbTwoDevicesPreview() = UsbPreviewFrame(previewState(previewCh340, previewSerial).copy(permissionDenied = true))

@Preview(name = "USB · 设备（窄屏大字）", widthDp = 360, heightDp = 1000, fontScale = 1.3f)
@Composable
private fun UsbNarrowPreview() = UsbPreviewFrame(previewState(previewCh340.copy(product = "USB Single Serial", manufacturer = "QinHeng Electronics")))

@Preview(name = "USB · 串口", widthDp = 390, heightDp = 1200)
@Composable
private fun UsbTerminalPreview() = UsbPreviewFrame(
    previewState(previewSerial, tab = UsbTab.TERMINAL).copy(serial = SerialStatus.Open),
    TerminalUi(previewLines, rxBytes = 1_286, txBytes = 4),
)

/** 三栏的宽表格，带颜色代码：从收到的字节一路走到画面。 */
private val previewWideLines = TerminalBuffer().apply {
    info(TerminalEvent.OPENED, "115200 · 8N1")
    val names = listOf("adc", "battery", "clock", "display", "flash", "gpio", "heap", "i2c", "led", "log", "motor", "net", "power", "pwm", "reset", "rtc", "spi", "version")
    val table = names.chunked(3).joinToString("\r\n") { row -> row.joinToString("") { it.padEnd(28) } }
    val text = "\u001B[38;2;255;130;0mSensor board 2.1\u001B[0m\r\nType `help` to list commands\r\n\r\n>: help\r\n" +
        "Commands:\r\n\u001B[96m$table\u001B[0m\r\n\r\n\u001B[31mERR\u001B[0m sensor 3 timeout\r\n\u001B[32mOK\u001B[0m\r\n>: "
    receive(text.toByteArray(), TerminalMode.TEXT)
}.snapshot()

private val previewLongLines = List(60) { i ->
    TerminalLine(i.toLong(), if (i % 7 == 3) LineKind.TX else LineKind.RX, if (i % 7 == 3) "> READ␍␊" else "T=23.${10 + i} H=${40 + i % 20}")
}

@Composable
private fun FullTerminalFrame(keyboardUp: Boolean, lines: List<TerminalLine> = previewLongLines) {
    ToolboxTheme(reducedMotion = true) {
        FullTerminal(
            cover = remember { MutableTransitionState(true) },
            state = previewState(previewSerial, tab = UsbTab.TERMINAL).copy(serial = SerialStatus.Open),
            terminal = rememberUpdatedState(TerminalUi(lines, rxBytes = 12_860, txBytes = 48)),
            field = rememberTextFieldState(if (keyboardUp) "READ" else ""),
            onSend = {},
            onClear = {},
            onExit = {},
            keyboardUp = keyboardUp,
        )
    }
}

@Preview(name = "USB · 串口 · 全屏", widthDp = 373, heightDp = 812)
@Composable
private fun UsbFullTerminalPreview() = FullTerminalFrame(keyboardUp = false)

@Preview(name = "USB · 串口 · 全屏 · 宽表格", widthDp = 373, heightDp = 812)
@Composable
private fun UsbFullTerminalWidePreview() = FullTerminalFrame(keyboardUp = false, lines = previewWideLines)

@Preview(name = "USB · 串口 · 宽表格", widthDp = 373, heightDp = 812)
@Composable
private fun UsbTerminalWidePreview() = UsbPreviewFrame(
    previewState(previewSerial, tab = UsbTab.TERMINAL).copy(serial = SerialStatus.Open),
    TerminalUi(previewWideLines, rxBytes = 1_286, txBytes = 4),
)

// 高度是去掉键盘以后剩下的
@Preview(name = "USB · 串口 · 全屏 · 键盘弹着", widthDp = 373, heightDp = 500)
@Composable
private fun UsbFullTerminalTypingPreview() = FullTerminalFrame(keyboardUp = true)

@Preview(name = "USB · 串口 · 全屏 · 窄屏大字", widthDp = 360, heightDp = 780, fontScale = 1.3f)
@Composable
private fun UsbFullTerminalNarrowPreview() = FullTerminalFrame(keyboardUp = false)

@Preview(name = "USB · 不支持的串口芯片", widthDp = 390, heightDp = 844)
@Composable
private fun UsbCh340Preview() = UsbPreviewFrame(previewState(previewCh340.copy(hasPermission = true), tab = UsbTab.TERMINAL))

@Preview(name = "USB · 摄像头 · 系统没有接成相机", widthDp = 390, heightDp = 844)
@Composable
private fun UsbCameraNonePreview() = UsbPreviewFrame(previewState(previewWebcam, tab = UsbTab.CAMERA))

@Preview(name = "USB · 摄像头 · 相机没授权", widthDp = 390, heightDp = 1000)
@Composable
private fun UsbCameraPermissionPreview() = UsbPreviewFrame(
    previewState(previewWebcam, tab = UsbTab.CAMERA)
        .copy(cameras = listOf(ExternalCameraInfo("5", listOf(PixelSize(1280, 720)), PixelSize(1280, 720), 30))),
    permission = PermissionStatus.NotRequested,
)

@Preview(name = "USB · 没有设备", widthDp = 373, heightDp = 812)
@Composable
private fun UsbEmptyPreview() = UsbPreviewFrame(UsbUiState(loaded = true))

@Preview(name = "USB · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun UsbUnsupportedPreview() = UsbPreviewFrame(UsbUiState(hostSupported = false, loaded = true))

@Preview(name = "USB · 全部描述符", widthDp = 390, heightDp = 1300)
@Composable
private fun UsbDescriptorsPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(
            Modifier
                .background(ToolboxTheme.colors.background)
                .padding(ToolboxDimens.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact),
        ) {
            DescriptorPane(previewState(previewSerial).copy(details = UsbDetails(serial = "E6614C311B4A2F21")), previewSerial)
        }
    }
}
