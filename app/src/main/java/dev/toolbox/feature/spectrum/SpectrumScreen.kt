package dev.toolbox.feature.spectrum

import android.content.res.Resources
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.recordingViewModel
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.feature.sound.PreferencesCalibrationStore
import dev.toolbox.feature.sound.SoundCalibration
import dev.toolbox.ui.color
import dev.toolbox.ui.components.GlidePace
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.leavingHidden
import dev.toolbox.ui.components.rememberGlidingBars
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberPhrase
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 频谱分析仪入口。签名固定，导航图直接调用。 */
@Composable
fun SpectrumRoute(nav: AppNavigator) {
    val appContext = LocalContext.current.applicationContext
    val vm = recordingViewModel {
        // 声级计页的校准只读：这里只调 load() 和 offset()，不写
        SpectrumViewModel(
            it.sources.microphone,
            SoundCalibration(PreferencesCalibrationStore(appContext)),
            records = { it.records },
            appScope = it.appScope,
            options = it.options.of(ToolId.SPECTRUM),
        )
    }
    val state = vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    val toolName = stringResource(R.string.tool_spectrum)
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    SpectrumScreen(
        state = state,
        plots = vm.plots,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onRecord = { vm.toggleRecording(toolName) },
        onRawData = { nav.openDataSource(DataSourceId.MICROPHONE) },
        onRetry = vm::retry,
        onSelectView = vm::selectView,
        onSelectAxis = vm::selectAxis,
        onSelectAveraging = vm::selectAveraging,
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

/** 决定版式的那几样，变了才重组；读数和图不在里面。 */
private data class SpectrumLayout(
    val settings: SpectrumSettings,
    val failure: MicFailure?,
    /** 画图和刻度按这一帧实际的坐标：刚切换坐标、下一帧还没来时两者一致。 */
    val axis: FrequencyAxis,
    val nyquistHz: Float,
    val clipping: Boolean,
) {
    constructor(state: SpectrumUiState) : this(
        settings = state.settings,
        failure = state.failure,
        axis = state.frame?.axis ?: state.settings.axis,
        nyquistHz = state.nyquistHz,
        clipping = state.frame?.clipping == true,
    )
}

/**
 * 频谱分析仪页面（无状态）：主读数区（柱状图或频谱图、频率轴）、三格读数（峰值频率、峰值电平、分辨率）、
 * 显示方式 / 频率轴 / 平均的选择。
 *
 * 录制的是和显示设置无关的摘要（见 [SpectrumRecording]），所以录制中显示方式、频率轴、平均照常可以切换。
 *
 * @param state 读数在写数字的地方才读，页面本身只看 [SpectrumLayout]。
 * @param plots 两张图要画的，看着哪张收哪张。
 * @param onRecord 录制按钮：没在录就开始，在录就停止。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 */
@Composable
fun SpectrumScreen(
    state: State<SpectrumUiState>,
    plots: SpectrumPlots,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onRecord: () -> Unit,
    onRawData: () -> Unit,
    onRetry: () -> Unit = {},
    onSelectView: (Int) -> Unit = {},
    onSelectAxis: (Int) -> Unit = {},
    onSelectAveraging: (Int) -> Unit = {},
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val resources = LocalResources.current
    val layout by rememberStructure(state) { SpectrumLayout(state.value) }
    ToolScaffold(
        title = stringResource(R.string.tool_spectrum),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.spectrum_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            RecordingActionRow(
                state = recording,
                onToggle = onRecord,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismissRecording,
                // 没有权限、麦克风打不开时不能开始（在录时总能停）
                enabled = permission.isReady && layout.failure == null,
                secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.spectrum_info_title),
                closeContentDescription = stringResource(R.string.spectrum_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.spectrum_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.spectrum_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.spectrum_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.spectrum_info_failure)),
                ),
            )
        },
    ) {
        val failure = layout.failure
        val slot = when {
            !permission.isReady -> PanelSlot.Permission(permission)
            failure != null -> PanelSlot.Failure(failure)
            else -> PanelSlot.Reading
        }
        // 权限提示、出错面板、图表区之间按种类换（淡出淡入、高度过渡）；读数变化不触发过渡
        PanelSwap(target = slot, key = { it::class }, modifier = Modifier.fillMaxWidth(), label = "spectrum-panel") { shown ->
            when (shown) {
                is PanelSlot.Permission -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.spectrum_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                is PanelSlot.Failure -> MicFailurePanel(shown.failure, onRetry)
                PanelSlot.Reading -> SpectrumPanel(state, layout, plots)
            }
        }
        val settings = layout.settings
        val viewTitle = stringResource(R.string.spectrum_view_title)
        val axisTitle = stringResource(R.string.spectrum_axis_title)
        val averagingTitle = stringResource(R.string.spectrum_averaging_title)
        // 两条只有两格的并成一排，不把三条一样的开关上下叠着
        Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
            OptionGroup(
                labels = listOf(stringResource(R.string.spectrum_view_bars), stringResource(R.string.spectrum_view_spectrogram)),
                selectedIndex = settings.view.ordinal,
                onSelect = onSelectView,
                modifier = Modifier.weight(1f).semantics { contentDescription = viewTitle },
            )
            OptionGroup(
                labels = listOf(stringResource(R.string.spectrum_axis_log), stringResource(R.string.spectrum_axis_linear)),
                selectedIndex = settings.axis.ordinal,
                onSelect = onSelectAxis,
                modifier = Modifier.weight(1f).semantics { contentDescription = axisTitle },
            )
        }
        OptionGroup(
            labels = listOf(
                stringResource(R.string.spectrum_averaging_live),
                stringResource(R.string.spectrum_averaging_average),
                stringResource(R.string.spectrum_averaging_hold),
            ),
            selectedIndex = settings.averaging.ordinal,
            onSelect = onSelectAveraging,
            modifier = Modifier.semantics { contentDescription = averagingTitle },
        )
        val missing = stringResource(R.string.value_missing)
        val hz = rememberPhrase(R.string.spectrum_hz)
        val khz = rememberPhrase(R.string.spectrum_khz)
        val decibels = rememberPhrase(R.string.spectrum_db)
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.spectrum_peak_frequency),
                value = {
                    state.value.frame?.peak?.let {
                        val (text, kilo) = SpectrumMath.formatFrequency(it.frequencyHz)
                        if (kilo) khz(text) else hz(text)
                    } ?: missing
                },
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.spectrum_peak_level),
                value = { state.value.frame?.peak?.let { decibels(SpectrumMath.formatLevel(it.levelDb)) } ?: missing },
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.spectrum_resolution),
                value = { state.value.frame?.binHz?.takeIf { it > 0f }?.let { hz(SpectrumMath.formatResolution(it)) } ?: missing },
                size = ReadingCardSize.Small,
            )
        }
    }
}

