package dev.toolbox.feature.metronome

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
import dev.toolbox.feature.checkup.HardwareIcons
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.IconOptionCard
import dev.toolbox.ui.components.IconToggleCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InlineNumberEntry
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.NumberEntry
import dev.toolbox.ui.components.NumberPadBar
import dev.toolbox.ui.components.NumberPadState
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PadPrimary
import dev.toolbox.ui.components.PadSecondary
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.entrySemantics
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberEntryReveal
import dev.toolbox.ui.components.rememberNumberPadState
import dev.toolbox.ui.haptics.ToggleHaptic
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
    // 只有拍块在绘制时读，页面不跟着每拍重组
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
        onEnterBpm = vm::enterBpm,
        onSelectMeter = vm::selectMeter,
        onSelectOutput = vm::selectOutput,
        onTap = vm::tap,
        onAccent = vm::cycleAccent,
        onSelectDivision = vm::selectDivision,
    )
}

/**
 * 节拍器页面（无状态）。[beat] 读出指示灯此刻亮第几拍；没在跑时为 null。
 * 传读取函数：每拍只重画拍块，页面不重组。
 */
@Composable
fun MetronomeScreen(
    state: MetronomeUiState,
    beat: () -> BeatIndicator?,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onSelectMeter: (Meter) -> Unit,
    onSelectOutput: (BeatOutput) -> Unit,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    onEnterBpm: (Int) -> Unit = {},
    onAccent: (beat: Int) -> Unit = {},
    onSelectDivision: (Division) -> Unit = {},
    pad: NumberPadState = rememberNumberPadState(),
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val meters = stringArrayResource(R.array.metronome_meters)
    val outputNames = stringArrayResource(R.array.ui_output_kinds)
    val settings = state.settings
    val divisions = stringArrayResource(
        if (settings.meter.unit == 8) R.array.metronome_divisions_eighth else R.array.metronome_divisions_quarter,
    )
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
                title = stringResource(R.string.tool_metronome),
                what = stringResource(R.string.metronome_info_what),
                principle = stringResource(R.string.metronome_info_principle),
                usage = stringResource(R.string.metronome_info_usage),
            )
        },
    ) {
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(18.dp)) {
            TempoReading(
                bpm = settings.bpm,
                entry = pad.entryFor(BPM_FIELD),
                onEdit = {
                    pad.open(BPM_FIELD, bpmEntry(settings.bpm)) { typed -> typed.value?.let { onEnterBpm(it.roundToInt()) } }
                },
            )
            // 停下的原因（耳机拔出等）连同上面的间距一起展开、收起；指示灯本身是功能，不加过渡
            FollowedBy(
                value = state.stopReason?.message,
                gap = PanelGap,
                above = { BeatBlocks(beat, settings, onAccent) },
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
        ControlCard {
            TempoRuler(
                bpm = settings.bpm,
                onBpm = {
                    // 输到一半去拖刻度：以拖的为准
                    if (pad.isOpen) pad.close()
                    onEnterBpm(it)
                },
            )
        }
        val divisionTitle = stringResource(R.string.metronome_division)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
            IconOptionCard(
                icons = NoteIcons.of(settings.meter),
                labels = divisions.toList(),
                selectedIndex = settings.division.ordinal,
                onSelect = { onSelectDivision(Division.entries[it]) },
                modifier = Modifier.weight(1f).semantics { contentDescription = divisionTitle },
            )
            // 本机声音和振动都有才有得选
            if (state.canChooseOutput) {
                // 在跑时马达可能正跟着拍子振，不叠触感
                if (!state.running) {
                    ToggleHaptic(settings.output.sound, "MetronomeSound")
                    ToggleHaptic(settings.output.vibrate, "MetronomeVibration")
                }
                IconToggleCard(
                    icons = listOf(HardwareIcons.Speaker, HardwareIcons.Vibrator),
                    labels = outputNames.take(2),
                    checked = listOf(settings.output.sound, settings.output.vibrate),
                    onToggle = { onSelectOutput(settings.output.toggled(tappedSound = it == 0)) },
                )
            }
        }
    }
}

/** 主读数区里各块之间的间距。 */
private val PanelGap = 12.dp

