package dev.toolbox.feature.metronome

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.AudioPageEffects
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.message
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.NumberEntry
import dev.toolbox.ui.components.NumberPadBar
import dev.toolbox.ui.components.NumberPadState
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.OptionCard
import dev.toolbox.ui.components.OptionLine
import dev.toolbox.ui.components.PadPrimary
import dev.toolbox.ui.components.PadSecondary
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberNumberPadState
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest

/** 节拍器入口。签名固定，导航图直接调用。 */
@Composable
fun MetronomeRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel { MetronomeViewModel(context, hasSpeaker = it.hardware.has(Hardware.SPEAKER), options = it.options.of(ToolId.METRONOME)) }
    val state by vm.state.collectAsStateWithLifecycle()
    AudioPageEffects(playing = state.running, onStop = vm::stop)

    // 指示灯：按此刻放出来的帧号查是第几拍，变了才更新。快到下一拍时每帧查一次，两拍之间灯不会变，不醒。
    // 只有圆点在绘制时读，页面不跟着每拍重组
    var beat by remember { mutableStateOf<BeatIndicator?>(null) }
    LaunchedEffect(vm, state.running) {
        beat = null
        if (!state.running) return@LaunchedEffect
        while (true) {
            val now = withFrameNanos { t ->
                val next = vm.beatAt(t)
                if (next != beat) beat = next
                t
            }
            vm.awaitNextBeat(now)
        }
    }

    MetronomeScreen(
        state = state,
        beat = { beat },
        onBack = nav::back,
        onToggle = vm::toggle,
        onStep = vm::step,
        onEnterBpm = vm::enterBpm,
        onSelectMeter = vm::selectMeter,
        onSelectOutput = vm::selectOutput,
        onTap = vm::tap,
    )
}

/**
 * 节拍器页面（无状态）。[beat] 读出指示灯此刻亮第几拍；没在跑时为 null。
 * 传读取函数：每拍只重画指示灯那几个圆点，页面不重组。
 */
@Composable
fun MetronomeScreen(
    state: MetronomeUiState,
    beat: () -> BeatIndicator?,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onStep: (up: Boolean) -> Unit,
    onSelectMeter: (Meter) -> Unit,
    onSelectOutput: (BeatOutput) -> Unit,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    onEnterBpm: (Int) -> Unit = {},
    pad: NumberPadState = rememberNumberPadState(),
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val tempoNames = stringArrayResource(R.array.metronome_tempo_names)
    val meters = stringArrayResource(R.array.metronome_meters)
    val outputNames = stringArrayResource(R.array.metronome_outputs)
    val settings = state.settings
    ToolScaffold(
        title = stringResource(R.string.tool_metronome),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.metronome_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            NumberPadBar(
                state = pad,
                primary = PadPrimary(
                    text = stringResource(if (state.running) R.string.metronome_stop else R.string.metronome_start),
                    onClick = onToggle,
                    active = state.running,
                    activeContainerColor = category.container,
                    activeContentColor = colors.ink,
                ),
                secondary = PadSecondary(text = stringResource(R.string.metronome_tap), onClick = onTap),
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.metronome_info_title),
                closeContentDescription = stringResource(R.string.metronome_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.metronome_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.metronome_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.metronome_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.metronome_info_failure)),
                ),
            )
        },
    ) {
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StepperRow(
                value = settings.bpm.toString(),
                caption = stringResource(R.string.metronome_caption, tempoNames[MetronomeMath.tempoIndex(settings.bpm)]),
                onDecrement = { onStep(false) },
                onIncrement = { onStep(true) },
                canDecrement = state.canSlower,
                canIncrement = state.canFaster,
                valueStyle = typography.readingStepperLarge,
                captionColor = category.onContainerSecondary,
                decrementContentDescription = stringResource(R.string.metronome_slower),
                incrementContentDescription = stringResource(R.string.metronome_faster),
                entry = pad.entryFor(BPM_FIELD),
                onValueClick = {
                    pad.open(BPM_FIELD, bpmEntry(settings.bpm)) { typed -> typed.value?.let { onEnterBpm(it.roundToInt()) } }
                },
            )
            // 停下的原因（耳机拔出等）连同上面的间距一起展开、收起；指示灯本身是功能，不加过渡
            FollowedBy(
                value = state.stopReason?.message,
                gap = PanelGap,
                above = { BeatDots(beat = beat, meter = settings.meter) },
            ) {
                Text(stringResource(it), style = typography.bodyStrong, color = colors.ink)
            }
        }
        val meterTitle = stringResource(R.string.metronome_meter_title)
        OptionGroup(
            labels = meters.toList(),
            selectedIndex = settings.meter.ordinal,
            onSelect = { onSelectMeter(Meter.entries[it]) },
            modifier = Modifier.semantics { contentDescription = meterTitle },
        )
        ReadingCardRow {
            ReadingCard(stringResource(R.string.metronome_beat), MetronomeMath.formatBeatMillis(settings.bpm), size = ReadingCardSize.Small)
            ReadingCard(
                stringResource(R.string.metronome_bar),
                stringResource(R.string.metronome_bar_value, settings.meter.beats),
                size = ReadingCardSize.Small,
            )
            if (!state.canChooseOutput) {
                ReadingCard(
                    label = stringResource(R.string.metronome_output),
                    value = outputNames[settings.output.ordinal],
                    size = ReadingCardSize.Small,
                    numeric = false,
                )
            }
        }
        // 本机声音和振动都有才有得选；只有一种时在上面的读数里写明是哪种
        if (state.canChooseOutput) {
            OptionCard {
                OptionLine(
                    label = stringResource(R.string.metronome_output),
                    labels = outputNames.toList(),
                    selectedIndex = settings.output.ordinal,
                    onSelect = { onSelectOutput(BeatOutput.entries[it]) },
                )
            }
        }
    }
}

