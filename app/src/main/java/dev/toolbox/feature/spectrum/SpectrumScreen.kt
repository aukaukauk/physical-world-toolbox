package dev.toolbox.feature.spectrum

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.feature.sound.PreferencesCalibrationStore
import dev.toolbox.feature.sound.SoundCalibration
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import java.util.Locale
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** 频谱分析仪入口。签名固定，导航图直接调用。 */
@Composable
fun SpectrumRoute(nav: AppNavigator) {
    val appContext = LocalContext.current.applicationContext
    val vm = appViewModel {
        // 声级计页的校准只读：这里只调 load() 和 offset()，不写
        SpectrumViewModel(
            it.sources.microphone,
            SoundCalibration(PreferencesCalibrationStore(appContext)),
            records = { it.records },
            appScope = it.appScope,
        )
    }
    val state by vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、切到后台：录制停止并保存（麦克风这时也关了）
    StopRecordingWhenHidden(vm.recorder)
    val toolName = stringResource(R.string.tool_spectrum)
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    SpectrumScreen(
        state = state,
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

/**
 * 频谱分析仪页面（无状态）：主读数区（显示方式、峰值、柱状图或频谱图、频率轴）、三格读数（峰值频率、峰值电平、分辨率）、
 * 显示方式 / 频率轴 / 平均的选择、参照说明。
 *
 * 录制的是和显示设置无关的摘要（见 [SpectrumRecording]），所以录制中显示方式、频率轴、平均照常可以切换。
 *
 * @param onRecord 录制按钮：没在录就开始，在录就停止。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 */
@Composable
fun SpectrumScreen(
    state: SpectrumUiState,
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
    val settings = state.settings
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
                enabled = permission.isReady && state.failure == null,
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
        val failure = state.failure
        val motion = ToolboxTheme.motion
        val slot = when {
            !permission.isReady -> PanelSlot.Permission(permission)
            failure != null -> PanelSlot.Failure(failure)
            else -> PanelSlot.Reading
        }
        // 权限提示、出错面板、图表区之间按种类换（淡出淡入、高度过渡）；读数变化不触发过渡
        AnimatedContent(
            targetState = slot,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { motion.contentSwap() },
            contentKey = { it::class },
            label = "spectrum-panel",
        ) { shown ->
            when (shown) {
                is PanelSlot.Permission -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.spectrum_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                is PanelSlot.Failure -> MicFailurePanel(shown.failure, onRetry)
                PanelSlot.Reading -> SpectrumPanel(state)
            }
        }
        val frame = state.frame
        val peak = frame?.peak
        val missing = stringResource(R.string.value_missing)
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.spectrum_peak_frequency),
                value = peak?.let { frequencyText(it.frequencyHz) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.spectrum_peak_level),
                value = peak?.let { stringResource(R.string.spectrum_db, SpectrumMath.formatLevel(it.levelDb)) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.spectrum_resolution),
                value = frame?.binHz?.takeIf { it > 0f }
                    ?.let { stringResource(R.string.spectrum_hz, SpectrumMath.formatResolution(it)) } ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        ControlCard(title = stringResource(R.string.spectrum_view_title)) {
            OptionGroup(
                labels = listOf(stringResource(R.string.spectrum_view_bars), stringResource(R.string.spectrum_view_spectrogram)),
                selectedIndex = settings.view.ordinal,
                onSelect = onSelectView,
            )
        }
        ControlCard(title = stringResource(R.string.spectrum_axis_title)) {
            OptionGroup(
                labels = listOf(stringResource(R.string.spectrum_axis_log), stringResource(R.string.spectrum_axis_linear)),
                selectedIndex = settings.axis.ordinal,
                onSelect = onSelectAxis,
            )
        }
        ControlCard(title = stringResource(R.string.spectrum_averaging_title)) {
            OptionGroup(
                labels = listOf(
                    stringResource(R.string.spectrum_averaging_live),
                    stringResource(R.string.spectrum_averaging_average),
                    stringResource(R.string.spectrum_averaging_hold),
                ),
                selectedIndex = settings.averaging.ordinal,
                onSelect = onSelectAveraging,
            )
        }
        val calibration = if (state.calibrationDb != 0f) {
            stringResource(R.string.spectrum_calibrated, signed(state.calibrationDb))
        } else {
            stringResource(R.string.spectrum_uncalibrated)
        }
        val sourceName = state.sourceName
        NoteBar(
            text = if (sourceName != null) {
                stringResource(R.string.spectrum_reference_source, sourceName, calibration)
            } else {
                stringResource(R.string.spectrum_reference_no_source, calibration)
            },
            label = stringResource(R.string.ui_note_reference),
        )
    }
}

/** 校准偏移，带正负号（负号「−」），一位小数。 */
private fun signed(db: Float): String {
    val text = String.format(Locale.ROOT, "%.1f", db)
    return if (db > 0f) "+$text" else text.replace('-', '−')
}

@Composable
private fun frequencyText(hz: Float): String {
    val (text, khz) = SpectrumMath.formatFrequency(hz)
    return stringResource(if (khz) R.string.spectrum_khz else R.string.spectrum_hz, text)
}