private fun Resources.frequencyText(hz: Float): String {
    val (text, khz) = SpectrumMath.formatFrequency(hz)
    return getString(if (khz) R.string.spectrum_khz else R.string.spectrum_hz, text)
}

/** 读屏念的整句：[mode] 是图的显示方式，后面跟着现在的峰值或者为什么没有。 */
private fun Resources.plotDescription(mode: String, frame: SpectrumFrame?): String {
    if (frame == null || frame.bandDb == null && frame.spectrogram == null) return getString(R.string.spectrum_description_empty)
    val peak = frame.peak
    val status = when {
        peak != null -> getString(R.string.spectrum_peak, frequencyText(peak.frequencyHz))
        frame.noSignal -> getString(R.string.spectrum_no_signal)
        else -> getString(R.string.spectrum_listening)
    }
    return getString(R.string.spectrum_description, mode, status)
}

/**
 * 主读数区：柱状图 / 频谱图、频率刻度。显示方式和峰值下面的选项、读数卡里都有，这里不再写。
 * 削波时在图的左上角挂「音量过大」，不另起一行，主读数区不跳；没有信号时只是没有柱子，不另外提示。
 */
@Composable
private fun SpectrumPanel(state: State<SpectrumUiState>, layout: SpectrumLayout, plots: SpectrumPlots) {
    val category = Category.SOUND.color
    val resources = LocalResources.current
    val settings = layout.settings
    val axis = layout.axis
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val base = stringResource(
            when {
                settings.view == SpectrumView.SPECTROGRAM -> R.string.spectrum_mode_recent
                settings.axis == FrequencyAxis.LOG -> R.string.spectrum_mode_log
                else -> R.string.spectrum_mode_linear
            },
        )
        val mode = when {
            settings.view == SpectrumView.SPECTROGRAM -> base
            settings.averaging == Averaging.AVERAGE -> stringResource(R.string.spectrum_mode_average, base)
            settings.averaging == Averaging.PEAK_HOLD -> stringResource(R.string.spectrum_mode_hold, base)
            else -> base
        }
        val plot = Modifier
            .fillMaxWidth()
            .height(200.dp)
            .spoken { resources.plotDescription(mode, state.value.frame) }
        // 换显示方式、频率轴（用户点的）时旧图淡出、新图淡入；一样高，每帧的数据变化不触发
        val motion = ToolboxTheme.motion
        Box(Modifier.fillMaxWidth()) {
            AnimatedContent(
                targetState = PlotFace(settings.view, axis),
                modifier = Modifier.fillMaxWidth(),
                transitionSpec = { motion.contentSwap() },
                label = "spectrum-view",
            ) { face ->
                // 换了频率轴，淡出的那一份还画旧轴上最后的数据，不跟着跳到新轴
                val current = face.axis == axis
                val pane = plot.leavingHidden(this)
                if (face.view == SpectrumView.SPECTROGRAM) {
                    SpectrogramPlot(plots.spectrogram, face.axis, current, pane)
                } else {
                    BarsPlot(plots.bars, face.axis, current, pane)
                }
            }
            val clipping = layout.clipping
            val chip = rememberPresence(clipping)
            StatusChip(
                stringResource(R.string.spectrum_clipping),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .graphicsLayer { alpha = chip.value }
                    .then(if (clipping) Modifier else Modifier.clearAndSetSemantics { }),
            )
        }
        AnimatedContent(
            targetState = axis,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { motion.contentSwap() },
            label = "spectrum-axis",
        ) { AxisLabels(it, layout.nyquistHz) }
    }
}