/** 主读数区里各块之间的间距。 */
private val PanelGap = 12.dp

/** 按哪个拍号画一排圆点；[live] 是正在走（有一拍在放）。 */
private data class DotRow(val meter: Meter, val live: Boolean)

/**
 * 每小节一排圆点：重拍大、次重拍中、轻拍小；正在放的那一拍是白的。读屏跳过。
 * 拍号刚换、新的一小节还没开始时，按正在放的那一拍的拍号画；没在跑时按设置的拍号 [meter]。
 * 这里只在开始、停下、换拍号时重组；亮到第几拍由圆点在绘制时读，每拍只重画圆点。
 */
@Composable
private fun BeatDots(beat: () -> BeatIndicator?, meter: Meter) {
    val motion = ToolboxTheme.motion
    val row by remember(beat, meter) { derivedStateOf { beat().let { DotRow(it?.meter ?: meter, live = it != null) } } }
    AnimatedContent(
        targetState = row,
        modifier = Modifier.fillMaxWidth(),
        // 停着时换拍号有过渡；在跑时直接换，亮灯要和声音同步
        transitionSpec = {
            if (targetState.live) EnterTransition.None togetherWith ExitTransition.None else motion.contentSwap()
        },
        contentKey = { it.meter },
        label = "metronome-dots",
    ) { shown ->
        // 换走的那一排淡出时，停在最后亮着的样子
        val last = remember { intArrayOf(-1) }
        BeatDots(shown.meter) {
            val now = beat()
            if (now != null && now.meter == shown.meter) {
                last[0] = now.beatInBar
            } else if (row.meter == shown.meter) {
                last[0] = -1
            }
            last[0]
        }
    }
}

/** [current] 是亮着第几拍，−1 是都不亮；只在绘制时读。到拍的那一盏立刻亮，和声音对得上；上一盏很快暗下去，不是一下灭掉。 */
@Composable
private fun BeatDots(meter: Meter, current: () -> Int) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val glow = remember { BeatGlow() }
    LaunchedEffect(glow, current, motion) {
        snapshotFlow(current).collectLatest { now ->
            if (now == glow.lit) return@collectLatest
            glow.fading = glow.lit
            glow.lit = now
            glow.left.snapTo(1f)
            glow.left.animateTo(0f, motion.controlColor())
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .clearAndSetSemantics { },
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until meter.beats) {
            val accent = MetronomeMath.accent(i, meter)
            val size = when (accent) {
                Accent.STRONG -> 36.dp
                Accent.MEDIUM -> 32.dp
                Accent.NORMAL -> 28.dp
            }
            val unlit = if (accent == Accent.STRONG) colors.ink else colors.meterOff
            LiveCanvas(Modifier.size(size), bleed = 0.dp) { 
                drawCircle(
                    when (i) {
                        // 协程还没跟上的那一帧，上一盏先照旧亮着，不然会灭一下再暗下去
                        current(), glow.lit -> colors.onInk
                        glow.fading -> lerp(unlit, colors.onInk, glow.left.value)
                        else -> unlit
                    },
                )
            }
        }
    }
}

/** 灯暗到哪了：[lit] 是亮着的，[fading] 是正在暗下去的，还剩 [left]。 */
@Stable
private class BeatGlow {
    var lit by mutableIntStateOf(-1)
    var fading by mutableIntStateOf(-1)
    val left = Animatable(0f)
}

// ── 预览 ──

private const val BPM_FIELD = "bpm"

/** 速度从现在的值开始输入：整数，最多三位。超出 30–260 的在按「完成」时夹回去。 */
private fun bpmEntry(bpm: Int): NumberEntry = NumberEntry(bpm.toString(), maxLength = 3)

@Composable
private fun MetronomePreview(state: MetronomeUiState, beat: BeatIndicator? = null, pad: NumberPadState = NumberPadState()) {
    ToolboxTheme(reducedMotion = true) {
        MetronomeScreen(state, { beat }, {}, {}, {}, {}, {}, {}, pad = pad)
    }
}

@Preview(name = "节拍器 · 120 BPM", widthDp = 390, heightDp = 844)
@Composable
private fun MetronomeIdlePreview() = MetronomePreview(MetronomeUiState())

@Preview(name = "节拍器 · 运行中 · 第 2 拍", widthDp = 390, heightDp = 844)
@Composable
private fun MetronomeRunningPreview() = MetronomePreview(
    MetronomeUiState(running = true),
    beat = BeatIndicator(1, Meter.FOUR_FOUR),
)

@Preview(name = "节拍器 · 6/8 · 只有声音 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun MetronomeNarrowPreview() = MetronomePreview(
    MetronomeUiState(
        settings = MetronomeSettings(bpm = 72, meter = Meter.SIX_EIGHT, output = BeatOutput.SOUND),
        outputs = listOf(BeatOutput.SOUND),
        stopReason = StopReason.BECOMING_NOISY,
    ),
)

@Preview(name = "节拍器 · 刚点开速度", widthDp = 390, heightDp = 844)
@Composable
private fun MetronomeEntryPreview() = MetronomePreview(MetronomeUiState(), pad = NumberPadState(BPM_FIELD, bpmEntry(120)))

@Preview(name = "节拍器 · 正在输入速度", widthDp = 390, heightDp = 844)
@Composable
private fun MetronomeTypingPreview() = MetronomePreview(MetronomeUiState(), pad = NumberPadState(BPM_FIELD, bpmEntry(120).digit(9).digit(6)))
