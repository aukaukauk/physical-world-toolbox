package dev.toolbox.feature.sonar

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.AudioPageEffects
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.message
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 声呐测距入口。签名固定，导航图直接调用。 */
@Composable
fun SonarRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel { SonarViewModel(context, it.sources.microphone) }
    // 转场走完再订阅（输出路由的监听也在这时才注册）；转场期间是初始状态，读数「—」
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    AudioPageEffects(playing = state.measuring, onStop = vm::stop)
    // 测量时靠麦克风听回声：马达那一下可能被当成回波，测量期间整个界面不出触感
    QuietHaptics(active = state.measuring, reason = "sonar-measuring")
    // 测量中权限被收回：停
    LaunchedEffect(gate.state.isReady) { if (!gate.state.isReady) vm.stop() }
    SonarScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggle = vm::toggle,
        onPingOnce = vm::pingOnce,
        onStepTemp = vm::stepTemp,
        onRetry = vm::retry,
    )
}

/** 声呐测距页面（无状态）。 */
@Composable
fun SonarScreen(
    state: SonarUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onPingOnce: () -> Unit,
    onStepTemp: (up: Boolean) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SIZE_ANGLE.color
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val missing = stringResource(R.string.value_missing)
    val ready = permission.isReady
    ToolScaffold(
        title = stringResource(R.string.tool_sonar),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.sonar_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.measuring) R.string.sonar_stop else R.string.sonar_start),
                        onClick = onToggle,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.measuring,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = ready,
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(R.string.sonar_once),
                        onClick = onPingOnce,
                        enabled = ready && !state.measuring,
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.sonar_info_title),
                closeContentDescription = stringResource(R.string.sonar_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.sonar_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.sonar_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.sonar_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.sonar_info_failure)),
                ),
            )
        },
    ) {
        val failure = state.measure.failure
        val slot = when {
            !ready -> PanelSlot.Permission(permission)
            failure != null -> PanelSlot.Failure(failure)
            else -> PanelSlot.Reading
        }
        // 权限提示、出错面板、读数区之间换的时候淡出淡入、高度平滑过渡；只按种类换，读数变化不触发
        AnimatedContent(
            targetState = slot,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { motion.contentSwap() },
            contentKey = { it::class },
            label = "sonar-panel",
        ) { s ->
            when (s) {
                is PanelSlot.Permission -> PermissionPrompt(
                    state = s.permission,
                    rationale = stringResource(R.string.sonar_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                is PanelSlot.Failure -> FailurePanel(s.failure, onRetry)
                PanelSlot.Reading -> SonarPanel(state, missing)
            }
        }
        ReadingCardRow {
            ReadingCard(
                stringResource(R.string.sonar_speed),
                SonarMath.formatSpeed(state.speed),
                dark = true,
                size = ReadingCardSize.Small,
            )
            ReadingCard(stringResource(R.string.sonar_snr), SonarMath.formatSnr(state.snrDb) ?: missing, size = ReadingCardSize.Small)
            ReadingCard(
                stringResource(R.string.sonar_recent),
                SonarMath.formatDistanceWithUnit(state.recentMedian) ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        // 插上耳机、连上蓝牙时出现的提醒：连同间距一起展开、收起
        FollowedBy(
            value = state.route.takeIf { state.externalOutput },
            gap = ToolboxDimens.SectionGapCompact,
            above = {
                ControlCard {
                    StepperRow(
                        value = SonarMath.formatTemp(state.tempC),
                        caption = stringResource(R.string.sonar_temp_caption),
                        onDecrement = { onStepTemp(false) },
                        onIncrement = { onStepTemp(true) },
                        canDecrement = state.canColder,
                        canIncrement = state.canWarmer,
                        decrementContentDescription = stringResource(R.string.sonar_colder),
                        incrementContentDescription = stringResource(R.string.sonar_warmer),
                    )
                }
            },
        ) { route ->
            NoteBar(
                text = stringResource(R.string.sonar_warn_external, stringResource(route.label)),
                label = stringResource(R.string.ui_note_caution),
                tone = NoteTone.Caution,
            )
        }
        NoteBar(text = stringResource(R.string.sonar_limit), label = stringResource(R.string.ui_note_limit))
        NoteBar(text = stringResource(R.string.sonar_formula), label = stringResource(R.string.ui_note_formula))
        NoteBar(
            text = stringResource(R.string.sonar_caution),
            label = stringResource(R.string.ui_note_caution),
            tone = NoteTone.Caution,
        )
    }
}

/** 主读数区：状态、距离、回波延迟、回波图。 */
@Composable
private fun SonarPanel(state: SonarUiState, missing: String) {
    val category = Category.SIZE_ANGLE.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val statusText = stringResource(
        when (state.status) {
            SonarStatus.READY -> R.string.sonar_status_ready
            SonarStatus.STARTING -> R.string.sonar_status_starting
            SonarStatus.MEASURING -> R.string.sonar_status_measuring
            SonarStatus.LAST_RESULT -> R.string.sonar_status_last
            SonarStatus.NOT_HEARD -> R.string.sonar_status_not_heard
            SonarStatus.NO_ECHO -> R.string.sonar_status_no_echo
        },
    )
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(PanelGap)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(statusText)
            Spacer(Modifier.weight(1f))
            StatusChip(stringResource(R.string.sonar_rough), tone = ChipTone.Track)
        }
        HeroReading(
            value = SonarMath.formatDistance(state.distance) ?: missing,
            unit = stringResource(R.string.sonar_unit_m),
            style = typography.readingPanel,
        )
        Text(
            text = stringResource(R.string.sonar_delay, SonarMath.formatDelayMillis(state.measure.delaySeconds) ?: missing),
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
        )
        EchoPlot(state.measure.trace)
        // 拔耳机、被抢走音频焦点时的说明：连同间距一起展开、收起
        FollowedBy(
            value = state.measure.stopReason?.message,
            gap = PanelGap,
            above = {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    listOf(R.string.sonar_axis_emit, R.string.sonar_axis_mid, R.string.sonar_axis_end)
                        .forEach { NumericText(stringResource(it), style = typography.numericAxis, color = category.onContainerSecondary) }
                }
            },
        ) {
            Text(stringResource(it), style = typography.bodyStrong, color = colors.ink)
        }
    }
}

