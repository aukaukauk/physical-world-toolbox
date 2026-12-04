package dev.toolbox.feature.tonegen

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.AudioPageEffects
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.message
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.scrollEdgeFade
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberLoopProgress

/** 音调发生器入口。签名固定，导航图直接调用。 */
@Composable
fun ToneGenRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel { ToneGenViewModel(context) }
    // 转场走完再订阅：输出路由的监听不在页面展开的中途注册（转场中画初始状态，布局和之后一样）
    val state by vm.state.collectAsStateWhenSettled()
    AudioPageEffects(playing = state.playing, onStop = vm::stop)
    ToneGenScreen(
        state = state,
        onBack = nav::back,
        onToggle = vm::toggle,
        onStep = vm::step,
        onA4 = vm::resetToA4,
        onSelectWaveform = vm::selectWaveform,
        onStepLevel = vm::stepLevel,
        onAskFrequency = vm::askFrequency,
        onEnterHz = vm::enterHz,
    )
}

/** 音调发生器页面（无状态）。 */
@Composable
fun ToneGenScreen(
    state: ToneGenUiState,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onStep: (up: Boolean) -> Unit,
    onA4: () -> Unit,
    onSelectWaveform: (Waveform) -> Unit,
    onStepLevel: (up: Boolean) -> Unit,
    onAskFrequency: (Boolean) -> Unit,
    onEnterHz: (Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 开始 / 停止发声各一下，按状态出
    ToggleHaptic(on = state.playing, origin = "tonegen")
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val waveforms = stringArrayResource(R.array.tonegen_waveforms)
    val waveformNames = stringArrayResource(R.array.tonegen_waveform_names)
    val missing = stringResource(R.string.value_missing)
    val note = state.note
    ToolScaffold(
        title = stringResource(R.string.tool_tone_generator),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.tonegen_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.playing) R.string.tonegen_stop else R.string.tonegen_play),
                        onClick = onToggle,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.playing,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                    )
                },
                secondary = { SecondaryActionButton(text = stringResource(R.string.tonegen_a4), onClick = onA4) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.tonegen_info_title),
                closeContentDescription = stringResource(R.string.tonegen_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.tonegen_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.tonegen_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.tonegen_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.tonegen_info_failure)),
                ),
            )
            if (state.settings.askingFrequency) {
                FrequencySheet(currentHz = state.hz, onEnter = onEnterHz, onCancel = { onAskFrequency(false) })
            }
        },
    ) {
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                StatusChip(waveformNames[state.settings.waveform.ordinal])
                Spacer(Modifier.weight(1f))
                SmallPillButton(text = stringResource(R.string.tonegen_type), onClick = { onAskFrequency(true) })
            }
            StepperRow(
                value = ToneMath.formatHz(state.hz),
                caption = when {
                    note == null -> stringResource(R.string.tonegen_caption, missing)
                    note.cents == 0 -> stringResource(R.string.tonegen_caption, note.label)
                    else -> stringResource(R.string.tonegen_caption_cents, note.label, ToneMath.formatCents(note.cents))
                },
                onDecrement = { onStep(false) },
                onIncrement = { onStep(true) },
                canDecrement = state.canStepDown,
                canIncrement = state.canStepUp,
                valueStyle = typography.readingStepperLarge,
                captionColor = category.onContainerSecondary,
                decrementContentDescription = stringResource(R.string.tonegen_lower),
                incrementContentDescription = stringResource(R.string.tonegen_higher),
            )
            // 停下的原因（耳机拔出等）连同上面的间距一起展开、收起
            FollowedBy(
                value = state.stopReason?.message,
                gap = PanelGap,
                above = { WaveformPicture(state.settings.waveform, moving = state.playing) },
            ) {
                Text(stringResource(it), style = typography.bodyStrong, color = colors.ink)
            }
        }
        ControlCard(title = stringResource(R.string.tonegen_waveform_title)) {
            OptionGroup(
                labels = waveforms.toList(),
                selectedIndex = state.settings.waveform.ordinal,
                onSelect = { onSelectWaveform(Waveform.entries[it]) },
            )
        }
        ControlCard(title = stringResource(R.string.tonegen_level_title)) {
            StepperRow(
                value = AudioLevel.formatDb(state.settings.levelDb),
                caption = stringResource(R.string.tonegen_level_caption),
                onDecrement = { onStepLevel(false) },
                onIncrement = { onStepLevel(true) },
                canDecrement = state.canLevelDown,
                canIncrement = state.canLevelUp,
                decrementContentDescription = stringResource(R.string.tonegen_level_lower),
                incrementContentDescription = stringResource(R.string.tonegen_level_higher),
            )
        }
        // 提醒由用户改的频率、电平和输出路由决定（不是跟着读数抖的门限）：每条连同上面的间距一起展开、收起，
        // 顺序和 [ToneMath.warnings] 一样按枚举顺序
        val warnings = state.warnings
        Column(Modifier.fillMaxWidth()) {
            ReadingCardRow {
                ReadingCard(stringResource(R.string.tonegen_note), note?.label ?: missing, size = ReadingCardSize.Small)
                ReadingCard(stringResource(R.string.tonegen_period), ToneMath.formatPeriod(state.hz), size = ReadingCardSize.Small)
                ReadingCard(
                    stringResource(R.string.tonegen_output),
                    stringResource(state.route.label),
                    size = ReadingCardSize.Small,
                    numeric = false,
                )
            }
            ToneWarning.entries.forEach { warning ->
                FollowedBy(value = warning.takeIf { it in warnings }, gap = ToolboxDimens.SectionGapCompact, above = {}) {
                    NoteBar(
                        text = stringResource(
                            when (it) {
                                ToneWarning.HIGH_FREQUENCY -> R.string.tonegen_warn_high
                                ToneWarning.LOW_ON_SPEAKER -> R.string.tonegen_warn_low
                                ToneWarning.LOUD -> R.string.tonegen_warn_loud
                            },
                        ),
                        label = stringResource(R.string.ui_note_caution),
                    )
                }
            }
        }
        NoteBar(
            text = stringResource(R.string.tonegen_caution),
            label = stringResource(R.string.ui_note_caution),
            tone = NoteTone.Caution,
        )
    }
}

