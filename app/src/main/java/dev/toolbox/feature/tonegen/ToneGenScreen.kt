package dev.toolbox.feature.tonegen

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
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
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NumberEntry
import dev.toolbox.ui.components.NumberPadBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberLoopProgress
import kotlin.math.min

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
        onSelectWaveform = vm::selectWaveform,
        onStepLevel = vm::stepLevel,
        onEditFrequency = vm::startEntry,
        onEntry = vm::typeEntry,
        onFinishEntry = vm::finishEntry,
        onCancelEntry = vm::cancelEntry,
    )
}

/** 音调发生器页面（无状态）。 */
@Composable
fun ToneGenScreen(
    state: ToneGenUiState,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onStep: (up: Boolean) -> Unit,
    onSelectWaveform: (Waveform) -> Unit,
    onStepLevel: (up: Boolean) -> Unit,
    onEditFrequency: () -> Unit,
    onEntry: (NumberEntry) -> Unit,
    onFinishEntry: () -> Unit,
    onCancelEntry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 开始 / 停止发声各一下，按状态出
    ToggleHaptic(on = state.playing, origin = "tonegen")
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val waveforms = stringArrayResource(R.array.tonegen_waveforms)
    val missing = stringResource(R.string.value_missing)
    val note = state.note
    // 正在改频率：读数原位变成输入，底部换成数字键盘；返回键放弃这次输入
    val entry = state.settings.entry
    val editing = entry != null
    BackHandler(enabled = editing, onBack = onCancelEntry)
    ToolScaffold(
        title = stringResource(R.string.tool_tone_generator),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.tonegen_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            NumberPadBar(
                open = editing,
                onDigit = { d -> entry?.let { onEntry(it.digit(d)) } },
                onBack = { entry?.let { onEntry(it.back()) } },
                onDot = { entry?.let { onEntry(it.dot()) } },
            ) {
                // 改频率时主按钮是「完成」，旁边多一个「取消」；同一个调用点，按钮照常变形、滑入
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(
                                when {
                                    editing -> R.string.ui_pad_done
                                    state.playing -> R.string.tonegen_stop
                                    else -> R.string.tonegen_play
                                },
                            ),
                            onClick = if (editing) onFinishEntry else onToggle,
                            modifier = Modifier.fillMaxWidth(),
                            active = state.playing && !editing,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            textKey = if (editing) "done" else state.playing,
                        )
                    },
                    secondary = if (editing) {
                        { SecondaryActionButton(text = stringResource(R.string.ui_pad_cancel), onClick = onCancelEntry) }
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
                title = stringResource(R.string.tonegen_info_title),
                closeContentDescription = stringResource(R.string.tonegen_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.tonegen_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.tonegen_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.tonegen_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.tonegen_info_failure)),
                ),
            )
        },
    ) {
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FrequencyReading(hz = state.hz, entry = entry, onEdit = onEditFrequency)
            // 停下的原因（耳机拔出等）连同上面的间距一起展开、收起
            FollowedBy(
                value = state.stopReason?.message,
                gap = PanelGap,
                above = { WaveformPicture(state.settings.waveform, moving = state.playing) },
            ) {
                Text(stringResource(it), style = typography.bodyStrong, color = colors.ink)
            }
        }
        // 「+」「−」按半音走，中间写音名；不在半音上时下面写差多少音分
        ControlCard(title = stringResource(R.string.tonegen_note)) {
            StepperRow(
                value = note?.label ?: missing,
                caption = note?.cents?.takeIf { it != 0 }?.let { stringResource(R.string.tonegen_cents, ToneMath.formatCents(it)) },
                onDecrement = { onStep(false) },
                onIncrement = { onStep(true) },
                canDecrement = state.canStepDown,
                canIncrement = state.canStepUp,
                decrementContentDescription = stringResource(R.string.tonegen_lower),
                incrementContentDescription = stringResource(R.string.tonegen_higher),
            )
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
                caption = null,
                onDecrement = { onStepLevel(false) },
                onIncrement = { onStepLevel(true) },
                canDecrement = state.canLevelDown,
                canIncrement = state.canLevelUp,
                decrementContentDescription = stringResource(R.string.tonegen_level_lower),
                incrementContentDescription = stringResource(R.string.tonegen_level_higher),
            )
        }
        ReadingCardRow {
            ReadingCard(stringResource(R.string.tonegen_period), ToneMath.formatPeriod(state.hz), size = ReadingCardSize.Small)
            ReadingCard(
                stringResource(R.string.tonegen_output),
                stringResource(state.route.label),
                size = ReadingCardSize.Small,
                numeric = false,
            )
        }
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

private const val WAVE_PERIODS = 3.0
private const val WAVE_LOOP_MILLIS = 1_500

/**
 * 主读数区里的频率。平时是「440.0 Hz」，点一下原位变成输入：数字后面垫一块浅底，底部出数字键盘（[NumberPadBar]）。
 *
 * 数字的位置、字号、行高在两种状态下都一样（同一个 [NumericText]），下面的波形不动；浅底只包数字，
 * 单位在浅底外面，往右让开一点（间距过渡）。刚点开时原来的值整段标成选中，第一下按键直接替换；
 * 之后数字末尾一根闪动的光标（「减少动态效果」时不闪）。读屏念「正在输入频率」和已经输入的字符。
 *
 * @param entry 正在输入的字符；为 null 是平时。
 */
