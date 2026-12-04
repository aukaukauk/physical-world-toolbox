package dev.toolbox.feature.timegrapher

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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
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
import dev.toolbox.feature.actimer.MicPanelSwitch
import dev.toolbox.feature.actimer.PanelNoteText
import dev.toolbox.feature.actimer.StopWhenHidden
import dev.toolbox.feature.actimer.SwappingPanelNote
import dev.toolbox.feature.actimer.formatFixed
import dev.toolbox.feature.actimer.formatSigned
import dev.toolbox.feature.actimer.noSignalNoteText
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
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
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/** 校表仪入口。签名固定，导航图直接调用。 */
@Composable
fun TimegrapherRoute(nav: AppNavigator) {
    val vm = appViewModel { TimegrapherViewModel(it.sources.microphone) }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setPermitted(gate.state.isReady) }
    StopWhenHidden(state.listening, vm::stop)
    // 测量时贴着表听嘀嗒：马达那一下会混进拾音，测量期间整个界面不出触感
    QuietHaptics(active = state.listening, reason = "timegrapher-listening")
    TimegrapherScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggle = vm::toggle,
        onRawData = { nav.openDataSource(DataSourceId.MICROPHONE) },
        onSelectBph = vm::selectBph,
        onLiftDown = vm::decreaseLiftAngle,
        onLiftUp = vm::increaseLiftAngle,
        onRetry = vm::retry,
    )
}

