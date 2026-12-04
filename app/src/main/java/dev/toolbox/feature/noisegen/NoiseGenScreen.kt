package dev.toolbox.feature.noisegen

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.AudioPageEffects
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
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 扫频此刻放到哪：频率文字和落在第几根柱子。只在变了的时候换，页面跟着少重组。 */
data class SweepNow(val text: String, val bar: Int)

/** 噪声 / 扫频入口。签名固定，导航图直接调用。 */
@Composable
fun NoiseGenRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel { NoiseGenViewModel(context) }
    val state by vm.state.collectAsStateWithLifecycle()
    AudioPageEffects(playing = state.playing, onStop = vm::stop)

    // 扫频的当前频率：每帧按扬声器此刻放到的帧号算一次，变了才更新
    var sweepNow by remember { mutableStateOf<SweepNow?>(null) }
    LaunchedEffect(vm, state.playing, state.kind) {
        sweepNow = null
        if (!state.playing || state.kind != NoiseKind.SWEEP) return@LaunchedEffect
        while (true) {
            withFrameNanos { t ->
                val next = vm.sweepHzAt(t)?.let { SweepNow(NoiseMath.formatHz(it), NoiseMath.barIndex(it)) }
                if (next != sweepNow) sweepNow = next
            }
        }
    }

    NoiseGenScreen(
        state = state,
        sweepNow = sweepNow,
        onBack = nav::back,
        onToggle = vm::toggle,
        onExport = vm::onExport,
        onSelectKind = vm::selectKind,
        onSelectSweepMode = vm::selectSweepMode,
        onStepSweep = vm::stepSweepSeconds,
        onStepLevel = vm::stepLevel,
    )
}

/** 噪声 / 扫频页面（无状态）。 */
@Composable
fun NoiseGenScreen(
    state: NoiseGenUiState,
    sweepNow: SweepNow?,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onExport: () -> Unit,
    onSelectKind: (NoiseKind) -> Unit,
    onSelectSweepMode: (SweepMode) -> Unit,
    onStepSweep: (up: Boolean) -> Unit,
    onStepLevel: (up: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val kinds = stringArrayResource(R.array.noisegen_kinds)
    val descriptions = stringArrayResource(R.array.noisegen_kind_descriptions)
    val modes = stringArrayResource(R.array.noisegen_sweep_modes)
    ToolScaffold(
        title = stringResource(R.string.tool_noise_generator),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.noisegen_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.playing) R.string.noisegen_stop else R.string.noisegen_play),
                        onClick = onToggle,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.playing,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(if (state.exportHint) R.string.noisegen_later_version else R.string.noisegen_export),
                        onClick = onExport,
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.noisegen_info_title),
                closeContentDescription = stringResource(R.string.noisegen_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.noisegen_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.noisegen_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.noisegen_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.noisegen_info_failure)),
                ),
            )
        },
    ) {
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusChip(descriptions[state.kind.ordinal])
                Spacer(Modifier.weight(1f))
                if (sweepNow != null) {
                    NumericText(sweepNow.text, style = typography.numericLabel, color = category.onContainerSecondary)
                }
            }
            SpectrumBars(kind = state.kind, highlight = sweepNow?.bar ?: -1)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf(R.string.noisegen_axis_20, R.string.noisegen_axis_200, R.string.noisegen_axis_2k, R.string.noisegen_axis_20k)
                    .forEach { NumericText(stringResource(it), style = typography.numericAxis, color = category.onContainerSecondary) }
            }
            state.stopReason?.message?.let {
                Text(stringResource(it), style = typography.bodyStrong, color = colors.ink)
            }
        }
        ControlCard(title = stringResource(R.string.noisegen_kind_title)) {
            OptionGroup(
                labels = kinds.toList(),
                selectedIndex = state.kind.ordinal,
                onSelect = { onSelectKind(NoiseKind.entries[it]) },
            )
        }
        if (state.kind == NoiseKind.SWEEP) {
            ControlCard(title = stringResource(R.string.noisegen_sweep_title)) {
                OptionGroup(
                    labels = modes.toList(),
                    selectedIndex = state.settings.sweep.mode.ordinal,
                    onSelect = { onSelectSweepMode(SweepMode.entries[it]) },
                )
                StepperRow(
                    value = NoiseMath.formatSeconds(state.settings.sweep.seconds),
                    caption = stringResource(R.string.noisegen_sweep_caption),
                    onDecrement = { onStepSweep(false) },
                    onIncrement = { onStepSweep(true) },
                    canDecrement = state.canShorten,
                    canIncrement = state.canLengthen,
                    decrementContentDescription = stringResource(R.string.noisegen_sweep_shorter),
                    incrementContentDescription = stringResource(R.string.noisegen_sweep_longer),
                )
            }
        }
        ControlCard(title = stringResource(R.string.noisegen_level_title)) {
            StepperRow(
                value = AudioLevel.formatDb(state.settings.levelDb),
                caption = stringResource(R.string.noisegen_level_caption),
                onDecrement = { onStepLevel(false) },
                onIncrement = { onStepLevel(true) },
                canDecrement = state.canLevelDown,
                canIncrement = state.canLevelUp,
                decrementContentDescription = stringResource(R.string.noisegen_level_lower),
                incrementContentDescription = stringResource(R.string.noisegen_level_higher),
            )
        }
        NoteBar(text = stringResource(R.string.noisegen_usage), label = stringResource(R.string.ui_note_usage))
        if (state.loud) {
            NoteBar(text = stringResource(R.string.noisegen_warn_loud), label = stringResource(R.string.ui_note_caution))
        }
        NoteBar(
            text = stringResource(if (state.kind == NoiseKind.SWEEP) R.string.noisegen_caution_sweep else R.string.noisegen_caution),
            label = stringResource(R.string.ui_note_caution),
            tone = NoteTone.Caution,
        )
    }
}