/**
 * 回波图：直达声起 30 ms 的相关包络（纵轴是相对直达声的 dB），认定的回波处画一条竖线。还没有数据时是一条平线。
 */
@Composable
private fun EchoPlot(trace: EchoTrace?) {
    val ink = ToolboxTheme.colors.ink
    val off = ToolboxTheme.colors.meterOff
    val description = stringResource(R.string.sonar_plot_description)
    val path = remember { Path() }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(110.dp)
            .semantics { contentDescription = description },
    ) {
        val stroke = 3.dp.toPx()
        val top = stroke
        val bottom = size.height - stroke
        if (trace == null) {
            drawLine(off, Offset(0f, bottom), Offset(size.width, bottom), strokeWidth = stroke, cap = StrokeCap.Round)
            return@Canvas
        }
        trace.echoAt?.let { at ->
            val x = at * size.width
            drawLine(off, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx())
        }
        path.reset()
        val n = trace.points.size
        trace.points.forEachIndexed { i, v ->
            val x = if (n > 1) i * size.width / (n - 1) else 0f
            val y = bottom - v * (bottom - top)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, ink, style = Stroke(width = stroke, join = StrokeJoin.Round, cap = StrokeCap.Round))
    }
}

/** 主读数区的位置上放什么：权限提示、出错面板、读数区。按种类过渡（[AnimatedContent] 的 contentKey）。 */
private sealed interface PanelSlot {
    data class Permission(val permission: PermissionUiState) : PanelSlot
    data class Failure(val failure: MicFailure) : PanelSlot
    data object Reading : PanelSlot
}

/** 主读数区里各行的间距。 */
private val PanelGap = 12.dp

/**
 * [above] 下面跟一块可有可无的内容（[value] 为 null 时没有）：出现、消失时连同上面的间距 [gap] 一起展开、收起，
 * 外层列的固定间距不会在动画开始或结束时跳一下。收起的过程中画的是最后一次的值。「减少动态效果」时直接出现、消失。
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

/** 麦克风打不开或中途断了：占主读数区的位置，说明原因，给「重试」。 */
@Composable
private fun FailurePanel(failure: MicFailure, onRetry: () -> Unit) {
    InstrumentPanel(
        containerColor = Category.SIZE_ANGLE.color.container,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text(
            text = stringResource(
                when (failure) {
                    MicFailure.OPEN_FAILED -> R.string.sonar_mic_open_failed
                    MicFailure.STREAM_ERROR -> R.string.sonar_mic_stream_error
                },
            ),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(
            text = stringResource(R.string.sonar_mic_retry),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

private fun previewTrace(echo: Float): EchoTrace {
    val points = List(SonarMath.TRACE_POINTS) { i ->
        val x = i.toFloat() / SonarMath.TRACE_POINTS
        val direct = 1f - x * 8f
        val bump = 0.62f - kotlin.math.abs(x - echo) * 30f
        maxOf(0.18f + 0.04f * ((i * 7) % 5) / 5f, direct, bump)
    }
    return EchoTrace(points, echo)
}

@Composable
private fun SonarPreview(state: SonarUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        SonarScreen(state, permission, {}, {}, {}, {}, {}, {})
    }
}

@Preview(name = "声呐 · 未测量", widthDp = 390, heightDp = 844)
@Composable
private fun SonarIdlePreview() = SonarPreview(SonarUiState())

@Preview(name = "声呐 · 测量中", widthDp = 390, heightDp = 844)
@Composable
private fun SonarMeasuringPreview() = SonarPreview(
    SonarUiState(
        measure = SonarMeasure(
            mode = SonarMode.CONTINUOUS,
            lastPing = PingResult(heard = true, delaySeconds = 0.0138, snrDb = 14.2),
            trace = previewTrace(0.46f),
            delaySeconds = 0.0138,
            recent = listOf(0.0137, 0.0138, 0.0139),
        ),
    ),
)

@Preview(name = "声呐 · 没听到 · 接着耳机 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun SonarNotHeardPreview() = SonarPreview(
    SonarUiState(
        tempC = -5,
        measure = SonarMeasure(lastPing = PingResult(heard = false), stopReason = StopReason.BECOMING_NOISY),
        route = OutputRoute.WIRED,
    ),
)

@Preview(name = "声呐 · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun SonarFailurePreview() = SonarPreview(SonarUiState(measure = SonarMeasure(failure = MicFailure.OPEN_FAILED)))

@Preview(name = "声呐 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun SonarPermissionPreview() = SonarPreview(
    SonarUiState(),
    PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested),
)
