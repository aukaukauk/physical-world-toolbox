package dev.toolbox.feature.strobe

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.camera.TorchFailure
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.scrollEdgeFade
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** 频闪仪入口。签名固定，导航图直接调用。 */
@Composable
fun StrobeRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel { StrobeViewModel(context) }
    val state by vm.state.collectAsStateWithLifecycle()
    val lamp = vm.lampOn.collectAsStateWithLifecycle()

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

    // 屏幕刷新率：每次开始前读一次（可变刷新率的屏幕会随场景换档）
    val view = LocalView.current
    LaunchedEffect(view, state.running) {
        view.display?.refreshRate?.let(vm::setRefreshRate)
    }
    // 运行中保持亮屏，免得闪着闪着熄屏（熄屏就会退到后台、停止）
    KeepScreenOn(state.running)
    ImmersiveMode(state.running && state.source == StrobeSource.SCREEN)

    StrobeScreen(
        state = state,
        lampOn = lamp,
        onBack = nav::back,
        onToggle = vm::toggle,
        onStop = vm::stop,
        onStep = vm::step,
        onSelectSource = vm::selectSource,
        onCycleDuty = vm::cycleDuty,
        onConfirm = vm::confirm,
        onCancelConfirm = vm::cancelConfirm,
        onAskRpm = vm::askRpm,
        onRpm = vm::setRpm,
    )
}