/**
 * 主读数区：显示方式标签和峰值（或状态）、柱状图 / 频谱图、频率刻度。
 * 削波时多一个红色提示；没有信号时下面说明原因。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpectrumPanel(state: SpectrumUiState) {
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val settings = state.settings
    val frame = state.frame
    // 画图和刻度按这一帧实际的坐标：刚切换坐标、下一帧还没来时两者一致
    val axis = frame?.axis ?: settings.axis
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
        val peak = frame?.peak
        val status = when {
            peak != null -> stringResource(R.string.spectrum_peak, frequencyText(peak.frequencyHz))
            frame?.noSignal == true -> stringResource(R.string.spectrum_no_signal)
            else -> stringResource(R.string.spectrum_listening)
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(mode)
            if (frame?.clipping == true) StatusChip(stringResource(R.string.spectrum_clipping), tone = ChipTone.Alert)
            Text(
                text = status,
                style = typography.sectionLabel,
                color = category.onContainerSecondary,
                modifier = Modifier.padding(vertical = 6.dp),
            )
        }
        val hasData = frame?.bandDb != null || frame?.spectrogram != null
        val description = if (hasData) {
            stringResource(R.string.spectrum_description, mode, status)
        } else {
            stringResource(R.string.spectrum_description_empty)
        }
        val plot = Modifier
            .fillMaxWidth()
            .height(200.dp)
            .semantics { contentDescription = description }
        // 换显示方式（用户点的）时两种图交叉淡化；两种图一样高，只按显示方式过渡，每帧的数据变化不触发
        val motion = ToolboxTheme.motion
        AnimatedContent(
            targetState = settings.view,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { motion.contentSwap() },
            label = "spectrum-view",
        ) { view ->
            if (view == SpectrumView.SPECTROGRAM) {
                SpectrogramPlot(frame?.spectrogram, plot)
            } else {
                BarsPlot(frame, plot)
            }
        }
        // 「没有信号」的说明（数字静音，进入有延时、退出立刻）连同上面的间距一起展开、收起
        FollowedBy(
            value = (frame?.noSignal == true).takeIf { it },
            gap = PanelGap,
            above = { AxisLabels(axis, state.nyquistHz) },
        ) {
            Text(
                text = stringResource(R.string.spectrum_no_signal_hint),
                style = typography.label,
                color = category.onContainerSecondary,
            )
        }
    }
}

/** 主读数区的位置上放什么。 */
private sealed interface PanelSlot {
    data class Permission(val permission: PermissionUiState) : PanelSlot
    data class Failure(val failure: MicFailure) : PanelSlot
    data object Reading : PanelSlot
}

/** 读数区里各块之间的间距。 */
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

/**
 * 柱状图：[SpectrumMath.BANDS] 根柱子，高度按每个频段的电平（[SpectrumMath.fraction]）。峰值所在的那根是白色；
 * 峰值保持时每根柱子上方有一道短横线，是保持的最大值。没有数据时只画一排矮的浅色柱子。
 */
@Composable
private fun BarsPlot(frame: SpectrumFrame?, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    Canvas(modifier) {
        val n = SpectrumMath.BANDS
        val gap = 2.dp.toPx()
        val w = (size.width - gap * (n - 1)) / n
        val minH = 4.dp.toPx()
        val radius = CornerRadius(min(3.dp.toPx(), w / 2f))
        val bands = frame?.bandDb
        val hold = frame?.holdDb
        for (b in 0 until n) {
            val x = b * (w + gap)
            val h = if (bands != null) max(minH, SpectrumMath.fraction(bands[b]) * size.height) else minH
            val color: Color = when {
                bands == null -> colors.meterOff
                b == frame.peakBand -> colors.card
                else -> colors.ink
            }
            drawRoundRect(color, Offset(x, size.height - h), Size(w, h), radius)
            if (hold != null) {
                val markH = 3.dp.toPx()
                val y = size.height - max(minH, SpectrumMath.fraction(hold[b]) * size.height)
                drawRect(colors.ink, Offset(x, (y - markH).coerceAtLeast(0f)), Size(w, markH))
            }
        }
    }
}

/**
 * 频谱图：横向是频段，纵向是时间（最上面一行最新，往下每行早 0.2 秒，共 8 秒），深浅是电平。
 * 每个格子按像素取整，相邻格子不重叠、不留缝。
 */
@Composable
private fun SpectrogramPlot(spectrogram: Spectrogram?, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    Canvas(modifier) {
        val cols = SpectrumMath.BANDS
        val rows = SpectrumMath.SPECTROGRAM_ROWS
        // 底：整块浅色，没有数据的地方也看得出范围
        drawRect(colors.meterOff, size = size, alpha = 0.5f)
        val data = spectrogram?.rows ?: return@Canvas
        for ((r, row) in data.withIndex()) {
            if (r >= rows) break
            val y0 = floor(size.height * r / rows)
            val y1 = floor(size.height * (r + 1) / rows)
            for (c in 0 until cols) {
                val f = SpectrumMath.fraction(row[c])
                if (f <= 0f) continue
                val x0 = floor(size.width * c / cols)
                val x1 = floor(size.width * (c + 1) / cols)
                drawRect(colors.ink, Offset(x0, y0), Size(x1 - x0, y1 - y0), alpha = f)
            }
        }
    }
}

/** 频率刻度：每个标签的中心对着它的频率，贴边的往里收。第一个带「Hz」、最后一个带「kHz」，中间 1 kHz 以上写「k」。 */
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
        layout(width, height) {
            placeables.forEachIndexed { i, p ->
                val center = positions[i] * width
                val x = (center - p.width / 2f).roundToInt().coerceIn(0, max(0, width - p.width))
                p.place(x, 0)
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
    spectrogram = Spectrogram(List(SpectrumMath.SPECTROGRAM_ROWS) { r -> sampleBands(r * 0.4 + PI) }),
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
        SpectrumScreen(state, permission, {}, {}, {}, {}, recording = recording)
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
