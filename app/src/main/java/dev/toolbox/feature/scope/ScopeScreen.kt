package dev.toolbox.feature.scope

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** 示波器入口。签名固定，导航图直接调用。 */
@Composable
fun ScopeRoute(nav: AppNavigator) {
    val vm = appViewModel { ScopeViewModel(it.sources.microphone) }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    ScopeScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggleFreeze = vm::toggleFreeze,
        onRawData = { nav.openDataSource(DataSourceId.MICROPHONE) },
        onRetry = vm::retry,
        onSelectTimebase = vm::selectTimebase,
    )
}

/**
 * 示波器页面（无状态）：主读数区（波形、纵轴刻度、横轴和触发状态）、三格读数（峰峰值、频率、RMS）、时基选择、参照说明。
 */
@Composable
fun ScopeScreen(
    state: ScopeUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggleFreeze: () -> Unit,
    onRawData: () -> Unit,
    onRetry: () -> Unit = {},
    onSelectTimebase: (Int) -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val frozen = state.frozen
    ToolScaffold(
        title = stringResource(R.string.tool_oscilloscope),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.scope_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (frozen) R.string.scope_frozen else R.string.scope_freeze),
                        onClick = onToggleFreeze,
                        modifier = Modifier.fillMaxWidth(),
                        active = frozen,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = frozen || (permission.isReady && state.canFreeze),
                    )
                },
                secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.scope_info_title),
                closeContentDescription = stringResource(R.string.scope_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.scope_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.scope_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.scope_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.scope_info_failure)),
                ),
            )
        },
    ) {
        val failure = state.failure
        val motion = ToolboxTheme.motion
        val slot = when {
            !permission.isReady && !frozen -> PanelSlot.Permission(permission)
            failure != null -> PanelSlot.Failure(failure)
            else -> PanelSlot.Reading
        }
        // 权限提示、出错面板、波形区之间按种类换（淡出淡入、高度过渡）；波形和读数变化不触发过渡
        AnimatedContent(
            targetState = slot,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { motion.contentSwap() },
            contentKey = { it::class },
            label = "scope-panel",
        ) { shown ->
            when (shown) {
                is PanelSlot.Permission -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.scope_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                is PanelSlot.Failure -> MicFailurePanel(shown.failure, onRetry)
                PanelSlot.Reading -> ScopePanel(state)
            }
        }
        val m = state.measurements
        val missing = stringResource(R.string.value_missing)
        val frequency = m?.frequencyHz?.let { hz ->
            val (text, khz) = ScopeMath.formatFrequency(hz)
            stringResource(if (khz) R.string.scope_khz else R.string.scope_hz, text)
        }
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.scope_peak_to_peak),
                value = m?.let { ScopeMath.formatPeakToPeak(it.peakToPeak) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.scope_frequency),
                value = frequency ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.scope_rms),
                value = m?.let { ScopeMath.formatDb(it.rmsDbfs) } ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        ControlCard(title = stringResource(R.string.scope_timebase_title)) {
            OptionGroup(
                labels = Timebase.entries.map { stringResource(R.string.scope_timebase_option, it.millisPerDivision) },
                selectedIndex = state.timebase.ordinal,
                onSelect = onSelectTimebase,
            )
        }
        NoteBar(text = stringResource(R.string.scope_reference_text), label = stringResource(R.string.ui_note_reference))
    }
}

/**
 * 主读数区：波形（4 × 4 格）和左边的纵轴刻度，下面一行是横轴（0 到时间窗）、触发状态和纵轴单位。
 * 没有波形时只画格子，纵轴只标中线的 0，下面一行说明原因（正在听、没有信号）。
 */
