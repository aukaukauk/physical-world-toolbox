package dev.toolbox.feature.inputtest

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.input.ExternalInputTap
import dev.toolbox.core.measure.DigitPace
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.DeviceGlyph
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.LinkRow
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SettingGroup
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.TickMark
import dev.toolbox.ui.components.TickState
import dev.toolbox.ui.components.TitleFit
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ValueRow
import dev.toolbox.ui.components.deviceGlyph
import dev.toolbox.ui.components.filled
import dev.toolbox.ui.components.liveDraw
import dev.toolbox.ui.components.liveDrawWithCache
import dev.toolbox.ui.components.pressScale
import dev.toolbox.ui.components.rememberLiveReading
import dev.toolbox.ui.components.rememberPacedText
import dev.toolbox.ui.components.rememberPhrase
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.haptics.rememberSelectionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.headingLineBreak
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled

/**
 * 手柄与键盘入口。签名固定，导航图直接调用。
 *
 * 事件从 [ExternalInputTap] 来（Activity 级的转发），只在这一页处于前台、转场走完、没在离开时挂上；
 * 摘下时清掉「按着」的状态（松开事件可能丢）。设备列表在进入页面、回到前台、系统报设备增减时重列。
 */
@Composable
fun InputTestRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    // 第一帧就是真实的设备列表，已经接着手柄时不会先闪一下「等待设备」
    val vm = appViewModel { InputTestViewModel(InputDevices.list(appContext)) }
    // 推着摇杆时读数每帧都变：只把 State 传下去，写数字、画图的地方自己读
    val state = vm.state.collectAsStateWhenSettled()

    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val settled by rememberPageSettled()
    val leaving by rememberPageLeaving()

    LaunchedEffect(resumed) {
        if (resumed) vm.onDevices(InputDevices.list(appContext))
    }
    DisposableEffect(appContext) {
        val manager = appContext.getSystemService(InputManager::class.java)
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) = vm.onDevices(InputDevices.list(appContext))
            override fun onInputDeviceRemoved(deviceId: Int) = vm.onDevices(InputDevices.list(appContext))
            override fun onInputDeviceChanged(deviceId: Int) = vm.onDevices(InputDevices.list(appContext))
        }
        manager?.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
        onDispose { manager?.unregisterInputDeviceListener(listener) }
    }

    val listening = resumed && settled && !leaving
    DisposableEffect(listening) {
        if (!listening) return@DisposableEffect onDispose { }
        val listener = InputTapListener(appContext, vm)
        ExternalInputTap.attach(listener)
        vm.setListening(true)
        onDispose {
            ExternalInputTap.detach(listener)
            vm.setListening(false)
        }
    }

    InputTestScreen(
        state = state,
        actions = InputTestActions(
            onBack = nav::back,
            onOpenBluetooth = { openBluetoothSettings(context) },
            onSelect = vm::select,
            onClearTrail = vm::clearTrails,
            onToggleRest = vm::toggleRest,
            onVibrate = { state.value.selectedId?.let(InputDevices::vibrate) },
            onClearKeys = vm::clearKeys,
        ),
    )
}

private fun openBluetoothSettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}

/** 页面的全部回调。 */
class InputTestActions(
    val onBack: () -> Unit = {},
    val onOpenBluetooth: () -> Unit = {},
    val onSelect: (Int) -> Unit = {},
    val onClearTrail: () -> Unit = {},
    val onToggleRest: () -> Unit = {},
    val onVibrate: () -> Unit = {},
    val onClearKeys: () -> Unit = {},
)

/** 页面现在是哪一种样子。 */
private enum class InputSlot { WAITING, GAMEPAD, KEYBOARD }

private val InputTestUiState.slot: InputSlot
    get() = when {
        selected == null -> InputSlot.WAITING
        pad != null -> InputSlot.GAMEPAD
        else -> InputSlot.KEYBOARD
    }

/**
 * [source] 里属于这一块的读数。不再属于它以后（设备断开、换成键盘）停在最后一次：退场的那一份还要画一会儿。
 */
@Composable
private fun rememberHeld(source: State<InputTestUiState>, mine: (InputTestUiState) -> Boolean): State<InputTestUiState> =
    remember(source) {
        var last = Snapshot.withoutReadObservation { source.value }
        derivedStateOf {
            val now = source.value
            if (mine(now)) last = now
            last
        }
    }

/**
 * 手柄与键盘页面（无状态）。读数区是设备名和一张会跟着动的图，下面几格读数；
 * 轨迹、圆度、扳机行程、全部轴和按键在点开的下一层。
 *
 * @param state 推着摇杆时每帧都变，写数字、画图的地方才读；页面本身只看是哪种设备、按了哪些键。
 */
