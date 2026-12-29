package dev.toolbox.feature.flash

import android.view.Display
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.camera.TorchFailure
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.ImmersiveMode
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NumberPadBar
import dev.toolbox.ui.components.NumberPadState
import dev.toolbox.ui.components.PadPrimary
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SheetButton
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ToolSheet
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.WindowBrightness
import dev.toolbox.ui.components.liveDraw
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberNumberPadState
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.SmoothCornerCovers
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.delay

/** 「灯光信号」入口。签名固定，导航图直接调用。 */
@Composable
fun FlashRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel { FlashViewModel(context, options = it.options.of(ToolId.FLASH)) }
    val state by vm.state.collectAsStateWithLifecycle()
    val lit = vm.lit.collectAsStateWithLifecycle()
    val mark = vm.mark.collectAsStateWithLifecycle()

    // 退到后台、锁屏、离开页面：立即停止，回来以后重新确认
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) vm.onBackground() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.onBackground()
        }
    }

    val display = LocalView.current.display
    LaunchedEffect(display) { display?.let { vm.setRefreshRate(it.highestRefreshRate()) } }
    // 闪着的时候保持亮屏：熄屏就会退到后台、停止
    KeepScreenOn(state.running)
    val screenRunning = state.running && state.source == FlashSource.SCREEN
    ImmersiveMode(screenRunning)
    WindowBrightness(if (screenRunning) 1f else null)

    FlashScreen(
        state = state,
        mark = mark,
        lit = lit,
        refreshHz = { display?.refreshRate?.toDouble() ?: state.refreshHz },
        onBack = nav::back,
        onToggle = vm::toggle,
        onStop = vm::stop,
        onMode = vm::selectMode,
        onSource = vm::selectSource,
        onSpeed = vm::selectSpeed,
        onHz = vm::setHz,
        onText = vm::setText,
        onConfirm = vm::confirm,
        onCancelConfirm = vm::cancelConfirm,
    )
}

/** 和现在同样分辨率的显示模式里最高的刷新率；可变刷新率的屏幕没在动时报的往往是低的那一档。 */
private fun Display.highestRefreshRate(): Float {
    val now = mode
    return supportedModes
        .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
        .maxOfOrNull { it.refreshRate } ?: now.refreshRate
}

/**
 * 「灯光信号」页面（无状态）。
 *
 * @param mark 正在发第几个点划，−1 是没在发；勤变，只传 State，由字母条自己读。
 * @param lit 屏幕发摩斯电码时此刻亮不亮；只在绘制阶段读。
 * @param refreshHz 屏幕此刻的刷新率，每次闪光开始时读。
 * @param onStop 立即停止：点页面空白处、按返回键、点全屏闪烁的任意处。
 */
