package dev.toolbox.feature.spectrum

import android.content.res.Resources
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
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
import dev.toolbox.ui.components.FullContent
import dev.toolbox.ui.components.FullPanel
import dev.toolbox.ui.components.FullPanelLayer
import dev.toolbox.ui.components.GlidePace
import dev.toolbox.ui.components.InfoSheet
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
import dev.toolbox.ui.components.opensFull
import dev.toolbox.ui.components.rememberFullPanel
import dev.toolbox.ui.components.rememberGlidingBars
import dev.toolbox.ui.components.rememberPhrase
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.components.still
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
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
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

/** 决定版式的那几样，变了才重组；读数和图不在里面。 */
private data class SpectrumLayout(
    val settings: SpectrumSettings,
    val failure: MicFailure?,
    val nyquistHz: Float,
    val clipping: Boolean,
) {
    constructor(state: SpectrumUiState) : this(
        settings = state.settings,
        failure = state.failure,
        nyquistHz = state.nyquistHz,
        clipping = state.frame?.clipping == true,
    )
}

/**
 * 频谱分析仪页面（无状态）：主读数区（柱状图或频谱图、频率轴）、显示方式的选择、两格读数（峰值频率、峰值电平）。
 *
 * 录制的是和显示设置无关的摘要（见 [SpectrumRecording]），所以录制中显示方式照常可以切换。
 *
 * @param state 读数在写数字的地方才读，页面本身只看 [SpectrumLayout]。
 * @param plots 两张图要画的，看着哪张收哪张。
 * @param onRecord 录制按钮：没在录就开始，在录就停止。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 * @param fullscreen 一开始就全屏，预览用。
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
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
    fullscreen: Boolean = false,
) {
    val full = rememberFullPanel(initial = fullscreen)
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val resources = LocalResources.current
    val layout by rememberStructure(state) { SpectrumLayout(state.value) }
    val failure = layout.failure
    val slot = when {
        !permission.isReady -> PanelSlot.Permission(permission)
        failure != null -> PanelSlot.Failure(failure)
        else -> PanelSlot.Reading
    }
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
                title = stringResource(R.string.tool_spectrum),
                what = stringResource(R.string.spectrum_info_what),
                principle = stringResource(R.string.spectrum_info_principle),
                usage = stringResource(R.string.spectrum_info_usage),
            )
            FullPanelLayer(full, category.container, available = slot == PanelSlot.Reading) { SpectrumFull(state, layout, plots) }
        },
    ) {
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
                PanelSlot.Reading -> SpectrumPanel(state, layout, plots, full)
            }
        }
        val viewTitle = stringResource(R.string.spectrum_view_title)
        OptionGroup(
            labels = listOf(stringResource(R.string.spectrum_view_bars), stringResource(R.string.spectrum_view_spectrogram)),
            selectedIndex = layout.settings.view.ordinal,
            onSelect = onSelectView,
            modifier = Modifier.semantics { contentDescription = viewTitle },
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
private fun SpectrumPanel(state: State<SpectrumUiState>, layout: SpectrumLayout, plots: SpectrumPlots, full: FullPanel) {
    val category = Category.SOUND.color
    val resources = LocalResources.current
    val view = layout.settings.view
    val bars = full.still(plots.bars)
    val spectrogram = full.still(plots.spectrogram)
    InstrumentPanel(
        category.container,
        Modifier.opensFull(full, ToolboxTheme.shapes.panel, category.container),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val mode = stringResource(if (view == SpectrumView.SPECTROGRAM) R.string.spectrum_mode_recent else R.string.spectrum_view_bars)
        val plot = Modifier
            .fillMaxWidth()
            .height(250.dp)
            .spoken { resources.plotDescription(mode, state.value.frame) }
        // 换显示方式（用户点的）时旧图淡出、新图淡入；一样高，每帧的数据变化不触发
        val motion = ToolboxTheme.motion
        Box(Modifier.fillMaxWidth()) {
            AnimatedContent(
                targetState = view,
                modifier = Modifier.fillMaxWidth(),
                transitionSpec = { motion.contentSwap() },
                label = "spectrum-view",
            ) { shown ->
                val pane = plot.leavingHidden(this)
                if (shown == SpectrumView.SPECTROGRAM) SpectrogramPlot(spectrogram, pane) else BarsPlot(bars, pane)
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
        AxisLabels(layout.nyquistHz)
    }
}

/** 横过来的大图：现在看着的那张图和频率刻度。 */
@Composable
private fun SpectrumFull(state: State<SpectrumUiState>, layout: SpectrumLayout, plots: SpectrumPlots) {
    val resources = LocalResources.current
    val spectrogram = layout.settings.view == SpectrumView.SPECTROGRAM
    val mode = stringResource(if (spectrogram) R.string.spectrum_mode_recent else R.string.spectrum_view_bars)
    FullContent {
        val plot = Modifier
            .fillMaxWidth()
            .weight(1f)
            .spoken { resources.plotDescription(mode, state.value.frame) }
        if (spectrogram) SpectrogramPlot(plots.spectrogram, plot) else BarsPlot(plots.bars, plot)
        Spacer(Modifier.height(12.dp))
        AxisLabels(layout.nyquistHz, wide = true)
    }
}