@Composable
fun InputTestScreen(
    state: State<InputTestUiState>,
    actions: InputTestActions,
    modifier: Modifier = Modifier,
    initialDetails: Boolean = false,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf(initialDetails) }
    val category = Category.DEVICE.color
    val motion = ToolboxTheme.motion
    val slot by rememberStructure(state) { state.value.slot }
    val connected = slot != InputSlot.WAITING
    // 看详细数据的时候设备断开：退回上一层，再连上也不自动进去
    LaunchedEffect(connected) { if (!connected) details = false }
    val deeper = details && connected
    val lastConnected = rememberHeld(state) { it.selected != null }
    BackHandler(enabled = deeper) { details = false }
    ToolScaffold(
        title = stringResource(if (deeper) detailsTitle(slot) else R.string.tool_input_test),
        onBack = { if (deeper) details = false else actions.onBack() },
        backContentDescription = stringResource(if (deeper) R.string.inputtest_details_back else R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.inputtest_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        depth = if (deeper) 1 else 0,
        bottomBar = { BottomBar(slot, state, actions) },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.inputtest_info_title),
                closeContentDescription = stringResource(R.string.inputtest_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.inputtest_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.inputtest_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.inputtest_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.inputtest_info_failure)),
                ),
            )
        },
    ) {
        AnimatedContent(targetState = deeper, transitionSpec = { motion.pageSwap() }, label = "inputtest-depth") { inDetails ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                if (inDetails) {
                    SlotContent(lastConnected) { shown, held ->
                        if (shown == InputSlot.KEYBOARD) KeyboardDetails(held) else GamepadDetails(held, actions.onClearTrail)
                    }
                } else {
                    // 等待和手柄画的是同一张图，连上时只换上面的字
                    PanelSwap(target = slot == InputSlot.KEYBOARD, key = { it }) { keyboard ->
                        DevicePanel(rememberHeld(state) { (it.slot == InputSlot.KEYBOARD) == keyboard }, keyboard)
                    }
                    DevicePicker(state, actions.onSelect)
                    SlotContent(state) { shown, held ->
                        when (shown) {
                            InputSlot.WAITING -> Unit
                            InputSlot.GAMEPAD -> GamepadBody(held, onDetails = { details = true })
                            InputSlot.KEYBOARD -> KeyboardBody(held, onDetails = { details = true })
                        }
                    }
                }
            }
        }
    }
}

private fun detailsTitle(slot: InputSlot): Int =
    if (slot == InputSlot.KEYBOARD) R.string.inputtest_keyboard_details else R.string.inputtest_gamepad_details

/** 按设备种类换的一段内容，换的时候淡入淡出。[content] 拿到的读数只跟着自己那种设备走，见 [rememberHeld]。 */
@Composable
private fun SlotContent(state: State<InputTestUiState>, content: @Composable (InputSlot, State<InputTestUiState>) -> Unit) {
    val motion = ToolboxTheme.motion
    val slot by rememberStructure(state) { state.value.slot }
    AnimatedContent(targetState = slot, transitionSpec = { motion.contentSwap() }, label = "inputtest-slot") { shown ->
        val held = rememberHeld(state) { it.slot == shown }
        Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) { content(shown, held) }
    }
}

// ── 底部按钮 ──

@Composable
private fun BottomBar(slot: InputSlot, state: State<InputTestUiState>, actions: InputTestActions) {
    val measuring by rememberStructure(state) { state.value.restMeasuring }
    val hasVibrator by rememberStructure(state) { state.value.selected?.hasVibrator == true }
    val hasSticks by rememberStructure(state) { state.value.pad?.layout?.hasSticks == true }
    // 同一个调用点：「震动」出现、消失时主按钮的宽度才会过渡
    val secondary: (@Composable () -> Unit)? = if (slot == InputSlot.GAMEPAD) {
        {
            SecondaryActionButton(
                text = stringResource(R.string.inputtest_vibrate),
                onClick = actions.onVibrate,
                enabled = hasVibrator,
            )
        }
    } else {
        null
    }
    ToolActionRow(
        primary = {
            if (slot == InputSlot.KEYBOARD) {
                SecondaryActionButton(stringResource(R.string.inputtest_clear_keys), actions.onClearKeys, Modifier.fillMaxWidth())
            } else {
                val waiting = slot == InputSlot.WAITING
                val text = when {
                    waiting -> R.string.inputtest_open_bluetooth
                    measuring -> R.string.inputtest_rest_running
                    else -> R.string.inputtest_rest_start
                }
                PrimaryActionButton(
                    text = stringResource(text),
                    textKey = text,
                    onClick = if (waiting) actions.onOpenBluetooth else actions.onToggleRest,
                    modifier = Modifier.fillMaxWidth(),
                    active = measuring,
                    activeContainerColor = Category.DEVICE.color.container,
                    activeContentColor = ToolboxTheme.colors.ink,
                    // 只有按键的手柄没有摇杆可测
                    enabled = waiting || hasSticks,
                )
            }
        },
        secondary = secondary,
    )
}

// ── 主读数区 ──