@Composable
fun FlashScreen(
    state: FlashUiState,
    mark: State<Int>,
    lit: State<Boolean>,
    refreshHz: () -> Double,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onStop: () -> Unit,
    onMode: (FlashMode) -> Unit,
    onSource: (FlashSource) -> Unit,
    onSpeed: (Int) -> Unit,
    onHz: (Double) -> Unit,
    onText: (String) -> Unit,
    onConfirm: (dontRemind: Boolean) -> Unit,
    onCancelConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    pad: NumberPadState = rememberNumberPadState(),
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val textFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val lampRunning = state.running && state.source == FlashSource.LAMP
    val screenRunning = state.running && state.source == FlashSource.SCREEN
    // 开始 / 停止各一下（按状态出：没点亮不振，退到后台自动停下不振）
    ToggleHaptic(on = state.running, origin = "flash")

    // 闪光灯闪着时按返回键先停止，再按一次才离开页面；正在输入频率时先让键盘收返回键
    BackHandler(enabled = lampRunning, onBack = onStop)

    ToolScaffold(
        title = stringResource(R.string.tool_flash),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        // 闪着的时候点页面空白处立即停止；按钮、刻度自己消费了手势，不会误停
        modifier = modifier.pointerInput(lampRunning) {
            if (lampRunning) detectTapGestures { onStop() }
        },
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.flash_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            NumberPadBar(
                state = pad,
                primary = PadPrimary(
                    text = stringResource(if (state.running) R.string.flash_stop else R.string.flash_start),
                    onClick = {
                        focusManager.clearFocus()
                        onToggle()
                    },
                    active = state.running,
                    activeContainerColor = category.container,
                    activeContentColor = colors.ink,
                    enabled = state.running || state.canStart,
                ),
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.flash_info_title),
                closeContentDescription = stringResource(R.string.flash_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.flash_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.flash_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.flash_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.flash_info_failure)),
                ),
            )
            ConfirmSheet(visible = state.askingConfirm, accent = category.container, onConfirm = onConfirm, onCancel = onCancelConfirm)
            AnimatedVisibility(visible = screenRunning, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
                if (state.mode == FlashMode.STROBE) {
                    ScreenStrobe(running = screenRunning, hz = state.hz, refreshHz = refreshHz, onStop = onStop)
                } else {
                    ScreenFlash(running = screenRunning, lit = { lit.value }, onStop = onStop)
                }
            }
        },
    ) {
        FlashPanel {
            FollowedBy(
                value = state.trouble,
                gap = 0.dp,
                above = {
                    PanelSwap(target = state.mode, key = { it }, label = "flash-mode") { mode ->
                        when (mode) {
                            FlashMode.STROBE -> StrobePanel(state.hz, state.maxHz, pad, onHz)
                            FlashMode.MORSE -> MorsePanel(
                                message = remember(state.text) { Morse.compose(state.text) },
                                mark = mark,
                                // 换走的那一下点到的不算：输入框也在换走
                                onEdit = { if (state.mode == FlashMode.MORSE) textFocus.requestFocus() },
                            )
                        }
                    }
                },
            ) { trouble ->
                Text(
                    text = stringResource(
                        when (trouble) {
                            TorchFailure.IN_USE -> R.string.flash_in_use
                            TorchFailure.DISABLED -> R.string.flash_disabled
                            TorchFailure.NO_FLASH, TorchFailure.ERROR -> R.string.flash_failed
                        },
                    ),
                    style = ToolboxTheme.typography.bodyStrong,
                    color = colors.ink,
                    modifier = Modifier.padding(start = ToolboxDimens.PanelPadding, end = ToolboxDimens.PanelPadding, bottom = ToolboxDimens.PanelPadding),
                )
            }
        }
        // 节奏写字，光源只用图标，并成一排：两条一样的开关上下叠着分不出轻重
        Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
            SegmentedToggle(
                labels = stringArrayResource(R.array.flash_modes).toList(),
                selectedIndex = state.mode.ordinal,
                onSelect = {
                    pad.close()
                    focusManager.clearFocus()
                    onMode(FlashMode.entries[it])
                },
                modifier = Modifier.weight(1f),
            )
            SegmentedToggle(
                labels = stringArrayResource(R.array.flash_sources).toList(),
                selectedIndex = state.source.ordinal,
                onSelect = { onSource(FlashSource.entries[it]) },
                modifier = Modifier.width(SourceWidth),
                disabledIndices = if (state.hasFlash) emptySet() else setOf(FlashSource.LAMP.ordinal),
                icons = listOf(ToolboxIcons.Bolt, ToolboxIcons.Phone),
            )
        }
        // 两种模式各自的东西都在最底下，换模式时上面不动
        AnimatedContent(targetState = state.mode, transitionSpec = { motion.contentSwap() }, label = "flash-controls") { mode ->
            when (mode) {
                FlashMode.STROBE -> StrobeReadings(state)
                FlashMode.MORSE -> MorseControls(state, textFocus, onText, onSpeed)
            }
        }
    }
}

/**
 * 主读数区。刻度和放不下的电码要一直伸到左右两边，得收在圆角里。按平滑圆角裁的话，里面每动一下、外面整屏每闪一下，
 * 都要重做一张和面板一样大的蒙版；所以里面按方的裁，再用页面底色把四个角盖圆（[SmoothCornerCovers]），看起来一样。
 */
@Composable
private fun FlashPanel(content: @Composable () -> Unit) {
    val container = Category.LIGHT_COLOR.color.container
    val outside = ToolboxTheme.colors.background
    val shape = ToolboxTheme.shapes.panel
    val corners = remember { SmoothCornerCovers() }
    Box(
        Modifier
            .fillMaxWidth()
            .drawWithContent {
                clipRect {
                    drawRect(container)
                    this@drawWithContent.drawContent()
                }
                corners.draw(this, shape, outside)
            },
    ) { content() }
}