/** 图的样子：显示方式和频率轴。换了才过渡。 */
private data class PlotFace(val view: SpectrumView, val axis: FrequencyAxis)

/** 主读数区的位置上放什么。 */
private sealed interface PanelSlot {
    data class Permission(val permission: PermissionUiState) : PanelSlot
    data class Failure(val failure: MicFailure) : PanelSlot
    data object Reading : PanelSlot
}

/**
 * 柱状图：[SpectrumMath.BANDS] 根柱子，高度按每个频段的电平（[SpectrumMath.fraction]）。峰值所在的那根是白色；
 * 峰值保持时每根柱子上方有一道短横线，是保持的最大值。没有数据时只画一排矮的浅色柱子；
 * 数据来了柱子从矮的长起来，没了再落回去；升得快、落得慢（[GlidePace.SOUND]）。
 *
 * @param frames 每 20 ms 一份，在绘制时读，只重画这一块。
 * @param axis 这一份图的频率轴；别的轴上的数据不画。
 * @param current 页面现在就是这个轴；false 时自己正在淡出，停在最后的样子。
 */
@Composable
private fun BarsPlot(frames: StateFlow<SpectrumFrame?>, axis: FrequencyAxis, current: Boolean, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val latest = frames.collectAsStateWhenSettled()
    val filled by rememberStructure(latest) { latest.value != null }
    val holding by rememberStructure(latest) { latest.value?.holdDb != null }
    val presence = rememberPresence(rememberLastNonNull(filled.takeIf { current }) ?: false)
    val holdPresence = rememberPresence(rememberLastNonNull(holding.takeIf { current }) ?: false)
    val last = remember { LastBars() }
    // 换走的那一张停在最后的样子淡出
    val bars = rememberGlidingBars(SpectrumMath.BANDS, GlidePace.SOUND, { latest.value?.takeIf { it.axis == axis } ?: last.frame.takeIf { !current } }) { frame, b ->
        frame.bandDb?.let { SpectrumMath.fraction(it[b]) } ?: 0f
    }
    LiveCanvas(modifier) {
        latest.value?.let { if (it.axis == axis) last.keep(it) }
        val heights = bars.read()
        val shown = last.frame
        val hold = last.hold
        val n = SpectrumMath.BANDS
        val gap = 2.dp.toPx()
        val w = (size.width - gap * (n - 1)) / n
        val minH = 4.dp.toPx()
        val radius = CornerRadius(min(3.dp.toPx(), w / 2f))
        val rise = presence.value
        val bar = lerp(colors.meterOff, colors.ink, rise)
        val peakBar = lerp(colors.meterOff, colors.card, rise)
        for (b in 0 until n) {
            val x = b * (w + gap)
            val h = max(minH, heights[b] * size.height)
            drawRoundRect(if (b == shown?.peakBand) peakBar else bar, Offset(x, size.height - h), Size(w, h), radius)
            if (hold != null) {
                val markH = 3.dp.toPx()
                val y = size.height - max(minH, SpectrumMath.fraction(hold[b]) * size.height)
                drawRect(colors.ink, Offset(x, (y - markH).coerceAtLeast(0f)), Size(w, markH), alpha = holdPresence.value)
            }
        }
    }
}