/** 设备名、一行状态和一张图：手柄（等待时也画它，没有按键亮），或者 [keyboard]。 */
@Composable
private fun DevicePanel(state: State<InputTestUiState>, keyboard: Boolean) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val device = rememberStructure(state) { state.value.selected }.value
    val idle by rememberStructure(state) { state.value.idle }
    val pressed by rememberStructure(state) { state.value.keys.chips.filter { it.state == ChipState.PRESSED } }
    val title = when {
        device == null -> stringResource(R.string.inputtest_waiting_title)
        else -> device.name.ifBlank { stringResource(R.string.inputtest_device_unnamed) }
    }
    InstrumentPanel(containerColor = Category.DEVICE.color.container, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                TitleFit.breakable(title),
                style = typography.displayTitle,
                color = colors.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                statusLine(device, idle),
                style = typography.bodyStrong.headingLineBreak(),
                color = colors.ink,
                modifier = Modifier.semantics { if (idle != IdleHint.NONE) liveRegion = LiveRegionMode.Polite },
            )
        }
        val names = pressed.map { keyLabel(it.name, it.scanCode) }
        val description = when {
            device == null -> ""
            names.isEmpty() -> stringResource(R.string.inputtest_drawing_idle)
            else -> stringResource(R.string.inputtest_drawing_pressed, names.joinToString("、"))
        }
        val semantics = Modifier.clearAndSetSemantics { if (description.isNotEmpty()) contentDescription = description }
        if (keyboard) {
            val codes by rememberStructure(state) { state.value.keys.run { pressedCodes to seenCodes } }
            KeyboardDrawing(codes.first, codes.second, semantics)
        } else {
            val pose = rememberStructure(state) { state.value.let { now -> now.pad?.let { padPose(it, now.keys) } ?: PadPose() } }
            GamepadDrawing({ pose.value }, semantics)
        }
    }
}

/** 设备名下面那一行：还没动过时提示动一下，平时是电量，系统读不到电量时写 VID 和 PID。 */
@Composable
private fun statusLine(device: InputDeviceInfo?, idle: IdleHint): String = when {
    device == null -> stringResource(R.string.inputtest_waiting_text)
    idle == IdleHint.WAITING -> stringResource(R.string.inputtest_hint_waiting)
    idle == IdleHint.SLOW -> stringResource(R.string.inputtest_hint_slow)
    device.batteryPercent != null -> stringResource(R.string.inputtest_battery, device.batteryPercent)
    else -> stringResource(R.string.inputtest_vid_pid, InputTestFormat.hex4(device.vendorId), InputTestFormat.hex4(device.productId))
}

// ── 手柄 ──

@Composable
private fun GamepadBody(state: State<InputTestUiState>, onDetails: () -> Unit) {
    val left by rememberStructure(state) { state.value.run { driftReading(pad?.rest?.left, pad?.left != null, restMeasuring) } }
    val right by rememberStructure(state) { state.value.run { driftReading(pad?.rest?.right, pad?.right != null, restMeasuring) } }
    val keys by rememberStructure(state) { state.value.keys }
    ReadingCardRow {
        DriftTile(R.string.inputtest_drift_left, left)
        DriftTile(R.string.inputtest_drift_right, right)
    }
    ReadingCardRow {
        ReadingTile(
            stringResource(R.string.inputtest_rate),
            { state.value.pad?.rateHz?.let(InputTestFormat::hz) },
            stringResource(R.string.inputtest_hz),
        )
        ReadingTile(
            stringResource(R.string.inputtest_keys_title),
            if (keys.declaredTotal > 0) {
                stringResource(R.string.inputtest_keys_ratio, keys.declaredSeen, keys.declaredTotal)
            } else {
                keys.seenCount.toString()
            },
            null,
        )
    }
    SettingGroup { LinkRow(stringResource(R.string.inputtest_gamepad_details), onClick = onDetails) }
}

@Composable
private fun DriftTile(label: Int, drift: DriftReading) = ReadingTile(
    label = stringResource(label),
    value = drift.offset?.let { InputTestFormat.fixed(it, 3) },
    unit = null,
    sentence = drift.note?.let {
        stringResource(
            when (it) {
                DriftNote.ABSENT -> R.string.inputtest_drift_absent
                DriftNote.MOVED -> R.string.inputtest_drift_moved
                DriftNote.NO_DATA -> R.string.inputtest_drift_no_data
            },
        )
    },
)

/** 「全部轴和按键」那一层。 */
@Composable
private fun GamepadDetails(state: State<InputTestUiState>, onClearTrail: () -> Unit) {
    val hasSticks by rememberStructure(state) { state.value.pad?.layout?.hasSticks == true }
    val keys by rememberStructure(state) { state.value.keys }
    val device by rememberStructure(state) { state.value.selected }
    if (hasSticks) {
        SticksPanel(state, onClearTrail)
        RoundnessCards(state)
        RestCard(state)
    }
    TriggersCard(state)
    ButtonsCard(keys)
    AxesCard(state)
    device?.let { DeviceIds(it) }
}

/** 两个摇杆的轨迹。 */
@Composable
private fun SticksPanel(state: State<InputTestUiState>, onClearTrail: () -> Unit) {
    val left by rememberStructure(state) { state.value.pad?.left != null }
    val right by rememberStructure(state) { state.value.pad?.right != null }
    InstrumentPanel(containerColor = Category.DEVICE.color.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (left) StickPlot(stringResource(R.string.inputtest_stick_left), { state.value.pad?.left }, Modifier.weight(1f))
            if (right) StickPlot(stringResource(R.string.inputtest_stick_right), { state.value.pad?.right }, Modifier.weight(1f))
            // 只有一个摇杆时也画成半宽，和两个时一样大
            if (!left || !right) Spacer(Modifier.weight(1f))
        }
        SmallPillButton(stringResource(R.string.inputtest_clear_trail), onClearTrail)
    }
}

