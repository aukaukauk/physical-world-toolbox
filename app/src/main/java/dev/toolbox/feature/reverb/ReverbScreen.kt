package dev.toolbox.feature.reverb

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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.feature.actimer.FollowedBy
import dev.toolbox.feature.actimer.MicPanelSwitch
import dev.toolbox.feature.actimer.PanelNoteText
import dev.toolbox.feature.actimer.StopWhenHidden
import dev.toolbox.feature.actimer.SwappingPanelNote
import dev.toolbox.feature.actimer.formatFixed
import dev.toolbox.feature.actimer.noSignalNoteText
import dev.toolbox.ui.color
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sin

/** 混响时间入口。签名固定，导航图直接调用。 */
@Composable
fun ReverbRoute(nav: AppNavigator) {
    val vm = appViewModel { ReverbViewModel(it.sources.microphone) }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setPermitted(gate.state.isReady) }
    StopWhenHidden(state.measuring, vm::stop)
    // 测量时在等一声拍手、再录它的衰减：马达那一下可能被当成激励声或混进衰减，测量期间整个界面不出触感
    QuietHaptics(active = state.measuring, reason = "reverb-measuring")
    ReverbScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggle = vm::toggle,
        onRawData = { nav.openDataSource(DataSourceId.MICROPHONE) },
        onRetry = vm::retry,
    )
}

/** 混响时间页面（无状态）。 */
@Composable
fun ReverbScreen(
    state: ReverbUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onRawData: () -> Unit,
    onRetry: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val missing = stringResource(R.string.value_missing)
    val result = state.result
    ToolScaffold(
        title = stringResource(R.string.tool_reverb_rt60),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.reverb_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.measuring) R.string.reverb_stop else R.string.reverb_start),
                        onClick = onToggle,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.measuring,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = state.measuring || (permission.isReady && state.available),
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
                title = stringResource(R.string.reverb_info_title),
                closeContentDescription = stringResource(R.string.reverb_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.reverb_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.reverb_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.reverb_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.reverb_info_failure)),
                ),
            )
        },
    ) {
        MicPanelSwitch(
            permission = permission,
            failure = state.failure,
            rationale = stringResource(R.string.reverb_rationale),
            onPermissionAction = onPermissionAction,
            onRetry = onRetry,
            label = "reverb-panel",
        ) { ReverbPanel(state) }
        ReadingCardRow {
            ReadingCard(stringResource(R.string.reverb_t20), result?.t20?.let { seconds(it) } ?: missing, dark = true, size = ReadingCardSize.Small)
            ReadingCard(stringResource(R.string.reverb_t30), result?.t30?.let { seconds(it) } ?: missing, size = ReadingCardSize.Small)
            ReadingCard(stringResource(R.string.reverb_edt), result?.edt?.let { seconds(it) } ?: missing, size = ReadingCardSize.Small)
        }
        NoteBar(text = stringResource(R.string.reverb_usage_text), label = stringResource(R.string.ui_note_usage))
        NoteBar(text = stringResource(R.string.reverb_reference_text), label = stringResource(R.string.ui_note_reference))
    }
}

@Composable
private fun seconds(value: Double): String = stringResource(R.string.reverb_seconds_value, formatFixed(value, 2))

@Composable
private fun ReverbPanel(state: ReverbUiState) {
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val result = state.result
    val status = when {
        !state.measuring -> if (state.outcome != null) R.string.reverb_status_last else R.string.reverb_status_idle
        state.phase == ReverbPhase.ARMED -> R.string.reverb_status_armed
        state.phase == ReverbPhase.CAPTURING -> R.string.reverb_status_capturing
        else -> R.string.reverb_status_preparing
    }
    val rt = result?.rt60
    val valueText = rt?.let { formatFixed(it, 2) } ?: stringResource(R.string.value_missing)
    val description = stringResource(R.string.reverb_reading_description, valueText)
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(status), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        // 测完多出来的一行（像什么房间 / 动态范围不够）：连同间距一起展开、收起
        val compare = result?.let {
            if (rt != null) {
                stringResource(R.string.reverb_compare, stringResource(roomFor(rt)))
            } else {
                stringResource(R.string.reverb_no_t20, it.dynamicRangeDb.roundToInt())
            }
        }
        FollowedBy(
            value = compare,
            gap = 12.dp,
            above = {
                HeroReading(
                    value = valueText,
                    unit = stringResource(R.string.reverb_unit_seconds),
                    style = typography.readingPanel,
                    modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
                )
            },
        ) {
            Text(text = it, style = typography.bodyStrong, color = category.onContainerSecondary)
        }
        DecayCurve(result)
        PanelStatus(state)
    }
}