/** 频闪的两个读数：现在的光源最快能闪多少，和一个周期多长。 */
@Composable
private fun StrobeReadings(state: FlashUiState) {
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.flash_cap),
            value = stringResource(R.string.flash_hz_value, StrobeMath.format(state.maxHz)),
            size = ReadingCardSize.Large,
            valueKind = state.source,
        )
        ReadingCard(label = stringResource(R.string.flash_period), value = StrobeMath.formatPeriod(state.hz), size = ReadingCardSize.Large)
    }
}

/** 摩斯电码的控件：发送内容和速度。 */
@Composable
private fun MorseControls(state: FlashUiState, focus: FocusRequester, onText: (String) -> Unit, onSpeed: (Int) -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact),
    ) {
        MorseField(state.text, focus, onText)
        SegmentedToggle(
            labels = stringArrayResource(R.array.flash_speeds).toList(),
            selectedIndex = state.speed,
            onSelect = onSpeed,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private val FieldHeight = 60.dp
private val SourceWidth = 112.dp

/** 摩斯电码的内容：自动转大写，只收发得出去的字符，边打上面的字母边跟着变。 */
@Composable
private fun MorseField(text: String, focus: FocusRequester, onText: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val style = ToolboxTheme.typography.cardTitle
    val field = rememberTextFieldState(text)
    val update by rememberUpdatedState(onText)
    val focusManager = LocalFocusManager.current
    val description = stringResource(R.string.flash_morse_field)
    LaunchedEffect(field) { snapshotFlow { field.text.toString() }.collect { update(it) } }
    BasicTextField(
        state = field,
        inputTransformation = MorseInputTransformation,
        textStyle = style.copy(color = colors.ink),
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(colors.ink),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Ascii,
            imeAction = ImeAction.Done,
        ),
        onKeyboardAction = { focusManager.clearFocus() },
        // 整块白底都算输入框，点哪都能开始打字
        decorator = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(colors.card, ToolboxTheme.shapes.card)
                    .heightIn(min = FieldHeight)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (field.text.isEmpty()) Text(stringResource(R.string.flash_morse_hint), style = style, color = colors.inkSecondary)
                inner()
            }
        },
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focus)
            .semantics { contentDescription = description },
    )
}

