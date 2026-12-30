package dev.toolbox.feature.vibration

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.isActive
import dev.toolbox.core.record.recordingViewModel
import dev.toolbox.ui.color
import dev.toolbox.ui.components.BarBrush
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.FullContent
import dev.toolbox.ui.components.FullPanel
import dev.toolbox.ui.components.FullPanelLayer
import dev.toolbox.ui.components.GlidePace
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.fullReadingStyle
import dev.toolbox.ui.components.fullUnitStyle
import dev.toolbox.ui.components.opensFull
import dev.toolbox.ui.components.rememberFullPanel
import dev.toolbox.ui.components.rememberGlidingBars
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.components.still
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

/** 振动频谱 / 转速入口。签名固定，导航图直接调用。 */
@Composable
fun VibrationRoute(nav: AppNavigator) {
    val vm = recordingViewModel {
        VibrationViewModel(it.sources, records = { it.records }, appScope = it.appScope, options = it.options.of(ToolId.VIBRATION_SPECTRUM))
    }
    val state = vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    val toolName = stringResource(R.string.tool_vibration_spectrum)
    VibrationScreen(
        state = state,
        onBack = nav::back,
        onSelectMode = vm::selectMode,
        onRecord = { vm.toggleRecording(toolName) },
        onRawData = { nav.openDataSource(DataSourceId.ACCELEROMETER) },
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

/** 决定版式的那几样，变了才重组；读数和柱子不在里面。 */
private data class VibrationLayout(
    val available: Boolean,
    val mode: SamplingMode,
    val defaultRateHz: Int,
    val highRateHz: Int?,
    /** 被系统限速时写在档位下面的实测采样率；没被限速为 null。 */
    val cappedRate: String?,
) {
    constructor(state: VibrationUiState) : this(
        available = state.available,
        mode = state.mode,
        defaultRateHz = state.defaultRateHz,
        highRateHz = state.highRateHz,
        cappedRate = if (state.rateCapped) state.spectrum?.let { VibrationMath.formatWholeHz(it.sampleRateHz) } else null,
    )
}

/**
 * 振动频谱 / 转速页面（无状态）。
 *
 * 录制中采样率档位不能切换：同一条记录里的上限和分辨率不能中途变。
 *
 * @param state 每次分析换一份（每秒四次）。读数在写数字的地方才读，页面本身只看 [VibrationLayout]。
 * @param onRecord 录制按钮：没在录就开始，在录就停止。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 * @param fullscreen 一开始就全屏，预览用。
 */
@Composable
fun VibrationScreen(
    state: State<VibrationUiState>,
    onBack: () -> Unit,
    onSelectMode: (SamplingMode) -> Unit,
    onRecord: () -> Unit,
    onRawData: () -> Unit,
    modifier: Modifier = Modifier,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
    fullscreen: Boolean = false,
) {
    val full = rememberFullPanel(initial = fullscreen)
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val resources = LocalResources.current
    val missing = stringResource(R.string.value_missing)
    val recordingActive = recording.isActive
    val layout by rememberStructure(state) { VibrationLayout(state.value) }
    ToolScaffold(
        title = stringResource(R.string.tool_vibration_spectrum),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.vibration_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            RecordingActionRow(
                state = recording,
                onToggle = onRecord,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismissRecording,
                enabled = layout.available,
                secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.tool_vibration_spectrum),
                what = stringResource(R.string.vibration_info_what),
                principle = stringResource(R.string.vibration_info_principle),
                usage = stringResource(R.string.vibration_info_usage),
            )
            FullPanelLayer(full, category.container, available = layout.available) { VibrationFull(state) }
        },
    ) {
        if (!layout.available) {
            InstrumentPanel(category.container) {
                Text(stringResource(R.string.vibration_no_sensor), style = typography.cardTitle, color = colors.ink)
            }
            return@ToolScaffold
        }
        SpectrumPanel(full.still(state), full)
        RateToggle(layout, onSelectMode, locked = recordingActive)
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.vibration_rpm_label),
                value = { state.value.spectrum?.dominantHz?.let { VibrationMath.rpm(it).toString() } ?: missing },
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.vibration_rpm_unit),
            )
            ReadingCard(
                label = stringResource(R.string.vibration_rms),
                value = { state.value.spectrum?.let { resources.getString(R.string.vibration_g, VibrationMath.formatG(it.rmsG)) } ?: missing },
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.vibration_peak),
                value = { state.value.spectrum?.let { resources.getString(R.string.vibration_g, VibrationMath.formatG(it.peakG)) } ?: missing },
                size = ReadingCardSize.Small,
            )
        }
    }
}

/** 没有主频的原因：[sentence] 写在大字的位置上，[description] 是读屏念的。采集的百分比每秒变好几次，读屏只念「正在采集」。 */
private data class NoDominant(val sentence: String, val description: String)