/**
 * 主读数区下方的一段说明：测量中是下一步做什么，测完是结果好不好、为什么没测成。
 * 换一种说明时淡出淡入、高度平滑过渡（数字静音这一条要静音持续一会儿才出现，不会来回开合）。
 */
@Composable
private fun PanelStatus(state: ReverbUiState) {
    SwappingPanelNote(panelNote(state), label = "reverb-note")
}

@Composable
private fun panelNote(state: ReverbUiState): PanelNoteText {
    val snapshot = state.snapshot
    if (state.measuring) {
        return when {
            snapshot?.noSignal == true -> noSignalNoteText()
            state.interrupted -> PanelNoteText(
                R.string.reverb_interrupted,
                stringResource(R.string.reverb_interrupted),
                stringResource(R.string.reverb_interrupted_hint),
            )
            state.phase == ReverbPhase.ARMED -> note(R.string.reverb_hint_armed)
            state.phase == ReverbPhase.CAPTURING -> note(R.string.reverb_hint_capturing)
            else -> note(R.string.reverb_hint_preparing)
        }
    }
    return when (val outcome = state.outcome) {
        null -> note(R.string.reverb_hint_idle)
        is ReverbOutcome.Failure -> when (outcome.reason) {
            ReverbFailure.TOO_QUIET -> note(R.string.reverb_fail_quiet, R.string.reverb_fail_quiet_hint)
            ReverbFailure.TOO_SHORT -> note(R.string.reverb_fail_short, R.string.reverb_fail_short_hint)
            ReverbFailure.INTERFERED -> note(R.string.reverb_fail_interfered, R.string.reverb_fail_interfered_hint)
        }
        is ReverbOutcome.Success -> {
            val r = outcome.result
            val warnings = buildList {
                if (r.clipped) add(stringResource(R.string.reverb_warn_clipped))
                if (r.curved) add(stringResource(R.string.reverb_warn_curved))
            }
            PanelNoteText(
                key = R.string.reverb_quality,
                title = stringResource(R.string.reverb_quality, r.dynamicRangeDb.roundToInt()),
                detail = warnings.takeIf { it.isNotEmpty() }?.joinToString(separator = "\n"),
            )
        }
    }
}

/** 一段说明，种类就是标题的资源号。 */
@Composable
private fun note(title: Int, detail: Int? = null): PanelNoteText =
    PanelNoteText(title, stringResource(title), detail?.let { stringResource(it) })

private fun roomFor(rt60: Double): Int = when {
    rt60 < 0.35 -> R.string.reverb_room_studio
    rt60 < 0.65 -> R.string.reverb_room_living
    rt60 < 1.0 -> R.string.reverb_room_classroom
    rt60 < 2.0 -> R.string.reverb_room_hall
    else -> R.string.reverb_room_cathedral
}

/**
 * 衰减曲线：峰值起每 10 ms 一点的能量（相对峰值，dB），纵轴 0 到 −60 dB（虚线），横轴从 0 到能装下整条曲线的整半秒。
 * 还没有结果时只画虚线。
 */
@Composable
private fun DecayCurve(result: ReverbResult?) {
    val colors = ToolboxTheme.colors
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val curve = result?.curveDb
    val step = result?.curveStepSeconds ?: ReverbMath.CURVE_STEP_SECONDS
    val spanSeconds = curveSpan(curve, step)
    val path = remember { Path() }
    val description = stringResource(R.string.reverb_curve_description)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(120.dp)
            .semantics { contentDescription = description },
    ) {
        val inset = 4.dp.toPx()
        val top = inset
        val bottom = size.height - inset
        val floorDb = -ReverbResult.CURVE_FLOOR_DB
        drawLine(
            color = colors.ink.copy(alpha = 0.3f),
            start = Offset(0f, bottom),
            end = Offset(size.width, bottom),
            strokeWidth = 2.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 6.dp.toPx())),
        )
        if (curve == null || curve.isEmpty()) return@Canvas
        path.reset()
        val count = minOf(curve.size, ((spanSeconds / step).toInt() + 1))
        for (i in 0 until count) {
            val x = (i * step / spanSeconds).toFloat() * size.width
            val y = top + (-curve[i] / floorDb).coerceIn(0f, 1f) * (bottom - top)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, colors.ink, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        NumericText(stringResource(R.string.reverb_axis_top), style = typography.numericAxis, color = category.onContainerSecondary)
        NumericText(stringResource(R.string.reverb_axis_floor), style = typography.numericAxis, color = category.onContainerSecondary)
        NumericText(
            stringResource(R.string.reverb_seconds_value, formatFixed(spanSeconds, 1)),
            style = typography.numericAxis,
            color = category.onContainerSecondary,
        )
    }
}