/** 屏幕闪烁时隐藏状态栏和导航栏；停止或离开页面时恢复。 */
@Composable
private fun ImmersiveMode(enabled: Boolean) {
    val activity = LocalContext.current.findActivity() ?: return
    val view = LocalView.current
    DisposableEffect(activity, view, enabled) {
        if (!enabled) return@DisposableEffect onDispose { }
        val controller = WindowCompat.getInsetsController(activity.window, view)
        val previousBehavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = previousBehavior
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * 频闪仪页面（无状态）。
 *
 * @param lampOn 闪光灯此刻亮不亮；只在绘制阶段读，每个边沿只重画右上角的小灯，不重组页面。
 * @param onStop 立即停止：点页面空白处、按返回键、点全屏闪烁的任意处。
 */
@Composable
fun StrobeScreen(
    state: StrobeUiState,
    lampOn: State<Boolean>,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onStop: () -> Unit,
    onStep: (up: Boolean) -> Unit,
    onSelectSource: (StrobeSource) -> Unit,
    onCycleDuty: () -> Unit,
    onConfirm: () -> Unit,
    onCancelConfirm: () -> Unit,
    onAskRpm: (Boolean) -> Unit,
    onRpm: (Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val sources = stringArrayResource(R.array.strobe_sources)
    val flashRunning = state.running && state.source == StrobeSource.FLASH
    // 开始 / 停止各一下（按状态出：没开成不振，退到后台自动停下不振）
    ToggleHaptic(on = state.running, origin = "strobe")

    // 闪光灯模式运行中：按返回键先停止（再按一次才离开页面）
    BackHandler(enabled = flashRunning, onBack = onStop)

    ToolScaffold(
        title = stringResource(R.string.tool_strobe),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        // 运行中点页面空白处立即停止；按钮、步进器自己消费了点击，不会误停
        modifier = modifier.pointerInput(flashRunning) {
            if (flashRunning) detectTapGestures { onStop() }
        },
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.strobe_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.running) R.string.strobe_stop else R.string.strobe_start),
                        onClick = onToggle,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.running,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                    )
                },
                secondary = {
                    SecondaryActionButton(text = stringResource(R.string.strobe_match_rpm), onClick = { onAskRpm(true) })
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.strobe_info_title),
                closeContentDescription = stringResource(R.string.strobe_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.strobe_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.strobe_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.strobe_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.strobe_info_failure)),
                ),
            )
            if (state.askingConfirm) {
                StrobeSheet(
                    title = stringResource(R.string.strobe_confirm_title),
                    confirmText = stringResource(R.string.strobe_confirm_ok),
                    cancelText = stringResource(R.string.strobe_confirm_cancel),
                    onConfirm = onConfirm,
                    onCancel = onCancelConfirm,
                ) {
                    Text(stringResource(R.string.strobe_confirm_text), style = typography.body, color = colors.onInk)
                }
            }
            if (state.askingRpm) RpmSheet(currentHz = state.hz, onRpm = onRpm, onCancel = { onAskRpm(false) })
            if (state.running && state.source == StrobeSource.SCREEN) {
                ScreenStrobe(
                    hz = state.hz,
                    onFrames = StrobeMath.screenOnFrames(state.hz, state.duty, state.refreshHz),
                    onStop = onStop,
                )
            }
        },
    ) {
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                StatusChip(sources[state.source.ordinal])
                Spacer(Modifier.weight(1f))
                Lamp(lampOn = lampOn, running = state.running)
            }
            // 开不了闪光灯的原因、运行中「点空白处停止」的提示：各自连同上面的间距一起展开、收起。
            // 闪烁本身（右上角小灯、全屏闪烁）是功能，不加过渡
            FollowedBy(
                value = Unit.takeIf { flashRunning },
                gap = PanelGap,
                above = {
                    FollowedBy(
                        value = state.failure,
                        gap = PanelGap,
                        above = {
                            StepperRow(
                                value = StrobeMath.format(state.hz),
                                caption = stringResource(R.string.strobe_hz_caption, StrobeMath.rpm(state.hz)),
                                onDecrement = { onStep(false) },
                                onIncrement = { onStep(true) },
                                canDecrement = state.canDecrease,
                                canIncrement = state.canIncrease,
                                valueStyle = typography.readingStepperLarge,
                                captionColor = category.onContainerSecondary,
                                decrementContentDescription = stringResource(R.string.strobe_slower),
                                incrementContentDescription = stringResource(R.string.strobe_faster),
                            )
                        },
                    ) { f ->
                        Text(
                            stringResource(if (f == TorchFailure.IN_USE) R.string.strobe_failed_in_use else R.string.strobe_failed_other),
                            style = typography.bodyStrong,
                            color = colors.ink,
                        )
                    }
                },
            ) {
                Text(stringResource(R.string.strobe_stop_hint), style = typography.label, color = category.onContainerSecondary)
            }
        }
        ControlCard(title = stringResource(R.string.strobe_source_title)) {
            OptionGroup(
                labels = sources.toList(),
                selectedIndex = state.source.ordinal,
                onSelect = { onSelectSource(StrobeSource.entries[it]) },
                disabledIndices = if (state.hasFlash) emptySet() else setOf(StrobeSource.FLASH.ordinal),
            )
            if (!state.hasFlash) {
                Text(stringResource(R.string.strobe_no_flash), style = typography.label, color = colors.inkSecondary)
            }
        }
        val dutyPercent = (state.effectiveDuty * 100).roundToInt()
        val dutyDescription = stringResource(R.string.strobe_duty_description, dutyPercent)
        // 「已自动限速」「屏幕闪烁不均匀」两条说明由测到的上限、用户调的频率决定（不是跟着读数抖的门限）：
        // 各自连同上面的间距一起展开、收起；收起时画的是最后一次的文字
        val gap = ToolboxDimens.SectionGapCompact
        val autoLimited = if (state.autoLimited && state.source == StrobeSource.FLASH) {
            stringResource(R.string.strobe_auto_limited, StrobeMath.format(state.capHz))
        } else {
            null
        }
        val uneven = if (state.screenUneven) stringResource(R.string.strobe_screen_uneven, state.refreshHz.roundToInt()) else null
        val readings: @Composable () -> Unit = {
            StrobeReadings(state, dutyPercent, dutyDescription, onCycleDuty)
        }
        FollowedBy(
            value = uneven,
            gap = gap,
            above = { FollowedBy(value = autoLimited, gap = gap, above = readings) { NoteBar(text = it) } },
        ) { NoteBar(text = it) }
        NoteBar(text = stringResource(R.string.strobe_caution), label = stringResource(R.string.ui_note_caution), tone = NoteTone.Caution)
    }
}

/** 三格读数：占空比（可点，切换）、上限、周期。 */
@Composable
private fun StrobeReadings(state: StrobeUiState, dutyPercent: Int, dutyDescription: String, onCycleDuty: () -> Unit) {
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.strobe_duty),
            value = stringResource(R.string.strobe_duty_value, dutyPercent),
            size = ReadingCardSize.Small,
            caption = stringResource(R.string.strobe_duty_caption),
            onClick = onCycleDuty,
            modifier = Modifier.semantics { contentDescription = dutyDescription },
        )
        ReadingCard(
            label = stringResource(R.string.strobe_cap),
            value = when (state.source) {
                StrobeSource.FLASH -> stringResource(R.string.strobe_cap_value, StrobeMath.format(state.capHz))
                StrobeSource.SCREEN -> stringResource(R.string.strobe_cap_screen_value, StrobeMath.format(state.capHz))
            },
            size = ReadingCardSize.Small,
            caption = when {
                state.source == StrobeSource.SCREEN -> stringResource(R.string.strobe_cap_refresh, state.refreshHz.roundToInt())
                state.flashCapHz != null -> stringResource(R.string.strobe_cap_measured)
                else -> stringResource(R.string.strobe_cap_typical)
            },
        )
        ReadingCard(
            label = stringResource(R.string.strobe_period),
            value = StrobeMath.formatPeriod(state.hz),
            size = ReadingCardSize.Small,
        )
    }
}