/** 校表仪页面（无状态）。 */
@Composable
fun TimegrapherScreen(
    state: TimegrapherUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onRawData: () -> Unit,
    onSelectBph: (Int) -> Unit,
    onLiftDown: () -> Unit,
    onLiftUp: () -> Unit,
    onRetry: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val missing = stringResource(R.string.value_missing)
    val analysis = state.analysis
    ToolScaffold(
        title = stringResource(R.string.tool_timegrapher),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.timegrapher_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.listening) R.string.timegrapher_stop else R.string.timegrapher_start),
                        onClick = onToggle,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.listening,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = state.listening || (permission.isReady && state.available),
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
                title = stringResource(R.string.timegrapher_info_title),
                closeContentDescription = stringResource(R.string.timegrapher_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.timegrapher_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.timegrapher_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.timegrapher_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.timegrapher_info_failure)),
                ),
            )
        },
    ) {
        MicPanelSwitch(
            permission = permission,
            failure = state.failure,
            rationale = stringResource(R.string.timegrapher_rationale),
            onPermissionAction = onPermissionAction,
            onRetry = onRetry,
            label = "timegrapher-panel",
        ) { WatchPanel(state) }
        ReadingCardRow {
            ReadingCard(
                stringResource(R.string.timegrapher_rate),
                analysis?.let { stringResource(R.string.timegrapher_rate_value, formatSigned(it.rateSecondsPerDay, 1)) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                stringResource(R.string.timegrapher_amplitude),
                analysis?.amplitudeDegrees?.let { stringResource(R.string.timegrapher_degrees, it.roundToInt()) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                stringResource(R.string.timegrapher_beat_error),
                analysis?.let { stringResource(R.string.timegrapher_ms, formatFixed(it.beatErrorMs, 1)) } ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        ControlCard(title = stringResource(R.string.timegrapher_bph_title)) {
            OptionGroup(
                labels = TimegrapherViewModel.BPH_OPTIONS.map { bph ->
                    bph?.toString() ?: stringResource(R.string.timegrapher_bph_auto)
                },
                selectedIndex = state.bphIndex,
                onSelect = onSelectBph,
            )
        }
        ControlCard {
            StepperRow(
                value = stringResource(R.string.timegrapher_degrees, state.liftAngle),
                caption = stringResource(R.string.timegrapher_lift_caption),
                onDecrement = onLiftDown,
                onIncrement = onLiftUp,
                canDecrement = state.liftAngle > TimegrapherMath.MIN_LIFT_ANGLE,
                canIncrement = state.liftAngle < TimegrapherMath.MAX_LIFT_ANGLE,
            )
        }
        NoteBar(text = stringResource(R.string.timegrapher_usage_text), label = stringResource(R.string.ui_note_usage))
    }
}

@Composable
private fun WatchPanel(state: TimegrapherUiState) {
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val analysis = state.analysis
    val missing = stringResource(R.string.value_missing)
    val status = when {
        analysis != null && state.listening -> stringResource(R.string.timegrapher_status_bph, analysis.bph)
        analysis != null -> stringResource(R.string.timegrapher_status_last, analysis.bph)
        state.listening -> stringResource(R.string.timegrapher_status_listening)
        else -> stringResource(R.string.timegrapher_status_idle)
    }
    val rateText = analysis?.let { formatSigned(it.rateSecondsPerDay, 1) } ?: missing
    val amplitudeText = analysis?.amplitudeDegrees?.roundToInt()?.toString() ?: missing
    val beatText = analysis?.let { formatFixed(it.beatErrorMs, 1) } ?: missing
    val description = stringResource(R.string.timegrapher_reading_description, rateText, amplitudeText, beatText)
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(status, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        HeroReading(
            value = rateText,
            unit = stringResource(R.string.timegrapher_unit_rate),
            style = typography.readingPanelCompact,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        Text(
            stringResource(R.string.timegrapher_summary, amplitudeText, beatText),
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
        )
        TracePlot(analysis)
        PanelStatus(state)
    }
}

/**
 * 主读数区下方的一段说明。换一种说明时淡出淡入、高度平滑过渡；同一种里的数字（已听到几声、质量）直接更新，不触发过渡。
 * 数字静音这一条要静音持续一会儿才出现，不会来回开合。
 */
@Composable
private fun PanelStatus(state: TimegrapherUiState) {
    val snapshot = state.snapshot
    val analysis = state.analysis
    val note = when {
        state.listening && snapshot?.noSignal == true -> noSignalNoteText()
        state.interrupted -> PanelNoteText(
            R.string.timegrapher_interrupted,
            stringResource(R.string.timegrapher_interrupted),
            stringResource(R.string.timegrapher_interrupted_hint),
        )
        analysis != null -> PanelNoteText(
            key = R.string.timegrapher_quality,
            title = stringResource(
                R.string.timegrapher_quality,
                analysis.beats,
                formatFixed(analysis.spanSeconds, 0),
                formatFixed(analysis.jitterMs, 2),
            ),
            detail = if (analysis.amplitudeDegrees == null) stringResource(R.string.timegrapher_no_amplitude) else null,
        )
        !state.listening -> PanelNoteText(R.string.timegrapher_hint_idle, stringResource(R.string.timegrapher_hint_idle))
        snapshot == null -> PanelNoteText(R.string.timegrapher_hint_starting, stringResource(R.string.timegrapher_hint_starting))
        snapshot.beatsHeard < FEW_BEATS && snapshot.listeningSeconds >= QUIET_AFTER_SECONDS -> PanelNoteText(
            R.string.timegrapher_hint_quiet,
            stringResource(R.string.timegrapher_hint_quiet),
            stringResource(R.string.timegrapher_hint_quiet_detail),
        )
        state.nominalBph != null && snapshot.listeningSeconds >= NO_LOCK_AFTER_SECONDS -> PanelNoteText(
            R.string.timegrapher_hint_no_lock,
            stringResource(R.string.timegrapher_hint_no_lock, state.nominalBph ?: 0),
            stringResource(R.string.timegrapher_hint_no_lock_detail),
        )
        else -> PanelNoteText(
            R.string.timegrapher_hint_collecting,
            stringResource(R.string.timegrapher_hint_collecting, snapshot.beatsHeard),
        )
    }
    SwappingPanelNote(note, label = "timegrapher-note")
}

private const val FEW_BEATS = 6
private const val QUIET_AFTER_SECONDS = 3.0
private const val NO_LOCK_AFTER_SECONDS = 8.0

/**
 * 走时记录：横轴是第几声（最右边是最新的一声），纵轴是相对标称节拍的偏差，往上是来得早（走快）。
 * 嘀、嗒各成一列点，两列的间距就是偏振，整体的斜率就是日差。纵轴的范围按点的分布取整到 1 / 2 / 5 × 10ⁿ ms。
 */
@Composable
private fun TracePlot(analysis: TickAnalysis?) {
    val colors = ToolboxTheme.colors
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val halfRange = analysis?.let { plotHalfRange(it.plotMs) } ?: DEFAULT_HALF_RANGE_MS
    val description = stringResource(R.string.timegrapher_plot_description)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(110.dp)
            .semantics { contentDescription = description },
    ) {
        val radius = 2.5.dp.toPx()
        val mid = size.height / 2f
        drawLine(colors.ink.copy(alpha = 0.15f), Offset(0f, mid), Offset(size.width, mid), strokeWidth = 1.dp.toPx())
        val a = analysis ?: return@Canvas
        val n = a.plotIndex.size
        if (n == 0) return@Canvas
        val first = a.plotIndex.minOrNull() ?: 0
        val span = maxOf(1, -first).toFloat()
        val usableW = size.width - 2 * radius
        val usableH = mid - radius
        for (i in 0 until n) {
            val x = radius + usableW * (a.plotIndex[i] - first) / span
            // 偏差为负（来得早、走快）画在上面
            val y = mid + (a.plotMs[i] / halfRange.toFloat()).coerceIn(-1f, 1f) * usableH
            drawCircle(colors.ink, radius, Offset(x, y))
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(R.string.timegrapher_plot_caption), style = typography.labelSmall, color = category.onContainerSecondary)
        NumericText(
            stringResource(R.string.timegrapher_plot_range, formatPlotRange(halfRange)),
            style = typography.numericAxis,
            color = category.onContainerSecondary,
        )
    }
}

/** 纵轴半幅（ms）：比最大的偏差大一点，取整到 1、2、5 × 10ⁿ，至少 1 ms。 */
internal fun plotHalfRange(values: FloatArray): Double {
    val m = values.maxOfOrNull { abs(it) }?.toDouble() ?: 0.0
    val need = maxOf(m * 1.1, 1.0)
    var decade = 1.0
    while (decade * 10 <= need) decade *= 10
    return listOf(1.0, 2.0, 5.0, 10.0).map { it * decade }.first { it >= need }
}

private fun formatPlotRange(halfRange: Double): String =
    if (halfRange >= 1.0) halfRange.roundToInt().toString() else formatFixed(halfRange, 1)

private const val DEFAULT_HALF_RANGE_MS = 2.0

// ---- 预览 ----

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

/** 预览用：走快 4.2 秒/天、偏振 0.3 ms 的 28800 次/时，每一声有一点抖动。 */
private fun sampleAnalysis(amplitude: Double? = 284.0): TickAnalysis {
    val n = TimegrapherMath.PLOT_BEATS
    val beat = 0.125
    val raw = FloatArray(n) { i ->
        val k = i - (n - 1)
        val drift = -4.2 / 86_400 * (k * beat) * 1000
        (drift + (if (i % 2 == 1) 0.3 else 0.0) + 0.04 * sin(i * 2.3)).toFloat()
    }
    val mean = raw.average().toFloat()
    return TickAnalysis(
        bph = 28_800, autoDetected = true, rateSecondsPerDay = 4.2, beatErrorMs = 0.3, amplitudeDegrees = amplitude,
        beats = n, spanSeconds = 14.9, jitterMs = 0.04,
        plotIndex = IntArray(n) { it - (n - 1) },
        plotMs = FloatArray(n) { raw[it] - mean },
        plotOdd = BooleanArray(n) { it % 2 == 1 },
    )
}

@Composable
private fun WatchPreview(state: TimegrapherUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        TimegrapherScreen(state, permission, {}, {}, {}, {}, {}, {}, {})
    }
}

@Preview(name = "校表仪 · 测量中", widthDp = 390, heightDp = 1000)
@Composable
private fun WatchRunningPreview() = WatchPreview(
    TimegrapherUiState(listening = true, snapshot = TimegrapherSnapshot(sampleAnalysis(), beatsHeard = 120, listeningSeconds = 22.0)),
)

@Preview(name = "校表仪 · 上次结果", widthDp = 390, heightDp = 1000)
@Composable
private fun WatchLastPreview() = WatchPreview(TimegrapherUiState(last = sampleAnalysis(amplitude = null), bphIndex = 2))

@Preview(name = "校表仪 · 在听", widthDp = 390, heightDp = 1000)
@Composable
private fun WatchCollectingPreview() = WatchPreview(
    TimegrapherUiState(listening = true, snapshot = TimegrapherSnapshot(null, beatsHeard = 9, listeningSeconds = 1.5)),
)

@Preview(name = "校表仪 · 听不到", widthDp = 390, heightDp = 1000)
@Composable
private fun WatchQuietPreview() = WatchPreview(
    TimegrapherUiState(listening = true, snapshot = TimegrapherSnapshot(null, beatsHeard = 1, listeningSeconds = 6.0)),
)

@Preview(name = "校表仪 · 没有信号", widthDp = 390, heightDp = 1000)
@Composable
private fun WatchNoSignalPreview() = WatchPreview(
    TimegrapherUiState(listening = true, snapshot = TimegrapherSnapshot(null, beatsHeard = 0, listeningSeconds = 4.0, noSignal = true)),
)

@Preview(name = "校表仪 · 麦克风打不开", widthDp = 390, heightDp = 1000)
@Composable
private fun WatchFailedPreview() = WatchPreview(TimegrapherUiState(listening = true, failure = MicFailure.OPEN_FAILED))

@Preview(name = "校表仪 · 未授权", widthDp = 390, heightDp = 1000)
@Composable
private fun WatchPermissionPreview() = WatchPreview(
    TimegrapherUiState(),
    PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Denied),
)

@Preview(name = "校表仪 · 360dp 大字体", widthDp = 360, heightDp = 1100, fontScale = 1.5f)
@Composable
private fun WatchNarrowPreview() = WatchPreview(
    TimegrapherUiState(listening = true, snapshot = TimegrapherSnapshot(sampleAnalysis(), beatsHeard = 120, listeningSeconds = 22.0)),
)