/** 现在的速度，居中的大数字；点一下原位输入，数字键盘从底部出来。 */
@Composable
private fun TempoReading(bpm: Int, entry: NumberEntry?, onEdit: () -> Unit) {
    val style = ToolboxTheme.typography.readingPanel
    val ink = ToolboxTheme.colors.ink
    val editLabel = stringResource(R.string.ui_number_edit)
    val entering = stringResource(R.string.metronome_entering)
    val spoken = stringResource(R.string.metronome_bpm, bpm)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(rememberEntryReveal(entry != null))
            .then(
                if (entry != null) {
                    Modifier.entrySemantics(entry, null, entering)
                } else {
                    Modifier
                        .clickable(onClickLabel = editLabel, role = Role.Button, onClick = onEdit)
                        .semantics { contentDescription = spoken }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (entry != null) {
            InlineNumberEntry(entry, null, style, ink)
        } else {
            NumericText(bpm.toString(), Modifier.clearAndSetSemantics { }, style = style, color = ink)
        }
    }
}

/** 按哪个拍号画一排拍块；[live] 是正在走（有一拍在放）。 */
private data class BlockRow(val meter: Meter, val live: Boolean)

/**
 * 每小节一排拍块，一拍一块，占满一行，越高越重，静音的只剩一小截；正在放的那一拍是白的。点一下换这一拍的轻重。
 * 拍号刚换、新的一小节还没开始时，按正在放的那一拍的拍号画；没在跑时按设置的拍号。
 * 这里只在开始、停下、改设置时重组；亮到第几拍在绘制时读，每拍只重画拍块。
 */
@Composable
private fun BeatBlocks(beat: () -> BeatIndicator?, settings: MetronomeSettings, onAccent: (beat: Int) -> Unit) {
    val motion = ToolboxTheme.motion
    val meter = settings.meter
    val row by remember(beat, meter) { derivedStateOf { beat().let { BlockRow(it?.meter ?: meter, live = it != null) } } }
    AnimatedContent(
        targetState = row,
        modifier = Modifier.fillMaxWidth(),
        // 停着时换拍号有过渡；在跑时直接换，亮灯要和声音同步
        transitionSpec = {
            if (targetState.live) EnterTransition.None togetherWith ExitTransition.None else motion.contentSwap()
        },
        contentKey = { it.meter },
        label = "metronome-blocks",
    ) { shown ->
        // 换走的那一排淡出时，停在最后亮着的样子
        val last = remember { intArrayOf(-1) }
        BeatBlocks(
            accents = settings.accentsOf(shown.meter),
            // 换走的那一排不接点按
            onAccent = onAccent.takeIf { shown.meter == meter },
        ) {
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

/** [current] 是亮着第几拍，−1 是都不亮；只在绘制时读。到拍的那一块立刻亮，和声音对得上；上一块很快暗下去，不是一下灭掉。 */
@Composable
private fun BeatBlocks(accents: List<Accent>, onAccent: ((beat: Int) -> Unit)?, current: () -> Int) {
    val motion = ToolboxTheme.motion
    val glow = remember { BeatGlow() }
    val watched by rememberUpdatedState(current)
    LaunchedEffect(glow, motion) {
        snapshotFlow { watched() }.collectLatest { now ->
            if (now == glow.lit) return@collectLatest
            glow.fading = glow.lit
            glow.lit = now
            glow.left.snapTo(1f)
            glow.left.animateTo(0f, motion.controlColor())
        }
    }
    val names = stringArrayResource(R.array.metronome_accents)
    val change = stringResource(R.string.metronome_beat_change)
    Row(
        modifier = Modifier.fillMaxWidth().height(BlockStrong),
        horizontalArrangement = Arrangement.spacedBy(if (accents.size > CROWDED) BlockGapCrowded else BlockGap),
    ) {
        accents.forEachIndexed { i, accent ->
            val description = stringResource(R.string.metronome_beat_description, i + 1, names[accent.ordinal])
            BeatBlock(
                accent = accent,
                // 协程还没跟上的那一帧，上一块先照旧亮着，不然会灭一下再暗下去
                light = {
                    when (i) {
                        current(), glow.lit -> 1f
                        glow.fading -> glow.left.value
                        else -> 0f
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pressable(enabled = onAccent != null, onClickLabel = change) { onAccent?.invoke(i) }
                    .semantics { contentDescription = description },
            )
        }
    }
}

/** 一拍：贴着底，高度和颜色按轻重，改了轻重时长高、变矮；[light] 是亮了几成，绘制时读。 */
@Composable
private fun BeatBlock(accent: Accent, light: () -> Float, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val height = animateDpAsState(
        when (accent) {
            Accent.STRONG -> BlockStrong
            Accent.MEDIUM -> BlockMedium
            Accent.NORMAL -> BlockNormal
            Accent.MUTE -> BlockMute
        },
        motion.layoutChange(),
        label = "beat-height",
    )
    val dark = animateFloatAsState(if (accent == Accent.STRONG) 1f else 0f, motion.controlColor(), label = "beat-dark")
    LiveCanvas(modifier, bleed = 0.dp) {
        val h = height.value.toPx()
        val color = lerp(lerp(colors.meterOff, colors.ink, dark.value), colors.onInk, light())
        drawRoundRect(color, Offset(0f, size.height - h), Size(size.width, h), CornerRadius(minOf(BlockCorner.toPx(), h / 2)))
    }
}

private val BlockStrong = 96.dp
private val BlockMedium = 78.dp
private val BlockNormal = 60.dp
private val BlockMute = 12.dp
private val BlockGap = 8.dp
private val BlockGapCrowded = 6.dp
private val BlockCorner = 16.dp

/** 一小节超过几拍时，拍块之间留窄一点。 */
private const val CROWDED = 5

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
        MetronomeScreen(state, { beat }, {}, {}, {}, {}, {}, pad = pad)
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

@Preview(name = "节拍器 · 7/8 · 改过轻重 · 细分", widthDp = 390, heightDp = 844)
@Composable
private fun MetronomePatternPreview() = MetronomePreview(
    MetronomeUiState(
        settings = MetronomeSettings(meter = Meter.SEVEN_EIGHT, division = Division.TWO).withNextAccent(5).withNextAccent(6).withNextAccent(6),
        running = true,
    ),
    beat = BeatIndicator(2, Meter.SEVEN_EIGHT),
)

@Preview(name = "节拍器 · 刚点开速度", widthDp = 390, heightDp = 844)
@Composable
private fun MetronomeEntryPreview() = MetronomePreview(MetronomeUiState(), pad = NumberPadState(BPM_FIELD, bpmEntry(120)))

@Preview(name = "节拍器 · 正在输入速度", widthDp = 390, heightDp = 844)
@Composable
private fun MetronomeTypingPreview() = MetronomePreview(MetronomeUiState(), pad = NumberPadState(BPM_FIELD, bpmEntry(120).digit(9).digit(6)))
