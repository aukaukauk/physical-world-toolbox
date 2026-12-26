package dev.toolbox.feature.voice

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.max
import kotlin.math.sin

/** 嗓音音高入口。签名固定，导航图直接调用。 */
@Composable
fun VoiceRoute(nav: AppNavigator) {
    val vm = appViewModel { VoiceViewModel(it.sources.microphone) }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    KeepScreenOn(gate.state.isReady && !state.paused && state.failure == null)
    VoiceScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onTogglePause = vm::togglePause,
        onClear = vm::clear,
        onRetry = vm::retry,
    )
}

/**
 * 嗓音音高页面（无状态）：主读数区（最近 10 秒的音高曲线，纵轴左边两根竖条是两段参考范围）、
 * 两格读数（中位数、常用范围）。
 */
@Composable
fun VoiceScreen(
    state: VoiceUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onTogglePause: () -> Unit,
    onClear: () -> Unit,
    onRetry: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val paused = state.paused
    ToolScaffold(
        title = stringResource(R.string.tool_voice_pitch),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.voice_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (paused) R.string.voice_paused else R.string.voice_pause),
                        onClick = onTogglePause,
                        modifier = Modifier.fillMaxWidth(),
                        active = paused,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = paused || permission.isReady,
                    )
                },
                secondary = {
                    SecondaryActionButton(stringResource(R.string.voice_clear), onClear, enabled = state.hasData)
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.voice_info_title),
                closeContentDescription = stringResource(R.string.voice_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.voice_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.voice_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.voice_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.voice_info_failure)),
                ),
            )
        },
    ) {
        val failure = state.failure
        val slot = when {
            !permission.isReady && !paused -> PanelSlot.Permission(permission)
            failure != null -> PanelSlot.Failure(failure)
            else -> PanelSlot.Reading
        }
        // 权限提示、出错面板、读数区之间按种类换；读数变化不触发过渡
        PanelSwap(target = slot, key = { it::class }, modifier = Modifier.fillMaxWidth(), label = "voice-panel") { shown ->
            when (shown) {
                is PanelSlot.Permission -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.voice_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                is PanelSlot.Failure -> MicFailurePanel(shown.failure, onRetry)
                PanelSlot.Reading -> VoicePanel(state)
            }
        }
        val stats = state.stats
        val missing = stringResource(R.string.value_missing)
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.voice_median),
                value = stats?.let { stringResource(R.string.voice_hz, VoiceMath.formatHz(it.medianHz)) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.voice_range),
                value = stats?.let { stringResource(R.string.voice_hz, VoiceMath.formatRange(it.lowHz, it.highHz)) } ?: missing,
                size = ReadingCardSize.Small,
            )
        }
    }
}

/** 主读数区：最近 10 秒的曲线；这会儿的音高是曲线末端的圆点。 */
@Composable
private fun VoicePanel(state: VoiceUiState) {
    val category = Category.SOUND.color
    InstrumentPanel(category.container) {
        val current = state.currentHz
        val currentDescription = if (current != null) {
            stringResource(R.string.voice_reading_description, VoiceMath.formatHz(current))
        } else {
            stringResource(R.string.voice_no_reading_description)
        }
        val stats = state.stats
        val traceDescription = if (stats != null) {
            stringResource(
                R.string.voice_trace_description,
                VoiceMath.formatHz(stats.medianHz),
                VoiceMath.formatRange(stats.lowHz, stats.highHz),
            )
        } else {
            stringResource(R.string.voice_trace_description_empty)
        }
        val description = stringResource(R.string.voice_panel_description, currentDescription, traceDescription)
        VoicePlot(
            trace = state.trace,
            medianHz = stats?.medianHz,
            live = current != null,
            modifier = Modifier
                .fillMaxWidth()
                .height(PlotHeight)
                .clearAndSetSemantics { contentDescription = description },
        )
    }
}

private val PlotHeight = 280.dp
private val AxisGutter = 34.dp
private val StripGutter = 26.dp

/**
 * 音高曲线：纵轴是线性的频率（[VoiceMath.AXIS_LOW_HZ]..[VoiceMath.AXIS_HIGH_HZ]），右边标 100、150、200、250 Hz；
 * 左边两根竖条是两段参考范围（深的在低处，白的在高处，中间重叠）。曲线最新的点在最右边，正在说话时末端画一个圆点；
 * 有中位数时画一条虚线。圆点、虚线、清空时的曲线都淡入淡出，淡出时画最后的样子。
 */