/** 主读数区的位置上放什么。 */
private sealed interface PanelSlot {
    data class Permission(val permission: PermissionUiState) : PanelSlot
    data class Failure(val failure: MicFailure) : PanelSlot
    data object Reading : PanelSlot
}

/**
 * 柱状图：[SpectrumMath.BANDS] 根柱子，高度按每个频段的电平（[SpectrumMath.fraction]）。峰值所在的那根是白色；
 * 每根柱子上方的短横线是这个频段最近的最大值，停一会儿再落下来。没有数据时只画一排矮的浅色柱子；
 * 数据来了柱子从矮的长起来，没了再落回去；升得快、落得慢（[GlidePace.SOUND]）。
 *
 * @param frames 每 20 ms 一份，在绘制时读，只重画这一块。
 */
@Composable
private fun BarsPlot(frames: StateFlow<SpectrumFrame?>, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val latest = frames.collectAsStateWhenSettled()
    val filled by rememberStructure(latest) { latest.value != null }
    val presence = rememberPresence(filled)
    val last = remember { LastPeak() }
    val bars = rememberGlidingBars(SpectrumMath.BANDS, GlidePace.SOUND, { latest.value }) { frame, b ->
        frame.bandDb?.let { SpectrumMath.fraction(it[b]) } ?: 0f
    }
    // 横线和柱子升降的快慢一样，最大值不比现在的低，所以横线总在柱子上面
    val marks = rememberGlidingBars(SpectrumMath.BANDS, GlidePace.SOUND, { latest.value }) { frame, b ->
        frame.markDb?.let { SpectrumMath.fraction(it[b]) } ?: 0f
    }
    LiveCanvas(modifier) {
        latest.value?.let { last.band = it.peakBand }
        val heights = bars.read()
        val tops = marks.read()
        val n = SpectrumMath.BANDS
        val gap = 2.dp.toPx()
        val w = (size.width - gap * (n - 1)) / n
        val minH = 4.dp.toPx()
        val radius = CornerRadius(min(3.dp.toPx(), w / 2f))
        val markH = 2.5.dp.toPx()
        val markGap = 2.dp.toPx()
        val markRadius = CornerRadius(markH / 2f)
        val rise = presence.value
        val bar = lerp(colors.meterOff, colors.ink, rise)
        val peakBar = lerp(colors.meterOff, colors.card, rise)
        for (b in 0 until n) {
            val x = b * (w + gap)
            val h = max(minH, heights[b] * size.height)
            drawRoundRect(if (b == last.band) peakBar else bar, Offset(x, size.height - h), Size(w, h), radius)
            // 贴着底的不画：没有声音的频段只有一截矮柱子
            val top = tops[b] * size.height
            if (top > minH) {
                val y = (size.height - max(h, top) - markGap - markH).coerceAtLeast(0f)
                drawRoundRect(colors.ink, Offset(x, y), Size(w, markH), markRadius, alpha = 0.55f)
            }
        }
    }
}

/** 柱状图最后画的峰值在哪一根：没有数据以后，柱子落下去时白的还是它。只在绘制时读写，不是状态。 */
private class LastPeak {
    var band = -1
}

/** 频谱图：横向是频段，纵向是时间（最上面最新，往下共 8 秒），深浅是电平。直接画在面板的底色上，安静的地方就是底色。 */
@Composable
private fun SpectrogramPlot(spectrogram: StateFlow<Spectrogram?>, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val latest = spectrogram.collectAsStateWhenSettled()
    val filled by rememberStructure(latest) { latest.value != null }
    val presence = rememberPresence(filled)
    val image = remember { SpectrogramImage() }
    // 最后画的那一份，没有数据以后淡出的还是它；只在绘制时读写
    val last = remember { arrayOfNulls<Spectrogram>(1) }
    LiveCanvas(modifier) {
        latest.value?.let { last[0] = it }
        last[0]?.let { image.draw(this, it, colors.ink, presence.value) }
    }
}

/**
 * 频率刻度：每个标签的中心对着它的频率，贴边的往里收。第一个带「Hz」、最后一个带「kHz」，中间 1 kHz 以上写「k」。
 * 放不下的中间刻度不画：从右往左摆，最后一个一定画，前面的和右边已画的那个之间留不出 4 dp 就跳过。
 */