/** 有主频时为 null。 */
private fun Resources.noDominant(state: VibrationUiState): NoDominant? {
    val spectrum = state.spectrum
        ?: return NoDominant(
            sentence = getString(R.string.vibration_collecting, (state.progress * 100).roundToInt()),
            description = getString(R.string.vibration_collecting_description),
        )
    if (spectrum.dominantHz != null) return null
    return getString(if (spectrum.tooWeak) R.string.vibration_too_weak else R.string.vibration_no_peak).let { NoDominant(it, it) }
}

/** 主读数区：主频大字，下面是频谱柱和坐标。没有主频时原因写在大字的位置上。 */
@Composable
private fun SpectrumPanel(state: State<VibrationUiState>, full: FullPanel) {
    val category = Category.MOTION.color
    val typography = ToolboxTheme.typography
    InstrumentPanel(
        category.container,
        Modifier.opensFull(full, ToolboxTheme.shapes.panel, category.container),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Dominant(state, typography.readingPanelCompact, typography.unitLarge)
        SpectrumBars(state, Modifier.fillMaxWidth().height(170.dp))
        SpectrumAxis(state, parts = 2)
    }
}

/** 横过来的大图：一样的几样，频谱柱占满剩下的地方。 */
@Composable
private fun VibrationFull(state: State<VibrationUiState>) = FullContent {
    Dominant(state, fullReadingStyle(92.dp), fullUnitStyle())
    Spacer(Modifier.height(12.dp))
    SpectrumBars(state, Modifier.fillMaxWidth().weight(1f))
    Spacer(Modifier.height(12.dp))
    SpectrumAxis(state, parts = 4)
}

/** 主频，或者没有主频的原因。 */
@Composable
private fun Dominant(state: State<VibrationUiState>, style: TextStyle, unitStyle: TextStyle) {
    val resources = LocalResources.current
    val reason by rememberStructure(state, resources) { resources.noDominant(state.value) }
    val why = reason
    FadingReading(
        value = { state.value.spectrum?.dominantHz?.let(VibrationMath::formatHz) },
        unit = stringResource(R.string.vibration_unit),
        style = style,
        unitStyle = unitStyle,
        sentence = why?.sentence,
        sentenceScale = SENTENCE_SCALE,
        modifier = if (why != null) {
            Modifier.clearAndSetSemantics {
                contentDescription = why.description
                liveRegion = LiveRegionMode.Polite
            }
        } else {
            Modifier.spoken {
                state.value.spectrum?.dominantHz?.let {
                    resources.getString(R.string.vibration_reading_description, VibrationMath.formatHz(it), VibrationMath.rpm(it))
                }.orEmpty()
            }
        },
    )
}

/** 频谱柱下面的刻度：从 0 到上限平均分成 [parts] 段，最后一个带单位。 */
@Composable
private fun SpectrumAxis(state: State<VibrationUiState>, parts: Int) {
    val typography = ToolboxTheme.typography
    val color = Category.MOTION.color.onContainerSecondary
    val marks by rememberStructure(state, parts) { List(parts) { VibrationMath.formatWholeHz(state.value.nyquistHz * (it + 1) / parts) } }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        NumericText(stringResource(R.string.vibration_axis_zero), style = typography.numericAxis, color = color)
        marks.forEachIndexed { i, mark ->
            val text = if (i == marks.lastIndex) stringResource(R.string.vibration_hz, mark) else mark
            NumericText(text, style = typography.numericAxis, color = color)
        }
    }
}

/** 「正在采集 100%」在最窄的屏幕上也放得下一行。 */
private const val SENTENCE_SCALE = 0.42f

/**
 * 采样率两档；没有更快的档时第二个灰掉，被系统限速时照实说，这两种情况下面写一行原因。
 * [locked]（录制中）时没选中的那档灰掉。
 */