@Composable
private fun VoicePlot(trace: VoiceTrace, medianHz: Double?, live: Boolean, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val density = LocalDensity.current
    val line = remember(density) { with(density) { Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round) } }
    val dash = remember(density) {
        with(density) { Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))) }
    }
    val path = remember { Path() }
    val traced = trace.values.any { !it.isNaN() }
    val shownTrace = rememberLastNonNull(trace.takeIf { traced }) ?: trace
    val tracePresence = rememberPresence(traced)
    val shownMedian = rememberLastNonNull(medianHz)
    val medianPresence = rememberPresence(medianHz != null)
    val end = if (live) trace.values.lastOrNull()?.takeUnless { it.isNaN() } else null
    val shownEnd = rememberLastNonNull(end)
    val dotPresence = rememberPresence(end != null)
    BoxWithConstraints(modifier) {
        val plotHeight = maxHeight
        // 两段参考范围：纵轴左边的两根竖条，深的在低处，白的在高处
        Canvas(Modifier.fillMaxSize()) {
            val w = 8.dp.toPx()
            val radius = CornerRadius(w / 2f)
            val lowTop = yOf(VoiceMath.LOW_BAND_TO_HZ)
            drawRoundRect(
                color = colors.ink.copy(alpha = 0.45f),
                topLeft = Offset(0f, lowTop),
                size = Size(w, yOf(VoiceMath.LOW_BAND_FROM_HZ) - lowTop),
                cornerRadius = radius,
            )
            val highTop = yOf(VoiceMath.HIGH_BAND_TO_HZ)
            drawRoundRect(
                color = colors.card,
                topLeft = Offset(w + 3.dp.toPx(), highTop),
                size = Size(w, yOf(VoiceMath.HIGH_BAND_FROM_HZ) - highTop),
                cornerRadius = radius,
            )
        }
        Canvas(
            Modifier
                .fillMaxSize()
                .padding(start = StripGutter, end = AxisGutter)
                .clip(ToolboxTheme.shapes.swatch),
        ) {
            drawRect(colors.ink.copy(alpha = 0.05f))
            for (hz in VoiceMath.GRID_HZ) {
                val y = yOf(hz.toDouble())
                drawLine(colors.ink.copy(alpha = 0.10f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
            }
            if (shownMedian != null) {
                val y = yOf(shownMedian)
                drawLine(
                    color = colors.ink.copy(alpha = 0.6f * medianPresence.value),
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = dash.width,
                    pathEffect = dash.pathEffect,
                )
            }
            drawTrace(shownTrace.values, path, line, colors.ink, tracePresence.value)
            if (shownEnd != null) {
                val radius = DotRadius.toPx()
                drawCircle(colors.ink, radius, Offset(size.width - radius, yOf(shownEnd.toDouble())), alpha = dotPresence.value)
            }
        }
        // 刻度数字：右边一列，竖直方向对准网格线
        for (hz in VoiceMath.GRID_HZ) {
            AxisLabel(
                text = hz.toString(),
                centerY = plotHeight * (1f - VoiceMath.axisFraction(hz.toDouble())),
                modifier = Modifier.align(Alignment.TopEnd),
                color = category.onContainerSecondary,
                style = typography.numericAxis,
            )
        }
    }
}

/** 一个刻度文字，竖直居中在 [centerY]。 */
@Composable
private fun AxisLabel(text: String, centerY: Dp, modifier: Modifier, color: Color, style: TextStyle) {
    Text(
        text = text,
        style = style,
        color = color,
        modifier = modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
            layout(placeable.width, placeable.height) {
                placeable.place(0, centerY.roundToPx() - placeable.height / 2)
            }
        },
    )
}

private fun DrawScope.yOf(hz: Double): Float = size.height * (1f - VoiceMath.axisFraction(hz))

/** 正在说话时曲线末端的圆点。 */
private val DotRadius = 5.dp

