package dev.toolbox.feature.datasource

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.record.RecordStopReason
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.RollingHistory
import dev.toolbox.core.source.battery.BatteryHealth
import dev.toolbox.core.source.battery.BatteryPlugged
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatteryState
import dev.toolbox.core.source.battery.BatteryStatus
import dev.toolbox.ui.components.ChartCard
import dev.toolbox.ui.components.ChartLegend
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.DataReadingPanel
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.rememberHistoryBuffer
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.whenSettled
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.sin

/** 电池数据源页入口。从设备本体分类页「背后的数据源」进入，不在首页列表里。 */
@Composable
internal fun BatteryDetailRoute(nav: AppNavigator) {
    val vm = appViewModel(key = "battery") {
        BatteryDetailViewModel(it.sources.battery, it.catalog, it.hardware, records = { it.records }, appScope = it.appScope)
    }
    // 页面展开完才收集，电池广播和电流轮询也就那时才开始
    val state by vm.state.collectAsStateWhenSettled()
    val span by vm.span.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、打开别的页面、切到后台：停止并保存
    StopRecordingWhenHidden(vm.recorder)
    val export = rememberSourceExport(vm.exporter)
    val context = LocalContext.current
    val title = stringResource(DataSourceId.BATTERY.title)
    BatteryDetailScreen(
        state = state,
        history = vm.history.whenSettled(),
        span = span,
        onBack = nav::back,
        onTool = nav::openTool,
        recording = recording,
        export = export,
        actions = SourceBarActions(
            onRecord = { vm.toggleRecording(title) },
            onOpenRecord = nav::openRecord,
            onDismissRecording = vm::dismissRecording,
            onExport = { vm.export(context, title) },
            onDismissExport = vm::dismissExport,
        ),
    )
}

/**
 * 电池数据源页（v2 稿 DataBattery）：电流读数区、最近 10 秒电流曲线、参照、电压 / 功率 / 温度等键值格、
 * 用到它的工具、录制 / 导出。
 *
 * 本机不上报电流时读数区换成原因、不画曲线，其余各项照常；本机没有电池时只说明原因。
 *
 * @param history 曲线快照，在图表里收集，快照来了只重画图表。
 * @param span 曲线的纵轴；还没有数据时为 null。
 */
@Composable
fun BatteryDetailScreen(
    state: BatteryDetailUiState,
    history: Flow<HistorySnapshot>,
    span: ChartSpan?,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
    recording: RecorderState = RecorderState.Idle,
    export: SourceExportState = SourceExportState.Idle,
    actions: SourceBarActions = SourceBarActions.Noop,
) {
    val title = stringResource(DataSourceId.BATTERY.title)
    ToolScaffold(
        title = title,
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        bottomBar = if (showSourceBar(state.present, recording)) {
            {
                // 收到第一条读数（数据源开着）才能开始；本机不报电流时其余各列照录
                val live = state.present && state.reading != null
                SourceActionBar(recording, export, canRecord = live, canExport = live, actions = actions)
            }
        } else {
            null
        },
        sectionGap = ToolboxDimens.SectionGapCompact,
    ) {
        when {
            !state.present -> StatusPanel(
                stringResource(R.string.datasource_blocked_title),
                stringResource(R.string.source_battery_absent),
            )
            state.currentUnsupported -> StatusPanel(
                stringResource(R.string.source_battery_current_unsupported_title),
                stringResource(R.string.source_battery_current_unsupported),
            )
            else -> {
                val current = batteryCurrentText(state.reading) ?: stringResource(R.string.value_missing)
                DataReadingPanel(
                    label = stringResource(R.string.source_battery_current_label),
                    value = { current },
                    unit = stringResource(R.string.unit_milliamp),
                )
                CurrentChart(title, history, span)
            }
        }
        NoteBar(stringResource(R.string.source_battery_note), label = stringResource(R.string.ui_note_reference))
        if (state.present) BatteryGrid(batteryFields(state.reading))
        UsedByRow(state.tools, onTool)
    }
}

