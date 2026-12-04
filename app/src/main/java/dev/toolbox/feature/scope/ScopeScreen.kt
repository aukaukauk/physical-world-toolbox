package dev.toolbox.feature.scope

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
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
import dev.toolbox.ui.components.StatusChip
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
 * 示波器页面（无状态）：主读数区（时基、触发状态、波形）、三格读数（峰峰值、频率、RMS）、时基选择、参照说明。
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
 * 主读数区：时基标签和触发状态、波形（4 × 4 格）、横轴（0 到时间窗）和纵向量程。
 * 没有波形时只画格子，右上角说明原因（正在听、没有信号）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScopePanel(state: ScopeUiState) {
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val trace = state.trace
    val timebase = state.timebase
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val chip = stringResource(R.string.scope_timebase_chip, timebase.millisPerDivision)
        val statusText = stringResource(
            when {
                trace != null && state.triggered -> R.string.scope_triggered
                trace != null -> R.string.scope_free_run
                state.noSignal -> R.string.scope_no_signal
                else -> R.string.scope_listening
            },
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(chip)
            Text(
                text = statusText,
                style = typography.sectionLabel,
                color = category.onContainerSecondary,
                modifier = Modifier.padding(vertical = 6.dp),
            )
        }
        val description = if (trace != null) {
            stringResource(R.string.scope_waveform_description, chip, statusText)
        } else {
            stringResource(R.string.scope_waveform_empty)
        }
        Waveform(
            trace = trace,
            scale = state.scale,
            modifier = Modifier.semantics { contentDescription = description },
        )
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
                Row(Modifier.fillMaxWidth().clearAndSetSemantics { }, horizontalArrangement = Arrangement.SpaceBetween) {
                    val axis = remember(typography) { typography.numericAxis.copy(fontWeight = FontWeight.Bold) }
                    Text(stringResource(R.string.scope_axis_start), style = axis, color = category.onContainerSecondary)
                    Text(
                        text = if (trace != null) {
                            stringResource(R.string.scope_axis_scale, ScopeMath.formatScale(state.scale))
                        } else {
                            stringResource(R.string.scope_axis_scale_auto)
                        },
                        style = typography.labelSmall,
                        color = category.onContainerSecondary,
                    )
                    Text(
                        stringResource(R.string.scope_axis_end, timebase.millisPerDivision * ScopeMath.DIVISIONS_X),
                        style = axis,
                        color = category.onContainerSecondary,
                    )
                }
            },
        ) {
            Text(text = stringResource(it), style = typography.label, color = category.onContainerSecondary)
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
            .height(200.dp)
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

/** 预览用：220 Hz 加一点三次谐波，5 ms / 格（20 ms 的时间窗）。 */
private fun sampleTrace(): ScopeTrace {
    val n = ScopeMath.TRACE_POINTS
    val v = FloatArray(n) { k ->
        val phase = 2 * PI * 220.0 * (k.toDouble() / (n - 1) * 0.020)
        (0.4 * (sin(phase) * 0.8 + 0.25 * sin(3 * phase + 0.6))).toFloat()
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
