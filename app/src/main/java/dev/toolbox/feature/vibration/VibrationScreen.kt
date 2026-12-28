package dev.toolbox.feature.vibration

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.core.record.isActive
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import java.util.Locale
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

/** 振动频谱 / 转速入口。签名固定，导航图直接调用。 */
@Composable
fun VibrationRoute(nav: AppNavigator) {
    val vm = appViewModel {
        VibrationViewModel(it.sources, records = { it.records }, appScope = it.appScope, options = it.options.of(ToolId.VIBRATION_SPECTRUM))
    }
    val state by vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、切到后台：录制停止并保存（加速度计这时也注销了）
    StopRecordingWhenHidden(vm.recorder)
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

/**
 * 振动频谱 / 转速页面（无状态）。
 *
 * 录制中采样率档位不能切换：同一条记录里的上限和分辨率不能中途变。
 *
 * @param onRecord 录制按钮：没在录就开始，在录就停止。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 */
@Composable
fun VibrationScreen(
    state: VibrationUiState,
    onBack: () -> Unit,
    onSelectMode: (SamplingMode) -> Unit,
    onRecord: () -> Unit,
    onRawData: () -> Unit,
    modifier: Modifier = Modifier,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val recordingActive = recording.isActive
    val spectrum = state.spectrum
    val nyquist = state.nyquistHz
    val resolution = spectrum?.resolutionHz ?: (state.expectedRateHz.toDouble() / VibrationMath.fftSizeFor(state.expectedRateHz.toDouble()))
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
                enabled = state.available,
                secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.vibration_info_title),
                closeContentDescription = stringResource(R.string.vibration_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.vibration_info_what)),
                    InfoSheetRow(
                        stringResource(R.string.ui_info_range),
                        stringResource(R.string.vibration_info_range, VibrationMath.formatWholeHz(nyquist), VibrationMath.rpm(nyquist)),
                    ),
                    InfoSheetRow(
                        stringResource(R.string.ui_info_error),
                        stringResource(R.string.vibration_info_error, String.format(Locale.ROOT, "%.2f", resolution)),
                    ),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.vibration_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.vibration_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            InstrumentPanel(category.container) {
                Text(stringResource(R.string.vibration_no_sensor), style = typography.cardTitle, color = colors.ink)
            }
            return@ToolScaffold
        }
        SpectrumPanel(state)
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.vibration_rpm_label),
                value = spectrum?.dominantHz?.let { VibrationMath.rpm(it).toString() } ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.vibration_rpm_unit),
            )
            ReadingCard(
                label = stringResource(R.string.vibration_rms),
                value = spectrum?.let { stringResource(R.string.vibration_g, VibrationMath.formatG(it.rmsG)) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.vibration_peak),
                value = spectrum?.let { stringResource(R.string.vibration_g, VibrationMath.formatG(it.peakG)) } ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        RateCard(state, onSelectMode, locked = recordingActive)
    }
}

/** 主读数区：主频大字、没有主频时的原因、频谱柱、坐标。 */
@Composable
private fun SpectrumPanel(state: VibrationUiState) {
    val category = Category.MOTION.color
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val spectrum = state.spectrum
    val dominant = spectrum?.dominantHz
    val nyquistText = VibrationMath.formatWholeHz(state.nyquistHz)
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val hzText = dominant?.let(VibrationMath::formatHz) ?: missing
        val description = dominant?.let {
            stringResource(R.string.vibration_reading_description, hzText, VibrationMath.rpm(it))
        }
        HeroReading(
            value = hzText,
            unit = stringResource(R.string.vibration_unit),
            style = typography.readingPanelCompact,
            modifier = Modifier.semantics(mergeDescendants = true) {
                if (description != null) contentDescription = description
            },
        )
        // 有主频时不写字；没有时在同一个位置说明原因，位置一直留着，频谱柱不跟着跳
        val line = when {
            dominant != null -> ""
            spectrum == null -> stringResource(R.string.vibration_collecting, (state.progress * 100).roundToInt())
            spectrum.tooWeak -> stringResource(R.string.vibration_too_weak)
            else -> stringResource(R.string.vibration_no_peak)
        }
        // 换一种原因才过渡，采集的百分比直接跳
        val reason = when {
            dominant != null -> 0
            spectrum == null -> 1
            spectrum.tooWeak -> 2
            else -> 3
        }
        val swap = rememberValueSwap(reason, line)
        Text(
            text = swap.shown,
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
            modifier = Modifier
                .graphicsLayer { alpha = swap.alpha() }
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
        val spectrumDescription = stringResource(R.string.vibration_spectrum_description, nyquistText)
        SpectrumBars(
            heights = spectrum?.bars,
            peak = spectrum?.peakBar ?: -1,
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp)
                .semantics { contentDescription = spectrumDescription },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            NumericText(stringResource(R.string.vibration_axis_zero), style = typography.numericAxis, color = category.onContainerSecondary)
            NumericText(
                VibrationMath.formatWholeHz(state.nyquistHz / 2),
                style = typography.numericAxis,
                color = category.onContainerSecondary,
            )
            NumericText(stringResource(R.string.vibration_hz, nyquistText), style = typography.numericAxis, color = category.onContainerSecondary)
        }
    }
}