@Composable
private fun ScopePanel(state: ScopeUiState) {
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val trace = state.trace
    val timebase = state.timebase
    val axis = remember(typography) { typography.numericAxis.copy(fontWeight = FontWeight.Bold) }
    val unit = stringResource(R.string.scope_axis_unit)
    val axisWidth = rememberAxisWidth(axis, unit)
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val statusText = stringResource(
            when {
                trace != null && state.triggered -> R.string.scope_triggered
                trace != null -> R.string.scope_free_run
                state.noSignal -> R.string.scope_no_signal
                else -> R.string.scope_listening
            },
        )
        val description = if (trace != null) {
            stringResource(
                R.string.scope_waveform_description,
                stringResource(R.string.scope_timebase_label, timebase.millisPerDivision),
                stringResource(R.string.scope_axis_scale, ScopeMath.formatScale(state.scale)),
                statusText,
            )
        } else {
            stringResource(R.string.scope_waveform_empty, statusText)
        }
        Row(Modifier.fillMaxWidth()) {
            VerticalAxis(
                labels = remember(state.scale) { ScopeMath.axisLabels(state.scale) },
                showScale = trace != null,
                style = axis,
                color = category.onContainerSecondary,
                modifier = Modifier.width(axisWidth),
            )
            Spacer(Modifier.width(AxisGap))
            Waveform(
                trace = trace,
                scale = state.scale,
                modifier = Modifier
                    .weight(1f)
                    .semantics { contentDescription = description },
            )
        }
        val hint = when {
            state.frozen && trace == null -> R.string.scope_frozen_too_short
            trace == null && state.noSignal -> R.string.scope_no_signal_hint
            else -> null
        }
        // 说明（冻结时太短、数字静音；都不是会来回跨的门限）连同上面的间距一起展开、收起
        FollowedBy(
            value = hint,
            gap = PanelGap,
            above = {
                // 横轴和波形左右对齐；纵轴下面的空位写纵轴的单位
                Row(Modifier.fillMaxWidth().clearAndSetSemantics { }) {
                    Text(
                        text = unit,
                        style = axis,
                        color = category.onContainerSecondary,
                        textAlign = TextAlign.End,
                        modifier = Modifier.width(axisWidth),
                    )
                    Spacer(Modifier.width(AxisGap))
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.scope_axis_start), style = axis, color = category.onContainerSecondary)
                        // 两头的刻度先量，触发状态用剩下的宽度，放不下时在中间折行
                        Text(
                            text = statusText,
                            style = typography.labelSmall,
                            color = category.onContainerSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .padding(horizontal = 8.dp),
                        )
                        Text(
                            stringResource(R.string.scope_axis_end, timebase.millisPerDivision * ScopeMath.DIVISIONS_X),
                            style = axis,
                            color = category.onContainerSecondary,
                        )
                    }
                }
            },
        ) {
            Text(text = stringResource(it), style = typography.label, color = category.onContainerSecondary)
        }
    }
}

/**
 * 纵轴刻度这一栏的宽度：取所有量程下最宽的刻度（和单位）。自动换挡时刻度的位数会变，栏宽固定，
 * 波形和格子才不会跟着左右挪。只在字号、密度变了时重新量。
 */
@Composable
private fun rememberAxisWidth(style: TextStyle, unit: String): Dp {
    val measurer = rememberTextMeasurer()
    val px = remember(measurer, style, unit) {
        // 数字是等宽的（tnum），同样的写法字数越多越宽；正负号宽度可能不同，字数最多的几个都量
        val labels = ScopeMath.SCALE_STEPS.flatMap { ScopeMath.axisLabels(it) }.distinct()
        val longest = labels.maxOf { it.length }
        (labels.filter { it.length == longest } + unit).maxOf { measurer.measure(it, style).size.width }
    }
    return with(LocalDensity.current) { px.toDp() }
}

/**
 * 纵轴刻度（[ScopeMath.axisLabels]），右对齐，竖直方向对着波形区的上沿、横格线和下沿：
 * 中间三个以格线为中心，最上、最下两个分别贴顶、贴底，不出波形区。
 * 刻度文字只在量程变了时重新量；装饰性的，读屏念波形的说明（里面有每格多少 FS）。
 *
 * @param showScale 为 false（还没有波形）时只标中线的 0：这时量程没有意义。
 */