@Composable
private fun RateToggle(layout: VibrationLayout, onSelectMode: (SamplingMode) -> Unit, locked: Boolean) {
    val colors = ToolboxTheme.colors
    val high = layout.highRateHz
    val capped = layout.cappedRate
    val caption = when {
        high == null -> stringResource(R.string.vibration_rate_high_unavailable, layout.defaultRateHz)
        capped != null -> stringResource(R.string.vibration_capped, capped)
        else -> null
    }
    // 原因那一行连同行距一起展开、收起，下面不跳
    FollowedBy(
        value = caption?.let { it to (capped != null) },
        gap = 10.dp,
        above = {
            SegmentedToggle(
                labels = listOf(
                    stringResource(R.string.vibration_rate_default, layout.defaultRateHz),
                    if (high != null) stringResource(R.string.vibration_rate_high, high) else stringResource(R.string.vibration_rate_high_plain),
                ),
                selectedIndex = layout.mode.ordinal,
                onSelect = { onSelectMode(SamplingMode.entries[it]) },
                modifier = Modifier.fillMaxWidth(),
                disabledIndices = when {
                    locked -> SamplingMode.entries.filter { it != layout.mode }.map { it.ordinal }.toSet()
                    high == null -> setOf(SamplingMode.HIGH.ordinal)
                    else -> emptySet()
                },
            )
        },
    ) { (text, alert) ->
        Text(
            text = text,
            style = ToolboxTheme.typography.label,
            color = if (alert) colors.alert else colors.inkSecondary,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

/**
 * 频谱柱：平滑地走到新的一组高度（[rememberGlidingBars]），只重画这一块。
 * 深色柱，主频那根用白色；没有数据时全是最矮的一截。
 */
@Composable
private fun SpectrumBars(state: State<VibrationUiState>, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val bars = VibrationMath.BARS
    val top by rememberStructure(state) { VibrationMath.formatWholeHz(state.value.nyquistHz) }
    val description = stringResource(R.string.vibration_spectrum_description, top)
    val gliding = rememberGlidingBars(bars, GlidePace.EVEN, { state.value.spectrum }) { data, i -> data.bars.getOrElse(i) { 0f } }
    // 哪根是主频：换到另一根时颜色也走过去
    val marks = rememberGlidingBars(bars, GlidePace.EVEN, { state.value.spectrum }) { data, i -> if (i == data.peakBar) 1f else 0f }
    val brush = remember { BarBrush() }
    LiveCanvas(modifier.semantics { contentDescription = description }) {
        val gap = 2.dp.toPx()
        val w = (size.width - gap * (bars - 1)) / bars
        val minH = 4.dp.toPx()
        brush.corners(top = 3.dp.toPx(), bottom = 2.dp.toPx())
        val heights = gliding.read()
        val marked = marks.read()
        for (i in 0 until bars) {
            val h = (heights[i] * size.height).coerceIn(minH, size.height)
            val x = i * (w + gap)
            brush.draw(this, x, size.height - h, x + w, size.height, lerp(colors.ink, colors.card, marked[i]))
        }
    }
}

// ── 预览 ──

/** 预览用：200 Hz 采样，49.6 Hz 的主频加一个二次谐波。 */
private fun sampleSpectrum(rate: Double = 199.2, dominant: Double? = 49.6, rms: Double = 0.042): VibrationSpectrum {
    val nyquist = rate / 2
    val bars = FloatArray(VibrationMath.BARS) { i ->
        val f = (i + 0.5) / VibrationMath.BARS * nyquist
        val base = 0.12f + 0.05f * ((i * 37) % 11) / 10f
        val f0 = dominant ?: 0.0
        val tone = if (dominant == null) 0.0 else 0.8 * exp(-((f - f0) / 2.5).pow(2)) + 0.3 * exp(-((f - 2 * f0) / 2.5).pow(2))
        (base + tone.toFloat()).coerceIn(0f, 1f)
    }
    return VibrationSpectrum(rate, nyquist, rate / 512, bars, dominant, rms, rms * 2.6)
}

@Composable
private fun VibrationPreviewFrame(state: VibrationUiState, recording: RecorderState = RecorderState.Idle, fullscreen: Boolean = false) {
    ToolboxTheme(reducedMotion = true) {
        VibrationScreen(rememberUpdatedState(state), onBack = {}, onSelectMode = {}, onRecord = {}, onRawData = {}, recording = recording, fullscreen = fullscreen)
    }
}

@Preview(name = "测到主频", widthDp = 390, heightDp = 1000)
@Composable
private fun VibrationDetectedPreview() =
    VibrationPreviewFrame(VibrationUiState(highRateHz = 416, spectrum = sampleSpectrum(), progress = 1f))

@Preview(name = "全屏", widthDp = 390, heightDp = 844)
@Composable
private fun VibrationFullPreview() =
    VibrationPreviewFrame(VibrationUiState(highRateHz = 416, spectrum = sampleSpectrum(), progress = 1f), fullscreen = true)

@Preview(name = "测到主频 · 录制中", widthDp = 390, heightDp = 1000)
@Composable
private fun VibrationRecordingPreview() = VibrationPreviewFrame(
    VibrationUiState(highRateHz = 416, spectrum = sampleSpectrum(), progress = 1f),
    recording = RecorderState.Recording("p", 75_000_000_000, 300, 18_432),
)

@Preview(name = "高采样被限速 · 360 dp 大字", widthDp = 360, heightDp = 1000, fontScale = 1.3f)
@Composable
private fun VibrationCappedPreview() = VibrationPreviewFrame(
    VibrationUiState(mode = SamplingMode.HIGH, highRateHz = 416, spectrum = sampleSpectrum(dominant = null, rms = 0.001), progress = 1f),
)

@Preview(name = "正在采集 · 没有高采样档", widthDp = 390, heightDp = 1000)
@Composable
private fun VibrationCollectingPreview() =
    VibrationPreviewFrame(VibrationUiState(defaultRateHz = 100, progress = 0.4f))

@Preview(name = "没有加速度计", widthDp = 390, heightDp = 844)
@Composable
private fun VibrationNoSensorPreview() = VibrationPreviewFrame(VibrationUiState(available = false))