/** 柱状图最后画的那一帧和保持的最大值：没有数据以后，落下去、淡出的还是它们。只在绘制时读写，不是状态。 */
private class LastBars {
    var frame: SpectrumFrame? = null
        private set
    var hold: FloatArray? = null
        private set

    fun keep(now: SpectrumFrame) {
        frame = now
        now.holdDb?.let { hold = it }
    }
}

/**
 * 频谱图：横向是频段，纵向是时间（最上面一行最新，往下每行早 0.2 秒，共 8 秒），深浅是电平。
 * 每个格子按像素取整，相邻格子不重叠、不留缝。[axis]、[current] 同 [BarsPlot]。
 */
@Composable
private fun SpectrogramPlot(spectrogram: StateFlow<Spectrogram?>, axis: FrequencyAxis, current: Boolean, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val latest = spectrogram.collectAsStateWhenSettled()
    val filled by rememberStructure(latest) { latest.value != null }
    val presence = rememberPresence(rememberLastNonNull(filled.takeIf { current }) ?: false)
    val cells = remember { SpectrogramCells() }
    // 最后画的那一份，没有数据以后淡出的还是它；只在绘制时读写
    val last = remember { arrayOfNulls<Spectrogram>(1) }
    LiveCanvas(modifier) {
        latest.value?.let { if (it.axis == axis) last[0] = it }
        // 底：整块浅色，没有数据的地方也看得出范围
        drawRect(colors.meterOff, size = size, alpha = 0.5f)
        last[0]?.let { cells.draw(this, it.rows, colors.ink, presence.value) }
    }
}

/**
 * 频率刻度：每个标签的中心对着它的频率，贴边的往里收。第一个带「Hz」、最后一个带「kHz」，中间 1 kHz 以上写「k」。
 * 放不下的中间刻度不画：从右往左摆，最后一个一定画，前面的和右边已画的那个之间留不出 4 dp 就跳过。
 */
@Composable
private fun AxisLabels(axis: FrequencyAxis, nyquistHz: Float) {
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val style = remember(typography) { typography.numericAxis.copy(fontWeight = FontWeight.Bold) }
    val marks = SpectrumMath.axisMarks(axis, nyquistHz)
    val texts = marks.mapIndexed { i, hz ->
        val number = SpectrumMath.axisNumber(hz)
        when {
            hz == 0f -> number
            i == 0 || i == marks.lastIndex ->
                stringResource(if (hz < 1000f) R.string.spectrum_hz else R.string.spectrum_khz, number)
            hz >= 1000f -> stringResource(R.string.spectrum_k, number)
            else -> number
        }
    }
    val positions = marks.map { SpectrumMath.position(it, axis, nyquistHz) }
    Layout(
        content = { texts.forEach { Text(it, style = style, color = category.onContainerSecondary, maxLines = 1) } },
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val placeables = measurables.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val height = placeables.maxOfOrNull { it.height } ?: 0
        val gap = 4.dp.roundToPx()
        val xs = placeables.mapIndexed { i, p ->
            val center = positions[i] * width
            (center - p.width / 2f).roundToInt().coerceIn(0, max(0, width - p.width))
        }
        layout(width, height) {
            var limit = Int.MAX_VALUE
            for (i in placeables.indices.reversed()) {
                val p = placeables[i]
                if (i == placeables.lastIndex || xs[i] + p.width + gap <= limit) {
                    p.place(xs[i], 0)
                    limit = xs[i]
                }
            }
        }
    }
}