/** 曲线：NaN 处断开；单独一个点画成小圆点。 */
private fun DrawScope.drawTrace(values: FloatArray, path: Path, line: Stroke, ink: Color, alpha: Float) {
    if (values.isEmpty()) return
    // 末端留出圆点的半径，圆点不被裁掉
    val step = (size.width - DotRadius.toPx()) / max(1, values.size - 1)
    path.reset()
    var penDown = false
    for (i in values.indices) {
        val v = values[i]
        if (v.isNaN()) {
            penDown = false
            continue
        }
        val x = i * step
        val y = yOf(v.toDouble())
        val isolated = !penDown && (i + 1 >= values.size || values[i + 1].isNaN())
        if (isolated) {
            drawCircle(ink, radius = line.width / 2f, center = Offset(x, y), alpha = alpha)
        } else if (penDown) {
            path.lineTo(x, y)
        } else {
            path.moveTo(x, y)
        }
        penDown = true
    }
    drawPath(path, ink, alpha = alpha, style = line)
}

/** 主读数区的位置上放什么。 */
private sealed interface PanelSlot {
    data class Permission(val permission: PermissionUiState) : PanelSlot
    data class Failure(val failure: MicFailure) : PanelSlot
    data object Reading : PanelSlot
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
                    MicFailure.OPEN_FAILED -> R.string.voice_mic_open_failed
                    MicFailure.STREAM_ERROR -> R.string.voice_mic_stream_error
                },
            ),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(
            text = stringResource(R.string.voice_mic_retry),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

/** 预览用的一段说话：几句话之间有停顿，每句里几个音节，句尾往下走。 */
private fun sampleTrace(centerHz: Double, spreadHz: Double): VoiceTrace {
    val n = VoiceTracker.TRACE_POINTS
    val values = FloatArray(n) { i ->
        val t = i / 50.0
        // 每 2.5 秒说 1.9 秒；每个音节 0.38 秒，音节之间断 0.06 秒
        val phrase = t % 2.5
        if (phrase > 1.9 || phrase % 0.38 > 0.32) {
            Float.NaN
        } else {
            val fall = (0.95 - phrase) / 0.95 * spreadHz * 0.55
            val lilt = sin(phrase % 0.38 / 0.32 * Math.PI) * spreadHz * 0.16
            val drift = sin(t * 1.3 + 0.5) * spreadHz * 0.2
            (centerHz + fall + lilt + drift).toFloat()
        }
    }
    return VoiceTrace(values)
}

private val speaking = VoiceUiState(
    trace = sampleTrace(centerHz = 168.0, spreadHz = 26.0).let { t ->
        // 最后几个点正在说话
        VoiceTrace(t.values.copyOf().also { v -> for (k in 1..8) v[v.size - k] = 176f + (8 - k) * 0.6f })
    },
    currentHz = 180.0,
    stats = VoiceStats(medianHz = 171.4, lowHz = 148.2, highHz = 197.6, voicedSeconds = 23.0),
)

@Composable
private fun VoicePreview(state: VoiceUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        VoiceScreen(state, permission, {}, {}, {}, {})
    }
}

@Preview(name = "嗓音音高 · 说话中", widthDp = 390, heightDp = 844)
@Composable
private fun VoiceSpeakingPreview() = VoicePreview(speaking)

@Preview(name = "嗓音音高 · 低一些的声音", widthDp = 390, heightDp = 844)
@Composable
private fun VoiceLowPreview() = VoicePreview(
    VoiceUiState(
        trace = sampleTrace(centerHz = 116.0, spreadHz = 18.0),
        stats = VoiceStats(medianHz = 117.3, lowHz = 101.5, highHz = 136.0, voicedSeconds = 41.0),
    ),
)

@Preview(name = "嗓音音高 · 已暂停", widthDp = 390, heightDp = 844)
@Composable
private fun VoicePausedPreview() = VoicePreview(speaking.copy(currentHz = null, paused = true))

@Preview(name = "嗓音音高 · 等待说话", widthDp = 390, heightDp = 844)
@Composable
private fun VoiceWaitingPreview() = VoicePreview(VoiceUiState())

@Preview(name = "嗓音音高 · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun VoiceFailedPreview() = VoicePreview(VoiceUiState(failure = MicFailure.OPEN_FAILED))

@Preview(name = "嗓音音高 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun VoicePermissionPreview() =
    VoicePreview(VoiceUiState(), PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested))

@Preview(name = "嗓音音高 · 360dp 大字体", widthDp = 360, heightDp = 800, fontScale = 1.5f)
@Composable
private fun VoiceNarrowPreview() = VoicePreview(speaking)