/** 主读数区里各块之间的间距（同 [InstrumentPanel] 里给的 10 dp）。 */
private val PanelGap = 10.dp

/**
 * [above] 下面跟一块可有可无的内容（[value] 为 null 时没有）：出现、消失时连同间距 [gap] 一起展开、收起，
 * 外层列的固定间距不会跳。收起的过程中画的是最后一次的值。「减少动态效果」时直接出现、消失。
 */
@Composable
private fun <T : Any> FollowedBy(value: T?, gap: Dp, above: @Composable () -> Unit, below: @Composable (T) -> Unit) {
    val motion = ToolboxTheme.motion
    val last = remember { arrayOfNulls<Any>(1) }
    if (value != null) last[0] = value
    Column(Modifier.fillMaxWidth()) {
        above()
        AnimatedVisibility(visible = value != null, enter = motion.expandEnter(), exit = motion.collapseExit()) {
            @Suppress("UNCHECKED_CAST")
            val shown = last[0] as T?
            if (shown != null) {
                Column(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(gap))
                    below(shown)
                }
            }
        }
    }
}

/** 右上角的小灯：闪光灯模式跟着每个开关边沿亮灭（只重画，不重组）；屏幕模式运行中常亮。 */
@Composable
private fun Lamp(lampOn: State<Boolean>, running: Boolean) {
    val colors = ToolboxTheme.colors
    val description = stringResource(if (running) R.string.strobe_lamp_running else R.string.strobe_lamp_off)
    Canvas(
        Modifier
            .size(28.dp)
            .semantics { contentDescription = description },
    ) {
        drawCircle(if (lampOn.value) colors.onInk else colors.ink.copy(alpha = 0.18f))
    }
}

/**
 * 深色底部卡片（确认、输入转速），样式和说明卡一致。卡片外点一下、按返回键都等于取消；
 * 卡片后面的页面不响应点击。
 */
@Composable
private fun StrobeSheet(
    title: String,
    confirmText: String,
    cancelText: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    confirmEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val category = Category.LIGHT_COLOR.color
    val scroll = rememberScrollState()
    BackHandler(onBack = onCancel)
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .clearAndSetSemantics { }
                .pointerInput(onCancel) { detectTapGestures { onCancel() } },
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(12.dp)
                .fillMaxWidth()
                .clip(ToolboxTheme.shapes.sheet)
                .background(colors.ink)
                .pointerInput(Unit) { detectTapGestures { } }
                .semantics { paneTitle = title }
                .scrollEdgeFade(scroll, colors.ink)
                .verticalScroll(scroll)
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                title,
                style = ToolboxTheme.typography.sheetTitle,
                color = colors.onInk,
                modifier = Modifier.semantics { heading() },
            )
            content()
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap), verticalAlignment = Alignment.CenterVertically) {
                SecondaryActionButton(text = cancelText, onClick = onCancel)
                PrimaryActionButton(
                    text = confirmText,
                    onClick = onConfirm,
                    modifier = Modifier.weight(1f),
                    active = true,
                    activeContainerColor = category.container,
                    activeContentColor = colors.ink,
                    enabled = confirmEnabled,
                )
            }
        }
    }
}