/**
 * 主读数区里的波形示意（不是实测的波形）：两个半周期的理想波形，ink 色 3 dp 线。
 * 在放的时候慢慢往左走（循环动画，「减少动态效果」时静止）；位移只在绘制阶段读。读屏跳过。
 */
@Composable
private fun WaveformPicture(waveform: Waveform, moving: Boolean) {
    val ink = ToolboxTheme.colors.ink
    val progress = if (moving) rememberLoopProgress(WAVE_LOOP_MILLIS) else null
    val path = remember { Path() }
    // 线型每帧都一样，按像素宽记住，不在绘制里每帧新建
    val strokePx = with(LocalDensity.current) { 3.dp.toPx() }
    val line = remember(strokePx) { Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(80.dp)
            .clearAndSetSemantics { },
    ) {
        val stroke = line.width
        val top = stroke
        val amplitude = (size.height - 2 * stroke) / 2
        val mid = top + amplitude
        val shift = progress?.value?.toDouble() ?: 0.0
        val steps = 240
        path.reset()
        for (i in 0..steps) {
            val x = size.width * i / steps
            val phase = i.toDouble() / steps * WAVE_PERIODS + shift
            val y = mid - amplitude * ToneMath.shape(waveform, phase).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, ink, style = line)
    }
}

/** 主读数区里各块之间的间距。 */
private val PanelGap = 12.dp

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

private const val WAVE_PERIODS = 3.0
private const val WAVE_LOOP_MILLIS = 1_500

/**
 * 键入频率：深色底部卡片，样式和说明卡一致。卡片外点一下、按返回键都等于取消。
 * 只收数字和一个小数点；不在 20–20000 Hz 时「确定」不可点。
 */
@Composable
private fun FrequencySheet(currentHz: Double, onEnter: (Double) -> Unit, onCancel: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val category = Category.SOUND.color
    // 当前频率整段选中：直接打字就替换掉，不会接在「440.0」后面
    val field = ToneMath.formatHz(currentHz).let { rememberTextFieldState(it, TextRange(0, it.length)) }
    val value = ToneMath.parseHz(field.text.toString())
    val focus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    val title = stringResource(R.string.tonegen_entry_title)
    val description = stringResource(R.string.tonegen_entry_field)
    LaunchedEffect(Unit) { focus.requestFocus() }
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
            Text(title, style = typography.sheetTitle, color = colors.onInk, modifier = Modifier.semantics { heading() })
            Text(stringResource(R.string.tonegen_entry_text), style = typography.body, color = colors.onInk)
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(ToolboxTheme.shapes.card)
                    .background(colors.card)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                if (field.text.isEmpty()) {
                    Text(stringResource(R.string.tonegen_entry_hint), style = typography.cardTitle, color = colors.inkSecondary)
                }
                BasicTextField(
                    state = field,
                    inputTransformation = DecimalInput,
                    textStyle = typography.cardTitle.copy(color = colors.ink),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    cursorBrush = SolidColor(colors.ink),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    onKeyboardAction = { value?.let(onEnter) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focus)
                        .semantics { contentDescription = description },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap), verticalAlignment = Alignment.CenterVertically) {
                SecondaryActionButton(text = stringResource(R.string.tonegen_entry_cancel), onClick = onCancel)
                PrimaryActionButton(
                    text = stringResource(R.string.tonegen_entry_ok),
                    onClick = { value?.let(onEnter) },
                    modifier = Modifier.weight(1f),
                    active = true,
                    activeContainerColor = category.container,
                    activeContentColor = colors.ink,
                    enabled = value != null,
                )
            }
        }
    }
}

/** 只留数字和第一个小数点，最多 7 个字符（「20000.0」）。 */
private object DecimalInput : InputTransformation {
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
        }.take(MAX_LENGTH)
        if (clean != original) replace(0, length, clean)
    }

    private const val MAX_LENGTH = 7
}

// ── 预览 ──

@Composable
private fun TonePreview(state: ToneGenUiState) {
    ToolboxTheme(reducedMotion = true) {
        ToneGenScreen(state, {}, {}, {}, {}, {}, {}, {}, {})
    }
}

@Preview(name = "音调 · A4", widthDp = 390, heightDp = 844)
@Composable
private fun ToneIdlePreview() = TonePreview(ToneGenUiState())

@Preview(name = "音调 · 播放中 · 方波 · 高频", widthDp = 390, heightDp = 844)
@Composable
private fun TonePlayingPreview() = TonePreview(
    ToneGenUiState(
        settings = ToneSettings(hz = 12_345.6, waveform = Waveform.SQUARE, levelDb = -3),
        playing = true,
        route = OutputRoute.WIRED,
    ),
)

@Preview(name = "音调 · 低频 · 耳机拔出 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun ToneNarrowPreview() = TonePreview(
    ToneGenUiState(settings = ToneSettings(hz = 61.7), stopReason = StopReason.BECOMING_NOISY),
)

@Preview(name = "音调 · 输入频率", widthDp = 390, heightDp = 844)
@Composable
private fun ToneEntryPreview() = TonePreview(ToneGenUiState(settings = ToneSettings(askingFrequency = true)))