@Composable
private fun VerticalAxis(labels: List<String>, showScale: Boolean, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val layouts = remember(labels, measurer, style) { labels.map { measurer.measure(it, style) } }
    val zero = ScopeMath.DIVISIONS_Y / 2
    Canvas(modifier.height(WaveformHeight)) {
        layouts.forEachIndexed { i, layout ->
            if (!showScale && i != zero) return@forEachIndexed
            val h = layout.size.height.toFloat()
            val top = (size.height * i / ScopeMath.DIVISIONS_Y - h / 2f).coerceIn(0f, (size.height - h).coerceAtLeast(0f))
            drawText(layout, color = color, topLeft = Offset(size.width - layout.size.width, top))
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

/** 波形区的高度。 */
private val WaveformHeight = 200.dp

/** 纵轴刻度和波形之间的间距。 */
private val AxisGap = 6.dp

/**
 * 波形区：4 × 4 的格子，波形从左到右是整个时间窗，纵向 ±[ScopeMath.DIVISIONS_Y] / 2 格（每格 [scale] FS）。
 *
 * 每个点有上下两个值（时间窗里的采样比点多时取包络），按「上一点的末端离哪头近就先画哪头」连成一条线，
 * 尖峰不丢，也不会画出多余的斜线。超出上下边的部分裁掉。
 */
@Composable
private fun Waveform(trace: ScopeTrace?, scale: Float, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val path = remember { Path() }
    // 波形的线型每帧都一样，按像素宽记住，不在绘制里每帧新建
    val lineWidth = with(LocalDensity.current) { 3.dp.toPx() }
    val line = remember(lineWidth) { Stroke(width = lineWidth, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    Canvas(
        modifier
            .fillMaxWidth()
            .height(WaveformHeight)
            .clipToBounds(),
    ) {
        val grid = 2.dp.toPx()
        for (i in 1 until ScopeMath.DIVISIONS_X) {
            val x = size.width * i / ScopeMath.DIVISIONS_X
            drawLine(colors.meterOff, Offset(x, 0f), Offset(x, size.height), grid)
        }
        for (i in 1 until ScopeMath.DIVISIONS_Y) {
            val y = size.height * i / ScopeMath.DIVISIONS_Y
            drawLine(colors.meterOff, Offset(0f, y), Offset(size.width, y), grid)
        }
        if (trace == null || trace.size < 2 || scale <= 0f) return@Canvas
        val mid = size.height / 2f
        // 半屏高度对应 DIVISIONS_Y / 2 格
        val pxPerFs = mid / (scale * ScopeMath.DIVISIONS_Y / 2f)
        val limit = size.height
        fun y(v: Float): Float = (mid - v * pxPerFs).coerceIn(-limit, 2f * limit)
        path.reset()
        var lastY = 0f
        val stepX = size.width / (trace.size - 1)
        for (k in 0 until trace.size) {
            val x = k * stepX
            val lo = y(trace.min[k])
            val hi = y(trace.max[k])
            if (k == 0) {
                path.moveTo(x, lo)
                if (hi != lo) path.lineTo(x, hi)
                lastY = hi
                continue
            }
            // 不用 Pair（每个点都会装箱两个 Float）
            val loFirst = abs(lo - lastY) <= abs(hi - lastY)
            val first = if (loFirst) lo else hi
            val second = if (loFirst) hi else lo
            path.lineTo(x, first)
            if (second != first) path.lineTo(x, second)
            lastY = second
        }
        drawPath(path, colors.ink, style = line)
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
                    MicFailure.OPEN_FAILED -> R.string.scope_mic_open_failed
                    MicFailure.STREAM_ERROR -> R.string.scope_mic_stream_error
                },
            ),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(
            text = stringResource(R.string.scope_mic_retry),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

/** 预览用：220 Hz 加一点三次谐波，5 ms / 格（20 ms 的时间窗），峰值约 [amplitude] FS。 */
private fun sampleTrace(amplitude: Double = 0.4): ScopeTrace {
    val n = ScopeMath.TRACE_POINTS
    val v = FloatArray(n) { k ->
        val phase = 2 * PI * 220.0 * (k.toDouble() / (n - 1) * 0.020)
        (amplitude * (sin(phase) * 0.8 + 0.25 * sin(3 * phase + 0.6))).toFloat()
    }
    return ScopeTrace(v, v.copyOf())
}

private val sampleState = ScopeUiState(
    trace = sampleTrace(),
    triggered = true,
    scale = 0.2f,
    measurements = ScopeMeasurements(peakToPeak = 0.82f, rmsDbfs = -10.3f, frequencyHz = 220.4, triggered = true),
)

@Composable
private fun ScopePreview(state: ScopeUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        ScopeScreen(state, permission, {}, {}, {}, {})
    }
}

@Preview(name = "示波器 · 有波形", widthDp = 390, heightDp = 844)
@Composable
private fun ScopeTracePreview() = ScopePreview(sampleState)

@Preview(name = "示波器 · 很安静 · 刻度四位小数", widthDp = 360, heightDp = 800)
@Composable
private fun ScopeQuietPreview() = ScopePreview(sampleState.copy(trace = sampleTrace(amplitude = 0.0008), scale = 0.0005f))

@Preview(name = "示波器 · 已冻结 · 自由运行", widthDp = 390, heightDp = 844)
@Composable
private fun ScopeFrozenPreview() = ScopePreview(sampleState.copy(triggered = false, frozen = true))

@Preview(name = "示波器 · 没有信号", widthDp = 390, heightDp = 844)
@Composable
private fun ScopeNoSignalPreview() = ScopePreview(ScopeUiState(noSignal = true))

@Preview(name = "示波器 · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun ScopeFailedPreview() = ScopePreview(ScopeUiState(failure = MicFailure.STREAM_ERROR))

@Preview(name = "示波器 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun ScopePermissionPreview() =
    ScopePreview(ScopeUiState(), PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested))

@Preview(name = "示波器 · 360dp 大字体", widthDp = 360, heightDp = 800, fontScale = 1.5f)
@Composable
private fun ScopeNarrowPreview() = ScopePreview(
    sampleState.copy(
        timebase = Timebase.MS_1,
        measurements = ScopeMeasurements(peakToPeak = 0.0123f, rmsDbfs = -45.6f, frequencyHz = 12_345.0, triggered = true),
    ),
)