/** 横轴长度：能装下整条曲线的整半秒，1–6 s；没有曲线时 1.5 s。 */
internal fun curveSpan(curve: FloatArray?, stepSeconds: Double): Double {
    if (curve == null || curve.isEmpty()) return DEFAULT_SPAN_SECONDS
    val seconds = (curve.size - 1) * stepSeconds
    return (ceil(seconds / 0.5) * 0.5).coerceIn(1.0, ReverbEngine.MAX_CAPTURE_SECONDS)
}

private const val DEFAULT_SPAN_SECONDS = 1.5

// ---- 预览 ----

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

/** 预览用的结果：RT60 0.62 s 的衰减，带一点起伏，落到 −54 dB 的噪声里。 */
private fun sampleResult(clipped: Boolean = false): ReverbResult {
    val step = ReverbMath.CURVE_STEP_SECONDS
    val curve = FloatArray(110) { i ->
        val t = i * step
        val decay = -60.0 * t / 0.62 + 1.5 * sin(i * 1.7)
        maxOf(decay, -54.0 + 2 * sin(i * 3.0)).toFloat().coerceIn(-60f, 0f)
    }
    return ReverbResult(
        t20 = 0.60, t30 = 0.63, edt = 0.55, dynamicRangeDb = 47.6, t20Linearity = 0.997, clipped = clipped,
        curveDb = curve, curveStepSeconds = step,
    )
}

@Composable
private fun ReverbPreview(state: ReverbUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        ReverbScreen(state, permission, {}, {}, {}, {})
    }
}

@Preview(name = "混响时间 · 结果", widthDp = 390, heightDp = 844)
@Composable
private fun ReverbResultPreview() = ReverbPreview(ReverbUiState(outcome = ReverbOutcome.Success(sampleResult())))

@Preview(name = "混响时间 · 等拍手", widthDp = 390, heightDp = 844)
@Composable
private fun ReverbArmedPreview() = ReverbPreview(
    ReverbUiState(measuring = true, snapshot = ReverbSnapshot(ReverbPhase.ARMED), outcome = ReverbOutcome.Success(sampleResult())),
)

@Preview(name = "混响时间 · 没有信号", widthDp = 390, heightDp = 844)
@Composable
private fun ReverbNoSignalPreview() = ReverbPreview(
    ReverbUiState(measuring = true, snapshot = ReverbSnapshot(ReverbPhase.ARMED, noSignal = true)),
)

@Preview(name = "混响时间 · 动态范围不够", widthDp = 390, heightDp = 844)
@Composable
private fun ReverbShortRangePreview() = ReverbPreview(
    ReverbUiState(
        outcome = ReverbOutcome.Success(
            ReverbResult(
                t20 = null, t30 = null, edt = 0.58, dynamicRangeDb = 28.4, t20Linearity = null, clipped = true,
                curveDb = sampleResult().curveDb.map { maxOf(it, -28f) }.toFloatArray(), curveStepSeconds = ReverbMath.CURVE_STEP_SECONDS,
            ),
        ),
    ),
)

@Preview(name = "混响时间 · 被打断", widthDp = 390, heightDp = 844)
@Composable
private fun ReverbInterferedPreview() = ReverbPreview(ReverbUiState(outcome = ReverbOutcome.Failure(ReverbFailure.INTERFERED)))

@Preview(name = "混响时间 · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun ReverbFailedPreview() = ReverbPreview(ReverbUiState(measuring = true, failure = MicFailure.STREAM_ERROR))

@Preview(name = "混响时间 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun ReverbPermissionPreview() = ReverbPreview(
    ReverbUiState(),
    PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.PermanentlyDenied),
)

@Preview(name = "混响时间 · 360dp 大字体", widthDp = 360, heightDp = 800, fontScale = 1.5f)
@Composable
private fun ReverbNarrowPreview() = ReverbPreview(ReverbUiState(outcome = ReverbOutcome.Success(sampleResult(clipped = true))))