@Composable
private fun CurrentChart(title: String, history: Flow<HistorySnapshot>, span: ChartSpan?) {
    val buffer = rememberHistoryBuffer(history, lineCount = 1, withMagnitude = false)
    val unit = stringResource(R.string.unit_milliamp)
    // 还没有数据时没有纵轴，图例空着
    val legend = legendText(lead = null, span = span, unit = unit)
    val legendSlot: (@Composable () -> Unit)? = if (legend != null) {
        { ChartLegend(legend) }
    } else {
        null
    }
    ChartCard(
        title = stringResource(R.string.datasource_chart_title),
        legend = legendSlot,
    ) {
        TimeSeriesChart(
            data = buffer,
            lines = listOf(ChartLines.primary),
            contentDescription = stringResource(R.string.datasource_chart_description, title),
            modifier = Modifier.fillMaxWidth(),
            range = span?.let { ChartRange.Fixed(it.lo, it.hi) } ?: ChartRange.Auto(),
            referenceLines = BATTERY_REFERENCE_LINES,
        )
    }
}

/**
 * 键值格：和其他数据源页的硬件信息格一样，三列、大字体两列，太长的值占一整行放在前面（[isWideValue]、[infoOrder]）。
 */
@Composable
private fun BatteryGrid(fields: List<BatteryField>) {
    val labels = fields.map { stringResource(it.label) }
    val values = fields.map { it.value.text() }
    val columns = if (LocalDensity.current.fontScale >= LARGE_FONT_SCALE) 2 else 3
    val items = remember(labels, values) {
        val widths = values.map(::displayWidth)
        infoOrder(widths).map { i -> KeyValue(labels[i], values[i], wide = isWideValue(widths[i])) }
    }
    KeyValueGrid(items, columns = columns)
}

// ── 预览 ──

private val previewTools = toolChips(ToolCatalog.usingSource(DataSourceId.BATTERY)) { true }

private val previewState = BatteryState(
    levelPercent = 76,
    status = BatteryStatus.DISCHARGING,
    plugged = BatteryPlugged.NONE,
    health = BatteryHealth.GOOD,
    voltageVolts = 4.12f,
    temperatureCelsius = 31.4f,
    technology = "Li-poly",
    cycleCount = 214,
)

private fun currentHistory(): Flow<HistorySnapshot> {
    val h = RollingHistory(1)
    for (i in 0..40) h.add(i * 250_000_000L, floatArrayOf(-412f + 60f * sin(i * 0.3f) - 30f * sin(i * 1.1f)))
    return MutableStateFlow(h.snapshot())
}

@Composable
private fun BatteryPreview(
    state: BatteryDetailUiState,
    span: ChartSpan? = null,
    history: Flow<HistorySnapshot>? = null,
    recording: RecorderState = RecorderState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        BatteryDetailScreen(
            state = state,
            history = history ?: MutableStateFlow(HistorySnapshot.empty(1)),
            span = span,
            onBack = {},
            onTool = {},
            recording = recording,
        )
    }
}

@Preview(name = "数据源 · 电池（放电）", widthDp = 390, heightDp = 1100)
@Composable
private fun BatteryDischargingPreview() = BatteryPreview(
    BatteryDetailUiState(reading = BatteryReading(-412f, previewState, 0L), tools = previewTools),
    span = ChartSpan(-600f, 0f),
    history = currentHistory(),
)

@Preview(name = "数据源 · 电池（充电，窄屏大字）", widthDp = 360, heightDp = 1500, fontScale = 1.5f)
@Composable
private fun BatteryChargingPreview() = BatteryPreview(
    BatteryDetailUiState(
        reading = BatteryReading(
            1830f,
            previewState.copy(status = BatteryStatus.CHARGING, plugged = BatteryPlugged.AC, cycleCount = null),
            0L,
        ),
        tools = previewTools,
    ),
    recording = RecorderState.Saved("preview", 125, 6_100, 125_000, RecordStopReason.USER, StopCause.USER),
)

@Preview(name = "数据源 · 电池（不上报电流）", widthDp = 390, heightDp = 900)
@Composable
private fun BatteryUnsupportedPreview() = BatteryPreview(
    BatteryDetailUiState(reading = BatteryReading(null, previewState, 0L), tools = previewTools),
)

@Preview(name = "数据源 · 电池（本机没有）", widthDp = 390, heightDp = 700)
@Composable
private fun BatteryAbsentPreview() = BatteryPreview(BatteryDetailUiState(present = false, tools = previewTools))