/** 一个摇杆：单位圆、十字、声明的死区、最近的轨迹和当前位置。下面写名字和 X、Y。[stick] 画的时候、写数字的地方才读。 */
@Composable
private fun StickPlot(label: String, stick: () -> StickView?, modifier: Modifier = Modifier) {
    val category = Category.DEVICE.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val resources = LocalResources.current
    val x = { InputTestFormat.signed3(stick()?.x ?: 0f) }
    val y = { InputTestFormat.signed3(stick()?.y ?: 0f) }
    val xWords = rememberPhrase(R.string.inputtest_stick_x)
    val yWords = rememberPhrase(R.string.inputtest_stick_y)
    val path = remember { Path() }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Spacer(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .spoken {
                    if (stick()?.hasData == true) {
                        resources.getString(R.string.inputtest_stick_description, label, x(), y())
                    } else {
                        resources.getString(R.string.inputtest_stick_description_empty, label)
                    }
                }
                .liveDrawWithCache {
                    val guide = colors.ink.copy(alpha = 0.22f)
                    val thin = 1.dp.toPx()
                    val dot = 5.dp.toPx()
                    val r = size.minDimension / 2f - dot
                    val c = Offset(size.width / 2f, size.height / 2f)
                    val ring = Stroke(thin)
                    val line = Stroke(1.5.dp.toPx(), join = StrokeJoin.Round)
                    // path 里现在是哪一份轨迹
                    var traced: StickTrail? = null
                    onDrawBehind {
                        val now = stick() ?: return@onDrawBehind
                        drawCircle(guide, r, c, style = ring)
                        drawLine(guide, Offset(c.x - r, c.y), Offset(c.x + r, c.y), thin)
                        drawLine(guide, Offset(c.x, c.y - r), Offset(c.x, c.y + r), thin)
                        if (now.flat > 0f) drawCircle(guide, r * now.flat.coerceAtMost(1f), c, style = ring)
                        val trail = now.trail
                        if (trail.size > 1) {
                            if (trail !== traced) {
                                traced = trail
                                path.reset()
                                for (i in 0 until trail.size) {
                                    val px = c.x + trail.xs[i].coerceIn(-1f, 1f) * r
                                    val py = c.y + trail.ys[i].coerceIn(-1f, 1f) * r
                                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                                }
                            }
                            drawPath(path, colors.ink, style = line)
                        }
                        if (now.hasData) {
                            drawCircle(colors.ink, dot, Offset(c.x + now.x.coerceIn(-1f, 1f) * r, c.y + now.y.coerceIn(-1f, 1f) * r))
                        }
                    }
                },
        )
        Text(label, style = typography.label, color = category.onContainerSecondary)
        // X、Y 各一行：一行写两个数时大字下半宽的栏放不下
        NumericText(rememberPacedText { xWords(x()) }, style = typography.numericLabel, color = colors.ink)
        NumericText(rememberPacedText { yWords(y()) }, style = typography.numericLabel, color = colors.ink)
    }
}

// ── 设备选择（接了不止一台时） ──

@Composable
private fun DevicePicker(state: State<InputTestUiState>, onSelect: (Int) -> Unit) {
    val devices by rememberStructure(state) { state.value.devices }
    val selectedId by rememberStructure(state) { state.value.selectedId }
    if (devices.size < 2) return
    val haptic = rememberSelectionHaptic(selectedId ?: -1, "InputTest.device")
    SettingGroup(Modifier.selectableGroup()) {
        devices.forEach { device ->
            key(device.id) {
                // 两个同型号的手柄名字一样，用系统给的编号分开
                val twin = device.controllerNumber > 0 && devices.count { it.name == device.name } > 1
                DeviceRow(device, numbered = twin, selected = device.id == selectedId) {
                    haptic.noteTap(device.id, selectedId ?: -1)
                    onSelect(device.id)
                }
            }
        }
    }
}

@Composable
private fun DeviceRow(device: InputDeviceInfo, numbered: Boolean, selected: Boolean, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val name = device.name.ifBlank { stringResource(R.string.inputtest_device_unnamed) }
    val glyph = if (device.kind == DeviceKind.KEYBOARD) DeviceGlyph.KEYBOARD else DeviceGlyph.GAMEPAD
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected, interactionSource = interaction, indication = null, role = Role.RadioButton, onClick = onClick)
            .pressScale(interaction)
            .padding(horizontal = 18.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(26.dp)) { deviceGlyph(glyph, Offset.Zero, size.width, colors.ink, colors.card) }
        Text(
            if (numbered) name + "\u00A0" + device.controllerNumber else name,
            style = ToolboxTheme.typography.bodyStrong,
            color = colors.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        TickMark(if (selected) TickState.SELECTED else TickState.NONE)
    }
}

// ── 手柄下一层的卡片 ──

@Composable
private fun RoundnessCards(state: State<InputTestUiState>) {
    ReadingCardRow {
        RoundnessCard(R.string.inputtest_roundness_left) { state.value.pad?.left }
        RoundnessCard(R.string.inputtest_roundness_right) { state.value.pad?.right }
    }
}