/** 输入转速：只收数字和一个小数点。 */
@Composable
private fun RpmSheet(currentHz: Double, onRpm: (Double) -> Unit, onCancel: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = rememberTextFieldState(StrobeMath.rpm(currentHz).toString())
    val value = field.text.toString().toDoubleOrNull()?.takeIf { it > 0 }
    val focus = remember { FocusRequester() }
    val description = stringResource(R.string.strobe_rpm_field)
    LaunchedEffect(Unit) { focus.requestFocus() }
    StrobeSheet(
        title = stringResource(R.string.strobe_rpm_title),
        confirmText = stringResource(R.string.strobe_rpm_ok),
        cancelText = stringResource(R.string.strobe_rpm_cancel),
        onConfirm = { value?.let(onRpm) },
        onCancel = onCancel,
        confirmEnabled = value != null,
    ) {
        Text(stringResource(R.string.strobe_rpm_text), style = typography.body, color = colors.onInk)
        Box(
            Modifier
                .fillMaxWidth()
                .clip(ToolboxTheme.shapes.card)
                .background(colors.card)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            if (field.text.isEmpty()) {
                Text(stringResource(R.string.strobe_rpm_hint), style = typography.cardTitle, color = colors.inkSecondary)
            }
            BasicTextField(
                state = field,
                inputTransformation = RpmInputTransformation,
                textStyle = typography.cardTitle.copy(color = colors.ink),
                lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(colors.ink),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                onKeyboardAction = { value?.let(onRpm) },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    .semantics { contentDescription = description },
            )
        }
        Text(stringResource(R.string.strobe_rpm_range), style = typography.label, color = colors.onInkSecondary)
    }
}

private object RpmInputTransformation : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = buildString {
            var dot = false
            for (c in original) {
                when {
                    c.isDigit() -> append(c)
                    c == '.' && !dot -> {
                        dot = true
                        append(c)
                    }
                }
            }
        }.take(RPM_MAX_LENGTH)
        if (clean != original) replace(0, length, clean)
    }
}

private const val RPM_MAX_LENGTH = 7

/**
 * 屏幕频闪：全屏黑白，跟着垂直同步一帧一帧决定亮还是暗（[ScreenStrobeClock]）。
 * 颜色只在绘制阶段读，每帧只重画这一块。点任意处、按返回键立即停止。
 */
@Composable
private fun ScreenStrobe(hz: Double, onFrames: Int, onStop: () -> Unit) {
    BackHandler(onBack = onStop)
    var on by remember { mutableStateOf(false) }
    LaunchedEffect(hz, onFrames) {
        val clock = ScreenStrobeClock(hz, onFrames)
        while (true) {
            withFrameNanos { t -> on = clock.isOn(t) }
        }
    }
    var hint by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(HINT_MILLIS)
        hint = false
    }
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val stopLabel = stringResource(R.string.strobe_stop)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind { drawRect(if (on) Color.White else Color.Black) }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClickLabel = stopLabel,
                onClick = onStop,
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(20.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        // 提示放在深色小胶囊里，黑白交替时都看得清
        AnimatedVisibility(visible = hint, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
            Text(
                stringResource(R.string.strobe_screen_stop),
                style = ToolboxTheme.typography.sectionLabel,
                color = colors.onInk,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(bottom = 24.dp)
                    .clip(ToolboxTheme.shapes.pill)
                    .background(colors.ink)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

private const val HINT_MILLIS = 3_000L

// ── 预览 ──

@Composable
private fun StrobePreviewFrame(state: StrobeUiState, lamp: Boolean = false) {
    ToolboxTheme(reducedMotion = true) {
        StrobeScreen(
            state = state,
            lampOn = remember { mutableStateOf(lamp) },
            onBack = {},
            onToggle = {},
            onStop = {},
            onStep = {},
            onSelectSource = {},
            onCycleDuty = {},
            onConfirm = {},
            onCancelConfirm = {},
            onAskRpm = {},
            onRpm = {},
        )
    }
}

@Preview(name = "闪光灯 · 12 Hz", widthDp = 390, heightDp = 844)
@Composable
private fun StrobeIdlePreview() = StrobePreviewFrame(StrobeUiState())

@Preview(name = "闪光灯 · 运行中 · 已自动限速", widthDp = 390, heightDp = 844)
@Composable
private fun StrobeRunningPreview() = StrobePreviewFrame(
    StrobeUiState(hz = 11.5, running = true, confirmed = true, flashCapHz = 11.5, autoLimited = true),
    lamp = true,
)

@Preview(name = "屏幕 · 超过刷新率一半 · 360 dp 大字", widthDp = 360, heightDp = 740, fontScale = 1.3f)
@Composable
private fun StrobeScreenSourcePreview() = StrobePreviewFrame(
    StrobeUiState(hasFlash = false, source = StrobeSource.SCREEN, hz = 45.0, dutyIndex = 1),
)

@Preview(name = "开始前确认", widthDp = 390, heightDp = 844)
@Composable
private fun StrobeConfirmPreview() = StrobePreviewFrame(StrobeUiState(askingConfirm = true))

@Preview(name = "对准转速", widthDp = 390, heightDp = 844)
@Composable
private fun StrobeRpmPreview() = StrobePreviewFrame(StrobeUiState(askingRpm = true))
