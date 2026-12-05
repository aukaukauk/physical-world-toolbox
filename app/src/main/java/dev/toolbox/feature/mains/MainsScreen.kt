package dev.toolbox.feature.mains

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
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
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.feature.actimer.MicPanelSwitch
import dev.toolbox.feature.actimer.PanelNote
import dev.toolbox.feature.actimer.formatFixed
import dev.toolbox.feature.actimer.noSignalNoteText
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartCard
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.ReferenceScale
import dev.toolbox.ui.components.ScaleMark
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.sin

/** 电网频率表入口。签名固定，导航图直接调用。 */
@Composable
fun MainsRoute(nav: AppNavigator) {
    val vm = appViewModel { MainsViewModel(it.sources.microphone, records = { it.records }, appScope = it.appScope) }
    val state by vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、切到后台：录制停止并保存（麦克风这时也关了）
    StopRecordingWhenHidden(vm.recorder)
    // 放着看几分钟是这一页的正常用法；没锁到嗡声时不亮屏，免得整页常亮
    KeepScreenOn(state.estimate != null || recording.isActive)
    val toolName = stringResource(R.string.tool_mains_frequency)
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setPermitted(gate.state.isReady) }
    MainsScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        actions = MainsActions(
            onRecord = { vm.toggleRecording(toolName) },
            onSelectNominal = vm::selectNominal,
            onRawData = { nav.openDataSource(DataSourceId.MICROPHONE) },
            onRetry = vm::retry,
            onOpenRecord = nav::openRecord,
            onDismissRecording = vm::dismissRecording,
        ),
        recording = recording,
    )
}

/** 页面上的操作。 */
class MainsActions(
    val onRecord: () -> Unit = {},
    val onSelectNominal: (Int) -> Unit = {},
    val onRawData: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onOpenRecord: (String) -> Unit = {},
    val onDismissRecording: () -> Unit = {},
)

/**
 * 电网频率表页面（无状态）。进来有权限就一直在听，主按钮是录制：主读数区（状态、频率大字、依据或提示）、
 * 三格读数（偏差、一分钟波动、嗡声强度）、最近 10 分钟的曲线、标称频率、参照刻度、限制。
 *
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条；录制中标称频率不能换。
 */