@Composable
private fun RoundnessCard(label: Int, stick: () -> StickView?) {
    val percent = rememberPhrase(R.string.inputtest_percent)
    val missing = stringResource(R.string.value_missing)
    // 还差几段才出数；0 是已经有数了，null 是没有这个摇杆
    val more by rememberStructure(stick) { stick()?.roundness?.let { if (it.error == null) it.missingSectors else 0 } }
    ReadingCard(
        stringResource(label),
        { stick()?.roundness?.error?.let { percent(InputTestFormat.percent1(it)) } ?: missing },
        size = ReadingCardSize.Small,
        caption = when (val sectors = more) {
            null -> stringResource(R.string.inputtest_roundness_absent)
            0 -> null
            else -> stringResource(R.string.inputtest_roundness_more, sectors)
        },
    )
}

@Composable
private fun RestCard(state: State<InputTestUiState>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val measuring by rememberStructure(state) { state.value.restMeasuring }
    val rest = rememberStructure(state) { state.value.pad?.rest }.value
    ControlCard(title = stringResource(R.string.inputtest_rest_title)) {
        when {
            measuring -> Note(stringResource(R.string.inputtest_rest_measuring))
            rest == null || rest.sticks.isEmpty() -> Note(stringResource(R.string.inputtest_rest_hint))
            else -> Column(
                modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val leftName = stringResource(R.string.inputtest_stick_left)
                val rightName = stringResource(R.string.inputtest_stick_right)
                val rows = listOfNotNull(rest.left?.let { leftName to it }, rest.right?.let { rightName to it })
                rows.forEach { (name, stick) ->
                    val r = stick.result
                    Text(
                        stringResource(
                            R.string.inputtest_rest_row,
                            name,
                            InputTestFormat.signed3(r.meanX),
                            InputTestFormat.signed3(r.meanY),
                            InputTestFormat.fixed(r.offset, 3),
                        ),
                        style = typography.numericLabel,
                        color = colors.ink,
                    )
                }
                val (verdict, flat) = restVerdict(rest)
                val flatText = InputTestFormat.fixed(flat, 3)
                when (verdict) {
                    RestVerdict.MOVED -> Note(stringResource(R.string.inputtest_rest_moved), alert = true)
                    RestVerdict.INSIDE_DEADZONE -> Note(stringResource(R.string.inputtest_rest_inside, flatText))
                    RestVerdict.OUTSIDE_DEADZONE -> Note(stringResource(R.string.inputtest_rest_outside, flatText))
                    RestVerdict.NO_DEADZONE -> Note(stringResource(R.string.inputtest_rest_no_deadzone))
                }
                rows.filter { it.second.noData }.forEach { (name, _) ->
                    Note(stringResource(R.string.inputtest_rest_no_data, name))
                }
            }
        }
    }
}

@Composable
private fun TriggersCard(state: State<InputTestUiState>) {
    val guessed by rememberStructure(state) { state.value.pad?.layout?.triggersGuessed == true }
    // 按着的方向键；没有方向键时为 null
    val dpad = rememberStructure(state) { state.value.pad?.let { pad -> pad.dpad.takeIf { pad.hasDpad } } }.value
    ControlCard(title = stringResource(R.string.inputtest_triggers_title)) {
        TriggerRow(stringResource(R.string.inputtest_trigger_left)) { state.value.pad?.leftTrigger }
        TriggerRow(stringResource(R.string.inputtest_trigger_right)) { state.value.pad?.rightTrigger }
        if (guessed) Note(stringResource(R.string.inputtest_trigger_guessed))
        val arrows = listOf(
            KeyEvent.KEYCODE_DPAD_LEFT to R.string.inputtest_dpad_left,
            KeyEvent.KEYCODE_DPAD_UP to R.string.inputtest_dpad_up,
            KeyEvent.KEYCODE_DPAD_RIGHT to R.string.inputtest_dpad_right,
            KeyEvent.KEYCODE_DPAD_DOWN to R.string.inputtest_dpad_down,
        ).filter { dpad != null && it.first in dpad }.map { stringResource(it.second) }
        val dpadText = when {
            dpad == null -> stringResource(R.string.value_missing)
            arrows.isEmpty() -> stringResource(R.string.inputtest_dpad_none)
            else -> arrows.joinToString(" ")
        }
        FieldRow(stringResource(R.string.inputtest_dpad)) { dpadText }
    }
}

/** 一个扳机：名字和数值，下面一条横条（底槽 track、填充 ink），见过的范围不到头、松开停不回去时各一句。 */
@Composable
private fun TriggerRow(label: String, trigger: () -> TriggerView?) {
    val colors = ToolboxTheme.colors
    val resources = LocalResources.current
    val missing = stringResource(R.string.value_missing)
    val present by rememberStructure(trigger) { trigger() != null }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FieldRow(label) {
            trigger()?.let { t ->
                resources.getString(
                    R.string.inputtest_trigger_value,
                    InputTestFormat.fixed(t.value, 2),
                    t.seenMin?.let { InputTestFormat.fixed(it, 2) } ?: missing,
                    t.seenMax?.let { InputTestFormat.fixed(it, 2) } ?: missing,
                )
            } ?: missing
        }
        if (present) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(ToolboxTheme.shapes.pill)
                    .liveDraw {
                        drawRect(colors.track)
                        drawRect(colors.ink, size = Size(size.width * (trigger()?.fraction ?: 0f), size.height))
                    },
            )
            // 最大值还在往上走时，和上面那行的「行程」一样放慢
            val short = rememberLiveReading(missing = null, DigitPace.CALM) {
                trigger()?.let { t ->
                    t.shortOfFull?.let {
                        resources.getString(R.string.inputtest_trigger_short, InputTestFormat.fixed(it, 2), InputTestFormat.fixed(t.axis.max, 2))
                    }
                }
            }
            if (!short.absent) Note(short.text())
            val rests by rememberStructure(trigger) { trigger()?.restsAbove }
            rests?.let { Note(stringResource(R.string.inputtest_trigger_rest, InputTestFormat.fixed(it, 2))) }
        }
    }
}