/** 光敏提示，第一次开始前弹。 */
@Composable
private fun ConfirmSheet(visible: Boolean, accent: Color, onConfirm: (dontRemind: Boolean) -> Unit, onCancel: () -> Unit) {
    ToolSheet(
        visible = visible,
        onDismiss = onCancel,
        accentColor = accent,
        title = stringResource(R.string.flash_confirm_title),
        closeContentDescription = stringResource(R.string.flash_confirm_close),
    ) {
        var dontRemind by rememberSaveable { mutableStateOf(false) }
        Text(stringResource(R.string.flash_confirm_text), style = ToolboxTheme.typography.body, color = ToolboxTheme.colors.onInk)
        DontRemindRow(checked = dontRemind, accent = accent, onCheckedChange = { dontRemind = it })
        SheetButton(
            text = stringResource(R.string.flash_confirm_ok),
            // 收起途中再点不算，免得开始两次
            onClick = { if (visible) onConfirm(dontRemind) },
            accentColor = accent,
            primary = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 确认卡上的「不再提醒」勾选框：整行可点（≥ 48 dp），读屏念成复选框。 */
@Composable
private fun DontRemindRow(checked: Boolean, accent: Color, onCheckedChange: (Boolean) -> Unit) {
    val colors = ToolboxTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .pressable(role = Role.Checkbox) { onCheckedChange(!checked) }
            .semantics { toggleableState = ToggleableState(checked) },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tickIn = animateFloatAsState(if (checked) 1f else 0f, ToolboxTheme.motion.controlColor(), label = "flash-tick")
        Canvas(Modifier.size(22.dp)) {
            val corner = CornerRadius(6.dp.toPx())
            val shown = tickIn.value
            if (shown > 0f) {
                drawRoundRect(accent, cornerRadius = corner, alpha = shown)
                val tick = Path().apply {
                    moveTo(size.width * 0.26f, size.height * 0.52f)
                    lineTo(size.width * 0.43f, size.height * 0.69f)
                    lineTo(size.width * 0.75f, size.height * 0.34f)
                }
                drawPath(tick, colors.ink, alpha = shown, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            if (shown < 1f) {
                val w = 2.dp.toPx()
                drawRoundRect(
                    colors.onInk,
                    topLeft = Offset(w / 2, w / 2),
                    size = Size(size.width - w, size.height - w),
                    cornerRadius = corner,
                    alpha = 1f - shown,
                    style = Stroke(w),
                )
            }
        }
        Text(stringResource(R.string.flash_confirm_dont_remind), style = ToolboxTheme.typography.body, color = colors.onInk)
    }
}

private object MorseInputTransformation : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = Morse.sanitize(original)
        if (clean != original) replace(0, length, clean)
    }
}

/** 屏幕频闪：跟着垂直同步一帧一帧决定亮还是暗（[ScreenStrobeClock]）。 */
@Composable
private fun ScreenStrobe(running: Boolean, hz: Double, refreshHz: () -> Double, onStop: () -> Unit) {
    var on by remember { mutableStateOf(false) }
    LaunchedEffect(running, hz) {
        // 停下以后不再闪，停在最后一种颜色上淡出
        if (!running) return@LaunchedEffect
        val clock = ScreenStrobeClock(hz) { StrobeMath.screenOnFrames(hz, refreshHz()) }
        while (true) {
            withFrameNanos { t -> on = clock.isOn(t) }
        }
    }
    ScreenFlash(running, lit = { on }, onStop = onStop)
}

/** 全屏黑白。[lit] 只在绘制阶段读，亮灭只重画这一块。点任意处、按返回键立即停止。 */
@Composable
private fun ScreenFlash(running: Boolean, lit: () -> Boolean, onStop: () -> Unit) {
    BackHandler(enabled = running, onBack = onStop)
    var hint by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(HINT_MILLIS)
        hint = false
    }
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    Box(
        modifier = Modifier
            .fillMaxSize()
            .liveDraw(bleed = 0.dp) { drawRect(if (lit()) Color.White else Color.Black) }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClickLabel = stringResource(R.string.flash_stop),
                onClick = onStop,
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(20.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        // 提示放在深色小胶囊里，黑白交替时都看得清
        AnimatedVisibility(visible = hint, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
            Text(
                stringResource(R.string.flash_screen_stop),
                style = ToolboxTheme.typography.sectionLabel,
                color = colors.onInk,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(bottom = 24.dp)
                    .background(colors.inkFill, ToolboxTheme.shapes.pill)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

private const val HINT_MILLIS = 3_000L

// ── 预览 ──

@Composable
private fun FlashPreview(state: FlashUiState, mark: Int = -1, pad: NumberPadState = NumberPadState()) {
    ToolboxTheme(reducedMotion = true) {
        FlashScreen(
            state, remember { mutableIntStateOf(mark) }, remember { mutableStateOf(false) }, { 60.0 },
            {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, pad = pad,
        )
    }
}

@Preview(name = "频闪", widthDp = 390, heightDp = 844)
@Composable
private fun FlashStrobePreview() = FlashPreview(FlashUiState())

@Preview(name = "频闪 · 到闪光灯的上限", widthDp = 390, heightDp = 844)
@Composable
private fun FlashCapPreview() = FlashPreview(FlashUiState(hz = 15.0, running = true))

@Preview(name = "频闪 · 输入频率", widthDp = 390, heightDp = 844)
@Composable
private fun FlashTypingPreview() = FlashPreview(FlashUiState(), pad = NumberPadState(HZ_FIELD, hzEntry(12.0).digit(2).digit(4)))

@Preview(name = "摩斯电码 · 正在发", widthDp = 390, heightDp = 844)
@Composable
private fun FlashMorsePreview() = FlashPreview(FlashUiState(mode = FlashMode.MORSE, running = true), mark = 4)

@Preview(name = "摩斯电码 · 放不下", widthDp = 390, heightDp = 844)
@Composable
private fun FlashLongPreview() = FlashPreview(FlashUiState(mode = FlashMode.MORSE, text = "HELLO WORLD", running = true), mark = 12)

@Preview(name = "摄像头被占用", widthDp = 390, heightDp = 844)
@Composable
private fun FlashBusyPreview() = FlashPreview(FlashUiState(available = false))

@Preview(name = "开始前确认", widthDp = 390, heightDp = 844)
@Composable
private fun FlashConfirmPreview() = FlashPreview(FlashUiState(askingConfirm = true))

@Preview(name = "没有闪光灯 · 360 dp 大字", widthDp = 360, heightDp = 740, fontScale = 1.3f)
@Composable
private fun FlashNarrowPreview() = FlashPreview(FlashUiState(hasFlash = false, source = FlashSource.SCREEN, mode = FlashMode.MORSE))