@Composable
fun MainsScreen(
    state: MainsUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    actions: MainsActions = MainsActions(),
    recording: RecorderState = RecorderState.Idle,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    ToolScaffold(
        title = stringResource(R.string.tool_mains_frequency),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.mains_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            RecordingActionRow(
                state = recording,
                onToggle = actions.onRecord,
                onOpenRecord = actions.onOpenRecord,
                onDismiss = actions.onDismissRecording,
                // 没有权限、麦克风打不开、本机没有麦克风时不能开始（在录时总能停）
                enabled = permission.isReady && state.available && state.failure == null,
                secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), actions.onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.mains_info_title),
                closeContentDescription = stringResource(R.string.mains_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.mains_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.mains_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.mains_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.mains_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.mains_status_unsupported))
                Text(stringResource(R.string.mains_unsupported_text), style = typography.bodyStrong, color = colors.ink)
            }
            return@ToolScaffold
        }
        MicPanelSwitch(
            permission = permission,
            failure = state.failure,
            rationale = stringResource(R.string.mains_rationale),
            onPermissionAction = onPermissionAction,
            onRetry = actions.onRetry,
            label = "mains-panel",
        ) { MainsPanel(state) }
        val estimate = state.estimate
        ReadingCardRow {
            ReadingCard(
                stringResource(R.string.mains_card_deviation),
                state.deviationHz?.let { stringResource(R.string.mains_mhz, MainsMath.formatDeviation(it)) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                stringResource(R.string.mains_card_swing),
                state.swingHz?.let { stringResource(R.string.mains_mhz, MainsMath.formatMilliHz(it)) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                stringResource(R.string.mains_card_snr),
                estimate?.let { stringResource(R.string.mains_db, MainsMath.formatDb(it.snrDb)) } ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        HistoryCard(state)
        NominalCard(state, actions.onSelectNominal, locked = recording.isActive)
        ReferenceNote(state)
        NoteBar(text = stringResource(R.string.mains_limit_text), label = stringResource(R.string.ui_note_limit))
    }
}

/** 主读数区：状态、频率大字、依据或提示；数字静音时下面展开说明。 */
@Composable
private fun MainsPanel(state: MainsUiState) {
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val status = when (state.status) {
        MainsStatus.NO_SIGNAL -> stringResource(R.string.mains_status_no_signal)
        MainsStatus.COLLECTING -> stringResource(R.string.mains_status_collecting, state.secondsToGo)
        MainsStatus.TRACKING -> stringResource(R.string.mains_status_tracking)
        MainsStatus.SINGLE -> stringResource(R.string.mains_status_single)
        MainsStatus.NONE -> stringResource(R.string.mains_status_none)
        MainsStatus.CONFLICT -> stringResource(R.string.mains_status_conflict)
    }
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(status, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        val estimate = state.estimate
        val value = estimate?.let(MainsMath::formatHz) ?: stringResource(R.string.value_missing)
        val description = estimate?.let { stringResource(R.string.mains_reading_description, value) }
        HeroReading(
            value = value,
            unit = stringResource(R.string.mains_unit),
            style = typography.readingPanelCompact,
            modifier = Modifier.semantics(mergeDescendants = true) {
                if (description != null) contentDescription = description
            },
        )
        val note = if (state.frame?.noSignal == true) noSignalNoteText() else null
        // 「没有信号」的说明连同上面的间距一起展开、收起
        FollowedBy(
            value = note,
            gap = 12.dp,
            above = {
                Text(
                    text = panelLine(state),
                    style = typography.bodyStrong,
                    color = category.onContainerSecondary,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
        ) { PanelNote(it.title, it.detail) }
    }
}

/** 读数区那一行：有读数时说依据哪几条谱线，没有时说为什么、该怎么办。 */
@Composable
private fun panelLine(state: MainsUiState): String {
    val estimate = state.estimate
    if (estimate != null) {
        val list = MainsMath.harmonicList(
            estimate.multipliers,
            state.nominalHz,
            stringResource(R.string.mains_basis_separator),
        )
        return stringResource(R.string.mains_basis, list, estimate.multipliers.size)
    }
    return when (state.hint) {
        MainsHint.NO_SIGNAL -> stringResource(R.string.mains_hint_no_signal)
        MainsHint.RESTARTED -> stringResource(R.string.mains_hint_restarted)
        MainsHint.CONFLICT -> stringResource(R.string.mains_hint_conflict)
        MainsHint.AMBIGUOUS -> stringResource(R.string.mains_hint_ambiguous)
        MainsHint.NONE ->
            stringResource(if (state.nominalHz != MainsMath.DEFAULT_NOMINAL_HZ) R.string.mains_hint_none_60 else R.string.mains_hint_none)
        MainsHint.COLLECTING, null -> stringResource(R.string.mains_hint_collecting, state.secondsToGo)
    }
}

/** 最近 10 分钟的曲线。标称频率画一条参考线；没有读数的那几秒曲线断开。 */
@Composable
private fun HistoryCard(state: MainsUiState) {
    val points = state.history
    val buffer = remember { TimeSeriesBuffer(capacity = CHART_CAPACITY) }
    LaunchedEffect(points) {
        buffer.replaceAll(points.size, { points[it].timeMillis }, { _, i -> points[i].hz.toFloat() })
    }
    ChartCard(title = stringResource(R.string.mains_chart_title)) {
        TimeSeriesChart(
            data = buffer,
            lines = listOf(ChartLines.primary),
            contentDescription = stringResource(R.string.mains_chart_description),
            windowMillis = CHART_WINDOW_MILLIS,
            range = ChartRange.Auto(minSpan = CHART_MIN_SPAN_HZ),
            referenceLines = listOf(state.nominalHz.toFloat()),
            yLabels = ::axisLabel,
            emptyText = stringResource(R.string.ui_chart_no_data),
        )
    }
}

private fun axisLabel(hz: Float): String = formatFixed(hz.toDouble(), 2)

/** 标称频率：50 / 60 Hz。录制中没选中的那格灰掉，说明写「录制中不能切换」。 */
@Composable
private fun NominalCard(state: MainsUiState, onSelect: (Int) -> Unit, locked: Boolean) {
    val colors = ToolboxTheme.colors
    val selected = state.nominalIndex
    ControlCard(title = stringResource(R.string.mains_nominal_title)) {
        OptionGroup(
            labels = stringArrayResource(R.array.mains_nominal_options).toList(),
            selectedIndex = selected,
            onSelect = onSelect,
            disabledIndices = if (locked) MainsMath.NOMINALS.indices.filter { it != selected }.toSet() else emptySet(),
        )
        Text(
            text = stringResource(if (locked) R.string.mains_nominal_locked else R.string.mains_nominal_hint),
            style = ToolboxTheme.typography.label,
            color = colors.inkSecondary,
        )
    }
}

/** 参照：国标的 ±0.2 Hz，刻度条是标称 ± 0.25 Hz，圆点是当前读数。 */
@Composable
private fun ReferenceNote(state: MainsUiState) {
    val nominal = state.nominalHz
    val band = MainsMath.scalePosition(nominal - REFERENCE_BAND_HZ, nominal)..MainsMath.scalePosition(nominal + REFERENCE_BAND_HZ, nominal)
    NoteBar(
        text = stringResource(R.string.mains_reference_text),
        label = stringResource(R.string.ui_note_reference),
    ) {
        ReferenceScale(
            position = { state.scalePosition },
            band = band,
            marks = listOf(
                ScaleMark(band.start, formatFixed(nominal - REFERENCE_BAND_HZ, 1)),
                ScaleMark(0.5f, nominal.toString()),
                ScaleMark(band.endInclusive, formatFixed(nominal + REFERENCE_BAND_HZ, 1)),
            ),
        )
    }
}

/** 曲线窗口：10 分钟。 */
private const val CHART_WINDOW_MILLIS = 600_000L

/** 曲线缓冲：历史最多 600 个点，留些余量。 */
private const val CHART_CAPACITY = 700

/** 纵轴至少这么宽，读数几乎不变时不把末位的抖动放大成满屏锯齿。 */
private const val CHART_MIN_SPAN_HZ = 0.04f

/** 国标的正常偏差范围（±）。 */
private const val REFERENCE_BAND_HZ = 0.2

// ---- 预览 ----

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

private fun sampleFrame(
    outcome: MainsOutcome?,
    seconds: Int = 240,
    noSignal: Boolean = false,
    restarted: Boolean = false,
) = MainsFrame(outcome, seconds, noSignal, restarted, fresh = true, timestampNanos = 600_000_000_000L)

private val goodEstimate = MainsEstimate(49.987, MainsQuality.GOOD, listOf(2, 4, 6), snrDb = 27.0, decimals = 3)

/** 预览用的十分钟：慢慢起伏，中间断过一段。 */
private val sampleHistory: List<MainsPoint> = List(600) { i ->
    val t = 600_000L - (599 - i) * 1_000L
    val hz = if (i in 300..320) Double.NaN else 50.0 - 0.012 + 0.008 * sin(i / 60.0)
    MainsPoint(t, hz)
}

@Composable
private fun MainsPreview(
    state: MainsUiState,
    permission: PermissionUiState = granted,
    recording: RecorderState = RecorderState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        MainsScreen(state, permission, {}, {}, recording = recording)
    }
}

@Preview(name = "电网频率表 · 测量中", widthDp = 390, heightDp = 1500)
@Composable
private fun MainsTrackingPreview() = MainsPreview(
    MainsUiState(frame = sampleFrame(MainsOutcome.Reading(goodEstimate)), history = sampleHistory),
)

@Preview(name = "电网频率表 · 只有一条谱线", widthDp = 390, heightDp = 1500)
@Composable
private fun MainsSinglePreview() = MainsPreview(
    MainsUiState(
        frame = sampleFrame(
            MainsOutcome.Reading(MainsEstimate(50.01, MainsQuality.SINGLE, listOf(2), snrDb = 18.0, decimals = 2)),
            seconds = 6,
        ),
    ),
)

@Preview(name = "电网频率表 · 正在听", widthDp = 390, heightDp = 1500)
@Composable
private fun MainsCollectingPreview() = MainsPreview(MainsUiState(frame = sampleFrame(null, seconds = 1)))

@Preview(name = "电网频率表 · 没听到嗡声 · 60 Hz", widthDp = 390, heightDp = 1500)
@Composable
private fun MainsNonePreview() = MainsPreview(MainsUiState(nominalHz = 60, frame = sampleFrame(MainsOutcome.None)))

@Preview(name = "电网频率表 · 谱线对不上", widthDp = 390, heightDp = 844)
@Composable
private fun MainsConflictPreview() = MainsPreview(MainsUiState(frame = sampleFrame(MainsOutcome.Conflict), history = sampleHistory))

@Preview(name = "电网频率表 · 没有信号", widthDp = 390, heightDp = 844)
@Composable
private fun MainsNoSignalPreview() = MainsPreview(MainsUiState(frame = sampleFrame(null, seconds = 0, noSignal = true)))

@Preview(name = "电网频率表 · 录制中", widthDp = 390, heightDp = 1500)
@Composable
private fun MainsRecordingPreview() = MainsPreview(
    MainsUiState(frame = sampleFrame(MainsOutcome.Reading(goodEstimate)), history = sampleHistory),
    recording = RecorderState.Recording("preview", 120_000_000_000, 120, 4_096),
)

@Preview(name = "电网频率表 · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun MainsFailedPreview() = MainsPreview(MainsUiState(failure = MicFailure.OPEN_FAILED))

@Preview(name = "电网频率表 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun MainsPermissionPreview() = MainsPreview(
    MainsUiState(),
    PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested),
)

@Preview(name = "电网频率表 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun MainsUnsupportedPreview() = MainsPreview(MainsUiState(available = false))

@Preview(name = "电网频率表 · 360dp 大字体", widthDp = 360, heightDp = 1900, fontScale = 1.5f)
@Composable
private fun MainsNarrowPreview() = MainsPreview(
    MainsUiState(frame = sampleFrame(MainsOutcome.Reading(goodEstimate)), history = sampleHistory),
)