@Composable
private fun AxisLabels(nyquistHz: Float, wide: Boolean = false) {
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val style = remember(typography) { typography.numericAxis.copy(fontWeight = FontWeight.Bold) }
    val marks = SpectrumMath.axisMarks(nyquistHz, wide)
    val texts = marks.mapIndexed { i, hz ->
        val number = SpectrumMath.axisNumber(hz)
        when {
            i == 0 || i == marks.lastIndex ->
                stringResource(if (hz < 1000f) R.string.spectrum_hz else R.string.spectrum_khz, number)
            hz >= 1000f -> stringResource(R.string.spectrum_k, number)
            else -> number
        }
    }
    val positions = marks.map { SpectrumMath.position(it, nyquistHz) }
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

/** 预览用的频谱图：一段一段的人声，每段有几个谐波，音高慢慢变；底下是低频多一些的噪声。 */
private fun sampleSpectrogram(): Spectrogram {
    val noise = Random(3)
    return Spectrogram(
        List(SpectrumMath.SPECTROGRAM_ROWS) { r ->
            val voiced = r % 50 < 38
            val pitch = 180.0 + 40 * sin(r / 23.0)
            FloatArray(SpectrumMath.SPECTROGRAM_COLUMNS) { c ->
                val x = (c + 0.5) / SpectrumMath.SPECTROGRAM_COLUMNS
                var db = 26.0 - 16 * x + 8 * noise.nextDouble()
                if (voiced) {
                    for (k in 1..8) {
                        val at = SpectrumMath.position((pitch * k).toFloat(), 24_000f)
                        db = max(db, 74.0 - 4 * k - ((x - at) / 0.006).let { it * it } * 6)
                    }
                }
                db.toFloat()
            }
        },
    )
}

private fun sampleFrame(clipping: Boolean = false) = SpectrumFrame(
    bandDb = sampleBands(),
    markDb = sampleBands().mapIndexed { b, db -> db + 4f + 3f * sin(b * 0.9f) }.toFloatArray(),
    peak = SpectrumPeak(441.2f, 78.4f),
    peakBand = 16,
    spectrogram = sampleSpectrogram(),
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
    fullscreen: Boolean = false,
) {
    ToolboxTheme(reducedMotion = true) {
        val plots = remember(state) {
            SpectrumPlots(MutableStateFlow(state.frame?.takeIf { it.bandDb != null }), MutableStateFlow(state.frame?.spectrogram))
        }
        SpectrumScreen(rememberUpdatedState(state), plots, permission, {}, {}, {}, {}, recording = recording, fullscreen = fullscreen)
    }
}

@Preview(name = "频谱分析仪 · 柱状", widthDp = 390, heightDp = 844)
@Composable
private fun SpectrumBarsPreview() = SpectrumPreview(SpectrumUiState(frame = sampleFrame()))

@Preview(name = "频谱分析仪 · 全屏", widthDp = 390, heightDp = 844)
@Composable
private fun SpectrumFullPreview() = SpectrumPreview(SpectrumUiState(frame = sampleFrame()), fullscreen = true)

@Preview(name = "频谱分析仪 · 录制中", widthDp = 390, heightDp = 844)
@Composable
private fun SpectrumRecordingPreview() = SpectrumPreview(
    SpectrumUiState(frame = sampleFrame()),
    recording = RecorderState.Recording("p", 83_000_000_000, 1_660, 98_765),
)

@Preview(name = "频谱分析仪 · 削波", widthDp = 390, heightDp = 844)
@Composable
private fun SpectrumClippingPreview() = SpectrumPreview(SpectrumUiState(frame = sampleFrame(clipping = true)))

@Preview(name = "频谱分析仪 · 频谱图", widthDp = 390, heightDp = 844)
@Composable
private fun SpectrumSpectrogramPreview() = SpectrumPreview(
    SpectrumUiState(settings = SpectrumSettings(view = SpectrumView.SPECTROGRAM), frame = sampleFrame()),
)

@Preview(name = "频谱分析仪 · 没有信号", widthDp = 390, heightDp = 844)
@Composable
private fun SpectrumNoSignalPreview() = SpectrumPreview(
    SpectrumUiState(frame = SpectrumFrame(null, null, null, -1, null, 48_000f / 4096, 24_000f, noSignal = true, clipping = false)),
)

@Preview(name = "频谱分析仪 · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun SpectrumFailedPreview() = SpectrumPreview(SpectrumUiState(failure = MicFailure.OPEN_FAILED))

@Preview(name = "频谱分析仪 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun SpectrumPermissionPreview() =
    SpectrumPreview(SpectrumUiState(), PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Denied))

@Preview(name = "频谱分析仪 · 360dp 大字体", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun SpectrumNarrowPreview() = SpectrumPreview(SpectrumUiState(frame = sampleFrame()))
