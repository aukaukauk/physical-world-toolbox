package dev.toolbox.feature.datasource.radio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.recordingViewModel
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.core.source.RollingHistory
import dev.toolbox.core.source.cellular.CellIdentityInfo
import dev.toolbox.core.source.cellular.CellInfoSnapshot
import dev.toolbox.core.source.cellular.CellMode
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.CellSignal
import dev.toolbox.core.source.cellular.CellState
import dev.toolbox.core.source.cellular.CellularReading
import dev.toolbox.feature.datasource.ChartSection
import dev.toolbox.feature.datasource.FactCard
import dev.toolbox.feature.datasource.SourceActionBar
import dev.toolbox.feature.datasource.SourceBarActions
import dev.toolbox.feature.datasource.SourceExportState
import dev.toolbox.feature.datasource.SourcePage
import dev.toolbox.feature.datasource.StatusPanel
import dev.toolbox.feature.datasource.UsedByRow
import dev.toolbox.feature.datasource.WideChart
import dev.toolbox.feature.datasource.referenceRow
import dev.toolbox.feature.datasource.rememberSourceChart
import dev.toolbox.feature.datasource.rememberSourceExport
import dev.toolbox.feature.datasource.showSourceBar
import dev.toolbox.feature.datasource.toolChips
import dev.toolbox.ui.SourceGauge
import dev.toolbox.ui.color
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.whenSettled
import kotlin.math.sin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** 蜂窝小区数据源页入口。 */
@Composable
internal fun CellularDetailRoute(nav: AppNavigator) {
    val vm = recordingViewModel(key = "cellular") {
        CellularDetailViewModel(it.sources.cellular, it.catalog, it.hardware, records = { it.records }, appScope = it.appScope)
    }
    // 页面展开完才收集，数据源也就那时才注册
    val state by vm.state.collectAsStateWhenSettled()
    val span by vm.chartSpan.collectAsStateWithLifecycle()
    // 精确位置只为小区身份；没有时信号强度照样显示
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    val export = rememberSourceExport(vm.exporter)
    val context = LocalContext.current
    val title = stringResource(DataSourceId.CELLULAR.title)
    CellularDetailScreen(
        state = state,
        history = vm.history.whenSettled(),
        span = span,
        onSpan = vm::selectSpan,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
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
 * 蜂窝小区数据源页：信号强度（LTE / NR 是 RSRP）、图表、服务小区的参数、
 * 用到它的工具、录制 / 导出。
 *
 * - 信号强度、制式、RSRQ、SINR、卡槽不需要权限。频段、PCI、信道号、带宽、邻区要精确位置权限：
 *   没有时在资料卡上面放权限提示（进入页面不自己弹系统对话框），这几项写「—」。
 * - 飞行模式、没有 SIM 卡、无服务时，读数区换成说明，不画曲线、不列参数、不放底部按钮。
 *   正在录制时底部按钮留着：录制照常继续（服务状态一列写明，信号各列留空，见 [CellularDetailRecording]）。
 * - 录制不需要精确位置权限：没有时小区身份那几列留空。
 */
@Composable
fun CellularDetailScreen(
    state: CellularDetailUiState,
    history: Flow<HistorySnapshot>,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
    span: HistorySpan = HistorySpan.TEN_SECONDS,
    onSpan: (HistorySpan) -> Unit = {},
    recording: RecorderState = RecorderState.Idle,
    export: SourceExportState = SourceExportState.Idle,
    actions: SourceBarActions = SourceBarActions.Noop,
) {
    val title = stringResource(DataSourceId.CELLULAR.shortTitle)
    val live = state.status == CellularStatus.LIVE
    val chart = rememberSourceChart(history, 1)
    val look = signalLook(stringResource(powerLabel(state.reading?.primary?.rat)), CELL_RANGE)
    SourcePage(
        title = title,
        onBack = onBack,
        category = Category.WIRELESS,
        info = listOf(referenceRow(stringResource(R.string.source_cellular_reference))),
        bottomBar = if (showSourceBar(live, recording)) {
            {
                // 收到第一条信号读数、在服务中才能开始
                val ready = live && state.reading != null
                SourceActionBar(recording, export, canRecord = ready, canExport = state.reading != null, actions = actions)
            }
        } else {
            null
        },
        wide = if (live) ({ WideChart(chart, look, span, onSpan, title) }) else null,
        chart = chart,
    ) {
        StatusSwap(state.status) { status ->
            when (status) {
                CellularStatus.ABSENT -> StatusPanel(
                    stringResource(R.string.datasource_blocked_title),
                    stringResource(R.string.datasource_cell_absent),
                )
                CellularStatus.AIRPLANE -> StatusPanel(
                    stringResource(R.string.datasource_cell_airplane_title),
                    stringResource(R.string.datasource_cell_airplane),
                )
                CellularStatus.NO_SIM -> StatusPanel(
                    stringResource(R.string.datasource_cell_no_sim_title),
                    stringResource(R.string.datasource_cell_no_sim),
                )
                CellularStatus.NO_SERVICE -> StatusPanel(
                    stringResource(R.string.datasource_cell_no_service_title),
                    stringResource(R.string.datasource_cell_no_service),
                )
                CellularStatus.LIVE -> {
                    SignalHead(title, SourceGauge.CELLULAR, chart, state.reading?.primary?.power)
                    ChartSection(chart, look, span, onSpan, title)
                }
            }
            if (status == CellularStatus.LIVE) {
                if (!permission.isReady) {
                    PermissionPrompt(
                        state = permission,
                        rationale = stringResource(R.string.datasource_cell_rationale),
                        onAction = onPermissionAction,
                        containerColor = Category.WIRELESS.color.container,
                    )
                }
                FactCard(radioFacts(cellularFields(state.reading, state.cells.takeIf { permission.isReady })))
            }
        }
        UsedByRow(state.tools, onTool)
    }
}

// ── 预览 ──

private val previewTools = toolChips(ToolCatalog.usingSource(DataSourceId.CELLULAR)) { true }

@Composable
private fun CellularPreview(
    state: CellularDetailUiState,
    status: PermissionStatus = PermissionStatus.Granted,
    history: Flow<HistorySnapshot>? = null,
    recording: RecorderState = RecorderState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        CellularDetailScreen(
            state = state,
            history = history ?: MutableStateFlow(HistorySnapshot.empty(1)),
            permission = PermissionUiState(AppPermission.LOCATION_PRECISE, status),
            onPermissionAction = {},
            onBack = {},
            onTool = {},
            recording = recording,
        )
    }
}

private fun rsrpHistory(): Flow<HistorySnapshot> {
    val h = RollingHistory(1)
    for (i in 0..200) h.add(i * 50_000_000L, floatArrayOf((-97f + 2f * sin(i * 0.04f) + sin(i * 0.2f)).toInt().toFloat()))
    return MutableStateFlow(h.snapshot())
}

private val lteReading = CellularReading(
    state = CellState.IN_SERVICE,
    mode = CellMode.LTE,
    primary = CellSignal(CellRat.LTE, power = -97, quality = -11, sinr = 14),
    slotIndex = 0,
    timestampNanos = 0L,
)

private val lteCells = CellInfoSnapshot(
    cells = listOf(
        CellIdentityInfo(CellRat.LTE, registered = true, bands = listOf(3), pci = 214, channel = 1650, bandwidthKhz = 20_000),
        CellIdentityInfo(CellRat.LTE, registered = false, pci = 87, channel = 1650),
        CellIdentityInfo(CellRat.LTE, registered = false, pci = 301, channel = 100),
        CellIdentityInfo(CellRat.LTE, registered = false, pci = 12, channel = 3590),
    ),
    timestampNanos = 0L,
)

@Preview(name = "数据源 · 蜂窝（LTE，有位置权限）", widthDp = 390, heightDp = 1000)
@Composable
private fun CellularLtePreview() = CellularPreview(
    CellularDetailUiState(reading = lteReading, cells = lteCells, tools = previewTools),
    history = rsrpHistory(),
)

@Preview(name = "数据源 · 蜂窝（没有位置权限）", widthDp = 390, heightDp = 1300)
@Composable
private fun CellularPromptPreview() = CellularPreview(
    CellularDetailUiState(reading = lteReading, tools = previewTools),
    status = PermissionStatus.NotRequested,
    history = rsrpHistory(),
)

@Preview(name = "数据源 · 蜂窝（WCDMA，窄屏大字）", widthDp = 360, heightDp = 1500, fontScale = 1.5f)
@Composable
private fun CellularWcdmaPreview() = CellularPreview(
    CellularDetailUiState(
        reading = CellularReading(
            CellState.IN_SERVICE,
            CellMode.WCDMA,
            CellSignal(CellRat.WCDMA, power = -88, quality = -9),
            slotIndex = 1,
            timestampNanos = 0L,
        ),
        cells = CellInfoSnapshot(listOf(CellIdentityInfo(CellRat.WCDMA, true, pci = 301, channel = 10_713)), 0L),
        tools = previewTools,
    ),
    recording = RecorderState.Recording("preview", 61_000_000_000, 23, 2_400),
)

@Preview(name = "数据源 · 蜂窝（飞行模式）", widthDp = 390, heightDp = 800)
@Composable
private fun CellularAirplanePreview() = CellularPreview(
    CellularDetailUiState(reading = CellularReading(CellState.AIRPLANE, null, null, null, 0L), tools = previewTools),
)
