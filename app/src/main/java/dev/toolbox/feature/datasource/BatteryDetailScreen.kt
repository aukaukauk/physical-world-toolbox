package dev.toolbox.feature.datasource

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.record.RecordStopReason
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.core.source.RollingHistory
import dev.toolbox.core.source.battery.BatteryHealth
import dev.toolbox.core.source.battery.BatteryPlugged
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatteryState
import dev.toolbox.core.source.battery.BatteryStatus
import dev.toolbox.ui.SourceGauge
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.whenSettled
import kotlin.math.sin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** 电池数据源页入口。从设备本体分类页「背后的数据源」进入，不在首页列表里。 */
@Composable
internal fun BatteryDetailRoute(nav: AppNavigator) {
    val vm = appViewModel(key = "battery") {
        BatteryDetailViewModel(it.sources.battery, it.catalog, it.hardware, records = { it.records }, appScope = it.appScope)
    }
    // 页面展开完才收集，电池广播和电流轮询也就那时才开始
    val state by vm.state.collectAsStateWhenSettled()
    val span by vm.chartSpan.collectAsStateWithLifecycle()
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
        onSpan = vm::selectSpan,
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
 * 电池数据源页：电流、图表、电压 / 功率 / 温度等各项、用到它的工具、录制 / 导出，样子和别的数据源一样（DetailLook.kt）。
 *
 * 本机不上报电流时读数区换成原因、不画曲线，其余各项照常；本机没有电池时只说明原因。
 *
 * @param history 曲线快照，在图表里收集，快照来了只重画图表。
 */
@Composable
fun BatteryDetailScreen(
    state: BatteryDetailUiState,
    history: Flow<HistorySnapshot>,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
    span: HistorySpan = HistorySpan.TEN_SECONDS,
    onSpan: (HistorySpan) -> Unit = {},
    recording: RecorderState = RecorderState.Idle,
    export: SourceExportState = SourceExportState.Idle,
    actions: SourceBarActions = SourceBarActions.Noop,
) {
    val title = stringResource(DataSourceId.BATTERY.title)
    val chart = rememberSourceChart(history, 1)
    val look = singleLook(ChartLines.primary, stringResource(R.string.unit_milliamp), BATTERY_RANGE, BATTERY_CURRENT_STYLE)
    val charted = state.present && !state.currentUnsupported
    SourcePage(
        title = title,
        onBack = onBack,
        category = Category.DEVICE,
        info = listOf(referenceRow(stringResource(R.string.source_battery_note))),
        bottomBar = if (showSourceBar(state.present, recording)) {
            {
                // 收到第一条读数（数据源开着）才能开始；本机不报电流时其余各列照录
                val live = state.present && state.reading != null
                SourceActionBar(recording, export, canRecord = live, canExport = live, actions = actions)
            }
        } else {
            null
        },
        wide = if (charted) ({ WideChart(chart, look, span, onSpan, title) }) else null,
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
                val missing = stringResource(R.string.value_missing)
                HeadPanel(
                    title = title,
                    category = Category.DEVICE,
                    gauge = SourceGauge.BATTERY,
                    value = {
                        chart.held(0)?.let { DetailFormat.value(it, BATTERY_CURRENT_STYLE) } ?: batteryCurrentText(state.reading) ?: missing
                    },
                    unit = stringResource(R.string.unit_milliamp),
                    gaugeValues = { state.reading?.state?.levelPercent?.let { floatArrayOf(it.toFloat()) } },
                )
                ChartSection(chart, look, span, onSpan, title)
            }
        }
        if (state.present) FactCard(batteryFields(state.reading).map { stringResource(it.label) to it.value.text() })
        UsedByRow(state.tools, onTool)
    }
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
    history: Flow<HistorySnapshot>? = null,
    recording: RecorderState = RecorderState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        BatteryDetailScreen(
            state = state,
            history = history ?: MutableStateFlow(HistorySnapshot.empty(1)),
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
