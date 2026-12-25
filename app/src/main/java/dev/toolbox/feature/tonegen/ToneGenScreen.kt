package dev.toolbox.feature.tonegen

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import dev.toolbox.ui.components.EditableHeroReading
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NumberEntry
import dev.toolbox.ui.components.NumberPadBar
import dev.toolbox.ui.components.NumberPadState
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PadPrimary
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberNumberPadState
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
        onSelectWaveform = vm::selectWaveform,
        onStepLevel = vm::stepLevel,
        onEnterHz = vm::enterHz,
        onEnterLevel = vm::enterLevel,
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
    onEnterHz: (Double) -> Unit,
    onEnterLevel: (Int) -> Unit,
    modifier: Modifier = Modifier,
    pad: NumberPadState = rememberNumberPadState(),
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
                state = pad,
                primary = PadPrimary(
                    text = stringResource(if (state.playing) R.string.tonegen_stop else R.string.tonegen_play),
                    onClick = onToggle,
                    active = state.playing,
                    activeContainerColor = category.container,
                    activeContentColor = colors.ink,
                ),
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
        },
    ) {
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // 点一下频率直接输入：最多一位小数，按「完成」时夹到 20–20000 Hz
            EditableHeroReading(
                value = ToneMath.formatHz(state.hz),
                unit = stringResource(R.string.tonegen_hz),
                entry = pad.entryFor(ToneField.HZ),
                onEdit = {
                    pad.open(ToneField.HZ, NumberEntry(ToneMath.formatHz(state.hz), maxDecimals = 1)) { typed ->
                        ToneMath.parseHz(typed.text)?.let(onEnterHz)
                    }
                },
                description = stringResource(R.string.tonegen_entry_field),
                style = typography.readingPanelCompact,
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
        // 「+」「−」按半音走，中间写音名；不在半音上时下面写差多少音分
        ControlCard(description = stringResource(R.string.tonegen_note)) {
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
        ControlCard(description = stringResource(R.string.tonegen_waveform_title)) {
            OptionGroup(
                labels = waveforms.toList(),
                selectedIndex = state.settings.waveform.ordinal,
                onSelect = { onSelectWaveform(Waveform.entries[it]) },
            )
        }
        ControlCard(description = stringResource(R.string.tonegen_level_title)) {
            StepperRow(
                value = AudioLevel.formatDb(state.settings.levelDb),
                caption = null,
                onDecrement = { onStepLevel(false) },
                onIncrement = { onStepLevel(true) },
                canDecrement = state.canLevelDown,
                canIncrement = state.canLevelUp,
                decrementContentDescription = stringResource(R.string.tonegen_level_lower),
                incrementContentDescription = stringResource(R.string.tonegen_level_higher),
                entry = pad.entryFor(ToneField.LEVEL),
                entryUnit = AudioLevel.UNIT,
                onValueClick = {
                    pad.open(ToneField.LEVEL, levelEntry(state.settings.levelDb)) { typed ->
                        typed.value?.let { onEnterLevel(AudioLevel.clampDb(it)) }
                    }
                },
            )
        }
        val output = state.shownRoute?.let { stringResource(it.label) }.orEmpty()
        ReadingCardRow {
            ReadingCard(stringResource(R.string.tonegen_period), ToneMath.formatPeriod(state.hz), size = ReadingCardSize.Small)
            ReadingCard(
                stringResource(R.string.tonegen_output),
                output,
                size = ReadingCardSize.Small,
                numeric = false,
                valueKind = output,
            )
        }
    }
}

/**
 * 主读数区里的波形示意（不是实测的波形）：两个半周期的理想波形，ink 色 3 dp 线。
 * 在放的时候慢慢往左走（循环动画，「减少动态效果」时静止），停下时停在原处；位移只在绘制阶段读。读屏跳过。
 * 换波形时从旧的形状变到新的。
 */
@Composable
private fun WaveformPicture(waveform: Waveform, moving: Boolean) {
    val ink = ToolboxTheme.colors.ink
    val motion = ToolboxTheme.motion
    val progress = if (moving) rememberLoopProgress(WAVE_LOOP_MILLIS) else null
    // 上一次画到的位移：停下、再开始都从这里接着，不跳回开头。只在绘制阶段写，不是状态
    val lastShift = remember { DoubleArray(1) }
    val startShift = remember(moving) { lastShift[0] }
    // 每种波形占多少，加起来总是 1
    val weights = Waveform.entries.map {
        animateFloatAsState(if (it == waveform) 1f else 0f, motion.stateChange(), label = "tonegen-waveform")
    }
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
        val shift = startShift + (progress?.value ?: 0f)
        lastShift[0] = shift % 1.0
        val steps = 240
        path.reset()
        for (i in 0..steps) {
            val x = size.width * i / steps
            val phase = i.toDouble() / steps * WAVE_PERIODS + shift
            var level = 0f
            for (k in weights.indices) {
                val weight = weights[k].value
                if (weight != 0f) level += weight * ToneMath.shape(Waveform.entries[k], phase).toFloat()
            }
            val y = mid - amplitude * level
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, ink, style = line)
    }
}

/** 主读数区里各块之间的间距。 */
private val PanelGap = 12.dp

private const val WAVE_PERIODS = 3.0
private const val WAVE_LOOP_MILLIS = 1_500

/** 页面上可以点开直接输入的两个数。 */
private enum class ToneField { HZ, LEVEL }

/** 电平从现在的值开始输入：整数，固定为负（输「20」就是 −20 dB）。 */
private fun levelEntry(db: Int): NumberEntry =
    NumberEntry.of(db.toString(), AudioLevel.MIN_DB.toDouble(), AudioLevel.MAX_DB.toDouble(), maxLength = 2)

// ── 预览 ──

@Composable
private fun TonePreview(state: ToneGenUiState, pad: NumberPadState = NumberPadState()) {
    ToolboxTheme(reducedMotion = true) {
        ToneGenScreen(state, {}, {}, {}, {}, {}, {}, {}, pad = pad)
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
    ToneGenUiState(),
    NumberPadState(ToneField.HZ, NumberEntry("440.0", maxDecimals = 1)),
)

@Preview(name = "音调 · 正在输入 · 播放中", widthDp = 390, heightDp = 844)
@Composable
private fun ToneTypingPreview() = TonePreview(
    ToneGenUiState(playing = true),
    NumberPadState(ToneField.HZ, NumberEntry("523", fresh = false, maxDecimals = 1)),
)

@Preview(name = "音调 · 输到最长 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun ToneEntryNarrowPreview() = TonePreview(
    ToneGenUiState(settings = ToneSettings(hz = 61.7)),
    NumberPadState(ToneField.HZ, NumberEntry("15000.5", fresh = false, maxDecimals = 1)),
)

@Preview(name = "音调 · 正在输入电平", widthDp = 390, heightDp = 844)
@Composable
private fun ToneLevelEntryPreview() = TonePreview(
    ToneGenUiState(),
    NumberPadState(ToneField.LEVEL, levelEntry(-12).digit(2)),
)