/**
 * 采样率两档；没有更快的档时第二个灰掉。只有选不了或被系统限速时下面才写一行原因。
 * [locked]（录制中）时没选中的那档灰掉，原因写「录制中不能切换」。
 */
@Composable
private fun RateCard(state: VibrationUiState, onSelectMode: (SamplingMode) -> Unit, locked: Boolean) {
    val colors = ToolboxTheme.colors
    val high = state.highRateHz
    val measured = state.spectrum?.sampleRateHz
    val caption = when {
        locked -> stringResource(R.string.vibration_rate_locked)
        high == null -> stringResource(R.string.vibration_rate_high_unavailable, state.defaultRateHz)
        state.rateCapped && measured != null -> stringResource(R.string.vibration_capped, VibrationMath.formatWholeHz(measured))
        else -> null
    }
    // 原因那一行连同行距一起展开、收起，下面不跳
    ControlCard {
        FollowedBy(
            value = caption?.let { it to (state.rateCapped && !locked) },
            gap = 10.dp,
            above = {
                OptionGroup(
                    labels = listOf(
                        stringResource(R.string.vibration_rate_default, state.defaultRateHz),
                        if (high != null) stringResource(R.string.vibration_rate_high, high) else stringResource(R.string.vibration_rate_high_plain),
                    ),
                    selectedIndex = state.mode.ordinal,
                    onSelect = { onSelectMode(SamplingMode.entries[it]) },
                    disabledIndices = when {
                        locked -> SamplingMode.entries.filter { it != state.mode }.map { it.ordinal }.toSet()
                        high == null -> setOf(SamplingMode.HIGH.ordinal)
                        else -> emptySet()
                    },
                )
            },
        ) { (text, alert) ->
            Text(text = text, style = ToolboxTheme.typography.label, color = if (alert) colors.alert else colors.inkSecondary)
        }
    }
}

/**
 * 频谱柱：从上一组高度过渡到新的一组（读数过渡 130 ms，不回弹），过渡进度在绘制阶段读取。
 * 深色柱，主频那根用白色；没有数据时全是最矮的一截。
 */
@Composable
private fun SpectrumBars(heights: FloatArray?, peak: Int, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val spec = remember(motion) { motion.readingSettle<Float>() }
    val bars = VibrationMath.BARS
    val from = remember { FloatArray(bars) }
    val to = remember { FloatArray(bars) }
    val progress = remember { Animatable(1f) }
    val path = remember { Path() }
    LaunchedEffect(heights) {
        val p = progress.value
        for (i in 0 until bars) {
            from[i] = from[i] + (to[i] - from[i]) * p
            to[i] = heights?.getOrNull(i) ?: 0f
        }
        progress.snapTo(0f)
        progress.animateTo(1f, spec)
    }
    Canvas(modifier) {
        val gap = 2.dp.toPx()
        val w = (size.width - gap * (bars - 1)) / bars
        val minH = 4.dp.toPx()
        val top = CornerRadius(3.dp.toPx())
        val bottom = CornerRadius(2.dp.toPx())
        val p = progress.value
        for (i in 0 until bars) {
            val v = from[i] + (to[i] - from[i]) * p
            val h = (v * size.height).coerceIn(minH, size.height)
            val x = i * (w + gap)
            path.reset()
            path.addRoundRect(
                RoundRect(
                    left = x, top = size.height - h, right = x + w, bottom = size.height,
                    topLeftCornerRadius = top, topRightCornerRadius = top,
                    bottomRightCornerRadius = bottom, bottomLeftCornerRadius = bottom,
                ),
            )
            drawPath(path, if (i == peak) colors.card else colors.ink)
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
private fun VibrationPreviewFrame(state: VibrationUiState, recording: RecorderState = RecorderState.Idle) {
    ToolboxTheme(reducedMotion = true) {
        VibrationScreen(state, onBack = {}, onSelectMode = {}, onRecord = {}, onRawData = {}, recording = recording)
    }
}

@Preview(name = "测到主频", widthDp = 390, heightDp = 1000)
@Composable
private fun VibrationDetectedPreview() =
    VibrationPreviewFrame(VibrationUiState(highRateHz = 416, spectrum = sampleSpectrum(), progress = 1f))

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