@Composable
private fun ButtonsCard(keys: KeysView) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val trailing: (@Composable () -> Unit)? = if (keys.declaredTotal > 0) {
        {
            Text(
                stringResource(R.string.inputtest_buttons_count, keys.declaredSeen, keys.declaredTotal),
                style = typography.label,
                color = colors.inkSecondary,
            )
        }
    } else {
        null
    }
    ControlCard(title = stringResource(R.string.inputtest_buttons_title), trailing = trailing) {
        if (keys.declaredTotal == 0) Note(stringResource(R.string.inputtest_buttons_empty))
        KeyChips(keys.chips)
    }
}

@Composable
private fun AxesCard(state: State<InputTestUiState>) {
    val resources = LocalResources.current
    val axes by rememberStructure(state) { state.value.pad?.axes.orEmpty().map { it.first } }
    ControlCard(title = stringResource(R.string.inputtest_axes_title)) {
        if (axes.isEmpty()) {
            Note(stringResource(R.string.inputtest_axes_empty))
            return@ControlCard
        }
        axes.forEachIndexed { i, axis ->
            val min = InputTestFormat.fixed(axis.min, 3)
            val max = InputTestFormat.fixed(axis.max, 3)
            val flat = if (axis.flat > 0f) InputTestFormat.fixed(axis.flat, 3) else null
            FieldRow(axis.name) {
                val v = InputTestFormat.signed3(state.value.pad?.axes?.getOrNull(i)?.second ?: Float.NaN)
                if (flat != null) {
                    resources.getString(R.string.inputtest_axis_value, v, min, max, flat)
                } else {
                    resources.getString(R.string.inputtest_axis_value_no_flat, v, min, max)
                }
            }
        }
    }
}

// ── 键盘 ──

@Composable
private fun KeyboardBody(state: State<InputTestUiState>, onDetails: () -> Unit) {
    val keys by rememberStructure(state) { state.value.keys }
    FollowedBy(
        value = keys.recent.takeIf { it.isNotEmpty() },
        gap = ToolboxDimens.SectionGapCompact,
        above = {
            ReadingCardRow {
                ReadingTile(stringResource(R.string.inputtest_pressed_now), keys.pressedCount.toString(), null)
                ReadingTile(stringResource(R.string.inputtest_pressed_most), keys.maxSimultaneous.toString(), null)
            }
        },
    ) { recent ->
        ControlCard(title = stringResource(R.string.inputtest_recent_title)) { KeyChips(recent, maxLines = 1) }
    }
    SettingGroup { LinkRow(stringResource(R.string.inputtest_keyboard_details), onClick = onDetails) }
}

/** 「全部按键」那一层：按过的每个键，和带键码的事件。 */
@Composable
private fun KeyboardDetails(state: State<InputTestUiState>) {
    val keys by rememberStructure(state) { state.value.keys }
    val device by rememberStructure(state) { state.value.selected }
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(
        title = stringResource(R.string.inputtest_keys_title),
        trailing = { Text(keys.seenCount.toString(), style = typography.numericLabel, color = colors.inkSecondary) },
    ) {
        if (keys.chips.isEmpty()) Note(stringResource(R.string.inputtest_keys_empty))
        KeyChips(keys.chips)
    }
    ControlCard(title = stringResource(R.string.inputtest_log_title)) {
        if (keys.log.isEmpty()) Note(stringResource(R.string.inputtest_keys_empty))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            keys.log.forEach { entry ->
                val k = entry.key
                Text(
                    stringResource(
                        if (entry.down) R.string.inputtest_log_down else R.string.inputtest_log_up,
                        keyLabel(k.name, k.scanCode),
                        k.code,
                        k.scanCode,
                    ),
                    style = typography.numericCaption,
                    color = colors.ink,
                )
            }
        }
    }
    device?.let { DeviceIds(it) }
}

// ── 共用的小块 ──

/** 设备的编号。 */
@Composable
private fun DeviceIds(device: InputDeviceInfo) {
    SettingGroup {
        ValueRow(stringResource(R.string.inputtest_vid), InputTestFormat.hex4(device.vendorId), numeric = true)
        ValueRow(stringResource(R.string.inputtest_pid), InputTestFormat.hex4(device.productId), numeric = true)
        if (device.controllerNumber > 0) {
            ValueRow(stringResource(R.string.inputtest_controller_number), device.controllerNumber.toString(), numeric = true)
        }
    }
}

@Composable
private fun keyLabel(name: String, scanCode: Int): String = name.ifEmpty { stringResource(R.string.inputtest_scan_code, scanCode) }