/** 麦克风打不开或中途断了：占主读数区的位置，说明原因，给「重试」。 */
@Composable
private fun MicFailurePanel(failure: MicFailure, onRetry: () -> Unit) {
    InstrumentPanel(
        containerColor = Category.SOUND.color.container,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text(
            text = stringResource(
                when (failure) {
                    MicFailure.OPEN_FAILED -> R.string.spectrum_mic_open_failed
                    MicFailure.STREAM_ERROR -> R.string.spectrum_mic_stream_error
                },
            ),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(
            text = stringResource(R.string.spectrum_mic_retry),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

/** 预览用：一个 440 Hz 附近的峰，加上往高频慢慢下降的底噪。 */
private fun sampleBands(t: Double = 0.0): FloatArray = FloatArray(SpectrumMath.BANDS) { b ->
    val x = b / (SpectrumMath.BANDS - 1.0)
    val tone = 55.0 * exp(-((x - 0.39) / 0.04).let { it * it })
    (28.0 + 22.0 * (1 - x) + tone + 3 * sin(t + b * 1.3)).toFloat()
}

private fun sampleFrame(averaging: Averaging = Averaging.LIVE, clipping: Boolean = false) = SpectrumFrame(
    axis = FrequencyAxis.LOG,
    averaging = averaging,
    bandDb = sampleBands(),
    holdDb = if (averaging == Averaging.PEAK_HOLD) sampleBands().map { it + 6f }.toFloatArray() else null,
    peak = SpectrumPeak(441.2f, 78.4f),
    peakBand = 16,
    spectrogram = Spectrogram(FrequencyAxis.LOG, List(SpectrumMath.SPECTROGRAM_ROWS) { r -> sampleBands(r * 0.4 + PI) }),
    binHz = 48_000f / 4096,
    nyquistHz = 24_000f,
    noSignal = false,
    clipping = clipping,
)

@Composable
private fun SpectrumPreview(
    state: SpectrumUiState,
    permission: PermissionUiState = granted,
    recording: RecorderState = RecorderState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        val plots = remember(state) {
            SpectrumPlots(MutableStateFlow(state.frame?.takeIf { it.bandDb != null }), MutableStateFlow(state.frame?.spectrogram))
        }
        SpectrumScreen(rememberUpdatedState(state), plots, permission, {}, {}, {}, {}, recording = recording)
    }
}

@Preview(name = "频谱分析仪 · 柱状", widthDp = 390, heightDp = 844)
@Composable
private fun SpectrumBarsPreview() = SpectrumPreview(SpectrumUiState(frame = sampleFrame(), sourceName = "未处理"))

@Preview(name = "频谱分析仪 · 录制中", widthDp = 390, heightDp = 844)
@Composable
private fun SpectrumRecordingPreview() = SpectrumPreview(
    SpectrumUiState(frame = sampleFrame(), sourceName = "未处理"),
    recording = RecorderState.Recording("p", 83_000_000_000, 1_660, 98_765),
)

@Preview(name = "频谱分析仪 · 峰值保持 · 削波", widthDp = 390, heightDp = 844)
@Composable
private fun SpectrumHoldPreview() = SpectrumPreview(
    SpectrumUiState(
        settings = SpectrumSettings(averaging = Averaging.PEAK_HOLD),
        frame = sampleFrame(Averaging.PEAK_HOLD, clipping = true),
        sourceName = "语音识别",
        calibrationDb = -2.5f,
    ),
)

@Preview(name = "频谱分析仪 · 频谱图", widthDp = 390, heightDp = 844)
@Composable
private fun SpectrumSpectrogramPreview() = SpectrumPreview(
    SpectrumUiState(settings = SpectrumSettings(view = SpectrumView.SPECTROGRAM), frame = sampleFrame()),
)

@Preview(name = "频谱分析仪 · 线性轴 · 没有信号", widthDp = 390, heightDp = 844)
@Composable
private fun SpectrumNoSignalPreview() = SpectrumPreview(
    SpectrumUiState(
        settings = SpectrumSettings(axis = FrequencyAxis.LINEAR),
        frame = SpectrumFrame(
            FrequencyAxis.LINEAR, Averaging.LIVE, null, null, null, -1, null, 48_000f / 4096, 24_000f,
            noSignal = true, clipping = false,
        ),
    ),
)

@Preview(name = "频谱分析仪 · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun SpectrumFailedPreview() = SpectrumPreview(SpectrumUiState(failure = MicFailure.OPEN_FAILED))

@Preview(name = "频谱分析仪 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun SpectrumPermissionPreview() =
    SpectrumPreview(SpectrumUiState(), PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Denied))

@Preview(name = "频谱分析仪 · 360dp 大字体", widthDp = 360, heightDp = 800, fontScale = 1.5f)
@Composable
private fun SpectrumNarrowPreview() = SpectrumPreview(
    SpectrumUiState(
        settings = SpectrumSettings(axis = FrequencyAxis.LINEAR, averaging = Averaging.AVERAGE),
        frame = sampleFrame(Averaging.AVERAGE).let {
            SpectrumFrame(
                FrequencyAxis.LINEAR, Averaging.AVERAGE, it.bandDb, null, SpectrumPeak(12_345f, -3.2f), 20,
                it.spectrogram, 44_100f / 4096, 22_050f, noSignal = false, clipping = false,
            )
        },
        nyquistHz = 22_050f,
    ),
)