@Composable
private fun FrequencyReading(hz: Double, entry: NumberEntry?, onEdit: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val editing = entry != null
    val value = entry?.text ?: ToneMath.formatHz(hz)
    val selected = entry?.fresh == true
    val description = stringResource(R.string.tonegen_entry_field)
    // 浅底的深浅、数字和单位的间距：进出输入状态时过渡；深浅在绘制阶段读
    val box = animateFloatAsState(if (editing) 1f else 0f, motion.stateChange(), label = "entry-box")
    val gap by animateDpAsState(if (editing) EditingUnitGap else UnitGap, motion.stateChange(), label = "entry-gap")
    val blink = if (editing && !selected) rememberLoopProgress(CARET_BLINK_MILLIS) else null
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (editing) {
                    Modifier.clearAndSetSemantics {
                        contentDescription = description
                        stateDescription = value
                        liveRegion = LiveRegionMode.Polite
                    }
                } else {
                    Modifier
                        .clip(ToolboxTheme.shapes.swatch)
                        .clickable(onClickLabel = stringResource(R.string.tonegen_type), role = Role.Button, onClick = onEdit)
                },
            ),
    ) {
        NumericText(
            text = value,
            style = typography.readingPanelCompact,
            color = colors.ink,
            keepLineHeight = true,
            modifier = Modifier
                .weight(1f, fill = false)
                .alignByBaseline()
                .drawWithContent {
                    val shown = box.value
                    if (shown > 0f) {
                        // 浅底：左右各比数字宽出一圈，右边再给光标留一点；上下比这一行高出一圈
                        drawRoundRect(
                            color = colors.ink,
                            topLeft = Offset(-BoxSide.toPx(), -BoxSpill.toPx()),
                            size = Size(size.width + CaretRoom.toPx() + 2 * BoxSide.toPx(), size.height + 2 * BoxSpill.toPx()),
                            cornerRadius = CornerRadius(BoxCorner.toPx()),
                            alpha = BOX_ALPHA * shown,
                        )
                    }
                    if (selected && size.width > 0f) {
                        // 整段选中：第一下按键会把它换掉
                        drawRoundRect(
                            color = colors.ink,
                            topLeft = Offset(-SelectionGrow.toPx(), -SelectionGrow.toPx()),
                            size = Size(size.width + 2 * SelectionGrow.toPx(), size.height + 2 * SelectionGrow.toPx()),
                            cornerRadius = CornerRadius(SelectionCorner.toPx()),
                            alpha = SELECTION_ALPHA,
                        )
                    }
                    drawContent()
                    if (editing && !selected && (blink?.value ?: 0f) < 0.5f) {
                        val x = if (size.width > 0f) size.width + CaretLead.toPx() else 0f
                        drawRect(colors.ink, topLeft = Offset(x, 0f), size = Size(CaretWidth.toPx(), size.height))
                    }
                }
                // 全删掉以后浅底也不缩成一条缝
                .widthIn(min = if (editing && value.isEmpty()) EmptyWidth else 0.dp),
        )
        Spacer(Modifier.width(gap))
        Text(
            text = stringResource(R.string.tonegen_hz),
            style = typography.unitLarge,
            color = colors.ink,
            maxLines = 1,
            modifier = Modifier.alignByBaseline(),
        )
    }
}

/** 数字和单位之间的间距，和 [dev.toolbox.ui.components.HeroReading] 一样。 */
private val UnitGap = 8.dp

/** 浅底左右比数字宽出多少、上下比这一行高出多少。 */
private val BoxSide = 8.dp
private val BoxSpill = 8.dp
private val BoxCorner = 14.dp

/** 浅底右边给光标留的宽度。 */
private val CaretRoom = 8.dp

/** 光标离最后一位数字多远、多粗。 */
private val CaretLead = 3.dp
private val CaretWidth = 3.dp

/** 输入时单位离数字多远：浅底伸出去的那一截（[CaretRoom] + [BoxSide]）再加平时的间距。 */
private val EditingUnitGap = CaretRoom + BoxSide + UnitGap

/** 全删掉以后数字那一格留多宽。 */
private val EmptyWidth = 40.dp

/** 「选中」那一块比数字大出多少。 */
private val SelectionGrow = 3.dp
private val SelectionCorner = 8.dp

private const val BOX_ALPHA = 0.08f
private const val SELECTION_ALPHA = 0.16f
private const val CARET_BLINK_MILLIS = 1_000

// ── 预览 ──

@Composable
private fun TonePreview(state: ToneGenUiState) {
    ToolboxTheme(reducedMotion = true) {
        ToneGenScreen(state, {}, {}, {}, {}, {}, {}, {}, {}, {})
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

@Preview(name = "音调 · 刚点开频率", widthDp = 390, heightDp = 844)
@Composable
private fun ToneEntryPreview() = TonePreview(
    ToneGenUiState(settings = ToneSettings(entry = NumberEntry("440.0", maxDecimals = 1))),
)

@Preview(name = "音调 · 正在输入 · 播放中", widthDp = 390, heightDp = 844)
@Composable
private fun ToneTypingPreview() = TonePreview(
    ToneGenUiState(settings = ToneSettings(entry = NumberEntry("523", fresh = false, maxDecimals = 1)), playing = true),
)

@Preview(name = "音调 · 输到最长 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun ToneEntryNarrowPreview() = TonePreview(
    ToneGenUiState(settings = ToneSettings(hz = 61.7, entry = NumberEntry("15000.5", fresh = false, maxDecimals = 1))),
)