/** 按键胶囊：没按过浅灰底、按过分类色底、正按着深底白字，颜色变化走控件变色的动效。 */
@Composable
private fun KeyChips(chips: List<KeyChip>, maxLines: Int = Int.MAX_VALUE) {
    if (chips.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        maxLines = maxLines,
    ) {
        chips.forEach { chip ->
            key(chip.name, chip.scanCode) { KeyChipView(chip) }
        }
    }
}

@Composable
private fun KeyChipView(chip: KeyChip) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val category = Category.DEVICE.color
    val label = keyLabel(chip.name, chip.scanCode)
    val description = stringResource(
        when (chip.state) {
            ChipState.IDLE -> R.string.inputtest_chip_idle
            ChipState.SEEN -> R.string.inputtest_chip_seen
            ChipState.PRESSED -> R.string.inputtest_chip_pressed
        },
        label,
    )
    val background by animateColorAsState(
        when (chip.state) {
            ChipState.IDLE -> colors.track
            ChipState.SEEN -> category.container
            ChipState.PRESSED -> colors.inkFill
        },
        motion.controlColor(),
        label = "inputtest-chip",
    )
    val content by animateColorAsState(
        if (chip.state == ChipState.PRESSED) colors.onInk else colors.ink,
        motion.controlColor(),
        label = "inputtest-chip-text",
    )
    Text(
        text = label,
        style = ToolboxTheme.typography.tag,
        color = content,
        modifier = Modifier
            .clearAndSetSemantics { contentDescription = description }
            .filled(ToolboxTheme.shapes.pill) { background }
            .padding(horizontal = 10.dp, vertical = 6.dp),
    )
}

/** 键值行：左边名字，右边数值右对齐（写法照 NFC 页的字段行）。[value] 变了只换右边的字，一秒最多几次。 */
@Composable
private fun FieldRow(label: String, value: () -> String) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = typography.sectionLabel, color = colors.inkSecondary)
        FieldValue(value, Modifier.weight(1f))
    }
}

@Composable
private fun FieldValue(value: () -> String, modifier: Modifier) {
    val text = rememberPacedText(source = value)
    Text(
        text(),
        style = ToolboxTheme.typography.numericLabel,
        color = ToolboxTheme.colors.ink,
        textAlign = TextAlign.End,
        modifier = modifier,
    )
}

/** 白卡片里的一行说明字；[alert] 时用警示色（测的时候摇杆被推动了）。 */
@Composable
private fun Note(text: String, alert: Boolean = false) {
    val colors = ToolboxTheme.colors
    Text(text, style = ToolboxTheme.typography.note, color = if (alert) colors.alert else colors.inkSecondary)
}

// ── 预览 ──

private fun previewAxis(axis: Int, name: String, min: Float = -1f, flat: Float = 0.0625f) = AxisInfo(axis, name, min, 1f, flat)

private val PreviewPad = InputDeviceInfo(
    id = 7,
    name = "Xbox Wireless Controller",
    vendorId = 0x045E,
    productId = 0x0B13,
    kind = DeviceKind.GAMEPAD,
    controllerNumber = 1,
    axes = listOf(
        previewAxis(MotionEvent.AXIS_X, "X"), previewAxis(MotionEvent.AXIS_Y, "Y"),
        previewAxis(MotionEvent.AXIS_Z, "Z"), previewAxis(MotionEvent.AXIS_RZ, "RZ"),
        previewAxis(MotionEvent.AXIS_LTRIGGER, "LTRIGGER", min = 0f, flat = 0f),
        previewAxis(MotionEvent.AXIS_RTRIGGER, "RTRIGGER", min = 0f, flat = 0f),
        previewAxis(MotionEvent.AXIS_HAT_X, "HAT_X", flat = 0f), previewAxis(MotionEvent.AXIS_HAT_Y, "HAT_Y", flat = 0f),
    ),
    declaredKeys = StandardButtons.ALL.take(13),
    hasVibrator = true,
    batteryPercent = 80,
)

private val PreviewKeyboard = InputDeviceInfo(
    id = 9, name = "USB Keyboard", vendorId = 0x046D, productId = 0xC31C, kind = DeviceKind.KEYBOARD,
    controllerNumber = 0, axes = emptyList(), declaredKeys = emptyList(), hasVibrator = false, batteryPercent = null,
)

/** 预览用：让一个会话转几圈摇杆、按几个键、测一次摇杆漂移。 */
private fun previewSession(devices: List<InputDeviceInfo>, measuring: Boolean = false): InputTestSession {
    val session = InputTestSession()
    session.setDevices(devices, 0L)
    val axes = PreviewPad.axes
    val values = FloatArray(axes.size)
    var t = 0L
    for (i in 0 until 400) {
        val a = i / 400.0 * 2 * Math.PI * 1.1
        values[0] = (0.96 * kotlin.math.cos(a)).toFloat()
        values[1] = (0.96 * kotlin.math.sin(a)).toFloat()
        values[2] = (0.5 * kotlin.math.cos(a * 2)).toFloat()
        values[3] = (0.5 * kotlin.math.sin(a * 2)).toFloat()
        values[4] = 0.37f
        values[5] = (i / 400f) * 0.91f
        values[6] = if (i > 390) -1f else 0f
        values[7] = 0f
        session.onMotionSample(PreviewPad.id, t, values)
        t += 8
    }
    session.onKey(PreviewPad.id, true, KeyEvent.KEYCODE_BUTTON_A, 304, "BUTTON_A")
    session.onKey(PreviewPad.id, false, KeyEvent.KEYCODE_BUTTON_A, 304, "")
    session.onKey(PreviewPad.id, true, KeyEvent.KEYCODE_BUTTON_X, 307, "BUTTON_X")
    values.fill(0f)
    values[0] = 0.031f
    values[1] = -0.012f
    session.onMotionSample(PreviewPad.id, t, values)
    session.startRest(t)
    if (!measuring) session.restTick(t + InputTestSession.REST_MILLIS)
    return session
}