/**
 * 32 根柱子：噪声画的是设计的频谱形状（[NoiseMath.barHeights]，不是实测）；扫频时只有当前频率那一根是高的。
 * 装饰图形，读屏跳过（类型的说明在左上角的标签里）。
 */
@Composable
private fun SpectrumBars(kind: NoiseKind, highlight: Int) {
    val ink = ToolboxTheme.colors.ink
    val off = ToolboxTheme.colors.meterOff
    val heights = remember(kind) { NoiseMath.barHeights(kind) }
    val path = remember { Path() }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(160.dp)
            .clearAndSetSemantics { },
    ) {
        val n = heights.size
        val gap = 3.dp.toPx()
        val w = (size.width - gap * (n - 1)) / n
        val top = CornerRadius(3.dp.toPx())
        val bottom = CornerRadius(2.dp.toPx())
        val minH = 4.dp.toPx()
        for (i in 0 until n) {
            val fraction = when {
                kind != NoiseKind.SWEEP -> heights[i]
                i == highlight -> SWEEP_PEAK
                else -> heights[i]
            }
            val h = (fraction * size.height).coerceIn(minH, size.height)
            val x = i * (w + gap)
            path.reset()
            path.addRoundRect(
                RoundRect(
                    left = x, top = size.height - h, right = x + w, bottom = size.height,
                    topLeftCornerRadius = top, topRightCornerRadius = top,
                    bottomRightCornerRadius = bottom, bottomLeftCornerRadius = bottom,
                ),
            )
            drawPath(path, if (kind == NoiseKind.SWEEP && i != highlight) off else ink)
        }
    }
}

private const val SWEEP_PEAK = 0.95f

// ── 预览 ──

@Composable
private fun NoisePreview(state: NoiseGenUiState, sweepNow: SweepNow? = null) {
    ToolboxTheme(reducedMotion = true) {
        NoiseGenScreen(state, sweepNow, {}, {}, {}, {}, {}, {}, {})
    }
}

@Preview(name = "噪声 · 白噪", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseWhitePreview() = NoisePreview(NoiseGenUiState())

@Preview(name = "噪声 · 粉噪 · 播放中", widthDp = 390, heightDp = 844)
@Composable
private fun NoisePinkPreview() = NoisePreview(NoiseGenUiState(NoiseSettings(kind = NoiseKind.PINK), playing = true))

@Preview(name = "噪声 · 扫频 · 播放中", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseSweepPreview() = NoisePreview(
    NoiseGenUiState(NoiseSettings(kind = NoiseKind.SWEEP, levelDb = -3), playing = true),
    sweepNow = SweepNow(NoiseMath.formatHz(1234.0), NoiseMath.barIndex(1234.0)),
)

@Preview(name = "噪声 · 布朗噪 · 360 dp 大字 · 导出提示", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun NoiseNarrowPreview() = NoisePreview(NoiseGenUiState(NoiseSettings(kind = NoiseKind.BROWN), exportHint = true))