/** 预览用：左摇杆推着、按着 A、方向右和左扳机。 */
private fun previewHeld(): InputTestUiState {
    val session = previewSession(listOf(PreviewPad))
    session.onKey(PreviewPad.id, true, KeyEvent.KEYCODE_BUTTON_A, 304, "BUTTON_A")
    session.onMotionSample(PreviewPad.id, 3_208L, floatArrayOf(0.75f, -0.55f, 0f, 0f, 1f, 0.4f, 1f, 0f))
    return session.snapshot(3_300L)
}

private fun previewKeyboard(): InputTestUiState {
    val session = InputTestSession()
    session.setDevices(listOf(PreviewKeyboard), 0L)
    fun key(down: Boolean, code: Int, scan: Int, name: String) = session.onKey(PreviewKeyboard.id, down, code, scan, name)
    for ((code, scan, name) in listOf(
        Triple(KeyEvent.KEYCODE_F5, 63, "F5"),
        Triple(KeyEvent.KEYCODE_UNKNOWN, 123, ""),
        Triple(KeyEvent.KEYCODE_W, 17, "W"),
        Triple(KeyEvent.KEYCODE_E, 18, "E"),
        Triple(KeyEvent.KEYCODE_R, 19, "R"),
    )) {
        key(true, code, scan, name)
        key(false, code, scan, name)
    }
    key(true, KeyEvent.KEYCODE_SHIFT_LEFT, 42, "SHIFT_LEFT")
    key(true, KeyEvent.KEYCODE_A, 30, "A")
    return session.snapshot(1_000L)
}

@Composable
private fun InputTestFrame(state: InputTestUiState, details: Boolean = false) = ToolboxTheme(reducedMotion = true) {
    InputTestScreen(rememberUpdatedState(state), InputTestActions(), initialDetails = details)
}

@Preview(name = "手柄与键盘 · 等待", widthDp = 373, heightDp = 812)
@Composable
private fun InputTestWaitingPreview() = InputTestFrame(InputTestUiState())

@Preview(name = "手柄与键盘 · 手柄", widthDp = 373, heightDp = 960)
@Composable
private fun InputTestGamepadPreview() = InputTestFrame(previewHeld())

@Preview(name = "手柄与键盘 · 手柄 · 刚连上", widthDp = 373, heightDp = 960)
@Composable
private fun InputTestFreshPreview() = InputTestFrame(InputTestSession().apply { setDevices(listOf(PreviewPad), 0L) }.snapshot(100L))

@Preview(name = "手柄与键盘 · 正在测漂移", widthDp = 373, heightDp = 960)
@Composable
private fun InputTestMeasuringPreview() = InputTestFrame(previewSession(listOf(PreviewPad), measuring = true).snapshot(3_300L))

@Preview(name = "手柄与键盘 · 全部轴和按键", widthDp = 373, heightDp = 1900)
@Composable
private fun InputTestGamepadDetailsPreview() = InputTestFrame(previewHeld(), details = true)

@Preview(name = "手柄与键盘 · 键盘", widthDp = 373, heightDp = 812)
@Composable
private fun InputTestKeyboardPreview() = InputTestFrame(previewKeyboard())

@Preview(name = "手柄与键盘 · 全部按键", widthDp = 373, heightDp = 960)
@Composable
private fun InputTestKeyboardDetailsPreview() = InputTestFrame(previewKeyboard(), details = true)

/** 一把键盘报成三个输入设备，名字还重复一遍：合成一台，没有设备列表。 */
@Preview(name = "手柄与键盘 · 键盘报成几个设备", widthDp = 373, heightDp = 812)
@Composable
private fun InputTestSplitKeyboardPreview() = InputTestFrame(
    InputTestSession().apply {
        setDevices(List(3) { PreviewKeyboard.copy(id = 20 + it, name = "Office Keyboard Office Keyboard") }, 0L)
        listOf("Y", "U", "I", "O", "H", "N").forEachIndexed { i, name ->
            onKey(20 + i % 3, true, KeyEvent.keyCodeFromString(name), 20 + i, name)
            onKey(20 + i % 3, false, KeyEvent.keyCodeFromString(name), 20 + i, "")
        }
    }.snapshot(1_000L),
)

@Preview(name = "手柄与键盘 · 两台设备", widthDp = 373, heightDp = 1060)
@Composable
private fun InputTestTwoDevicesPreview() = InputTestFrame(previewSession(listOf(PreviewPad, PreviewKeyboard)).snapshot(3_300L))

@Preview(name = "手柄与键盘 · 360 dp 大字", widthDp = 360, heightDp = 1200, fontScale = 1.3f)
@Composable
private fun InputTestLargeTextPreview() = InputTestFrame(previewHeld())
