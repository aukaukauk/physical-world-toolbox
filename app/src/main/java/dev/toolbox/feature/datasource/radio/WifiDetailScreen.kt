package dev.toolbox.feature.datasource.radio

import androidx.compose.runtime.Composable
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
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.recordingViewModel
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.core.source.RollingHistory
import dev.toolbox.core.source.wifi.WifiChannelWidth
import dev.toolbox.core.source.wifi.WifiGeneration
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.core.source.wifi.WifiSecurity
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
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.whenSettled
import kotlin.math.sin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** Wi-Fi 数据源页入口。 */
@Composable
internal fun WifiDetailRoute(nav: AppNavigator) {
    val vm = recordingViewModel(key = "wifi") {
        WifiDetailViewModel(it.sources.wifi, it.catalog, it.hardware, records = { it.records }, appScope = it.appScope)
    }
    // 页面展开完才收集，数据源也就那时才开始读
    val state by vm.state.collectAsStateWhenSettled()
    val span by vm.chartSpan.collectAsStateWithLifecycle()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    val export = rememberSourceExport(vm.exporter)
    val context = LocalContext.current
    val title = stringResource(DataSourceId.WIFI.title)
    WifiDetailScreen(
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
 * Wi-Fi 数据源页：RSSI、图表、当前连接的参数、用到它的工具、录制 / 导出。
 *
 * Wi-Fi 关着、没连上时，读数区换成说明，不画曲线、不列参数、不放底部按钮（不显示 0 或断开前的旧值）。
 * 正在录制时底部按钮留着：掉线期间录制照常继续（各列留空，见 [WifiDetailRecording]），停止按钮不能消失。
 * 带宽只在已经有精确位置权限时才有（见 `WifiSource`），这一页不申请权限，没有时写「—」。
 */
@Composable
fun WifiDetailScreen(
    state: WifiDetailUiState,
    history: Flow<HistorySnapshot>,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
    span: HistorySpan = HistorySpan.TEN_SECONDS,
    onSpan: (HistorySpan) -> Unit = {},
    recording: RecorderState = RecorderState.Idle,
    export: SourceExportState = SourceExportState.Idle,
    actions: SourceBarActions = SourceBarActions.Noop,
) {
    val title = stringResource(DataSourceId.WIFI.title)
    val chart = rememberSourceChart(history, 1)
    val look = signalLook(stringResource(R.string.datasource_wifi_rssi), WIFI_RANGE)
    SourcePage(
        title = title,
        onBack = onBack,
        category = Category.WIRELESS,
        info = listOf(referenceRow(stringResource(R.string.source_wifi_reference))),
        bottomBar = if (showSourceBar(state.readable, recording)) {
            {
                val connected = state.status == WifiStatus.CONNECTED
                SourceActionBar(recording, export, canRecord = connected, canExport = state.reading != null, actions = actions)
            }
        } else {
            null
        },
        wide = if (state.readable) ({ WideChart(chart, look, span, onSpan, title) }) else null,
        chart = chart,
    ) {
        StatusSwap(state.status.takeUnless { it == WifiStatus.WAITING } ?: WifiStatus.CONNECTED) { status ->
            when (status) {
                WifiStatus.ABSENT -> StatusPanel(
                    stringResource(R.string.datasource_blocked_title),
                    stringResource(R.string.datasource_wifi_absent),
                )
                WifiStatus.OFF -> StatusPanel(
                    stringResource(R.string.datasource_wifi_off_title),
                    stringResource(R.string.datasource_wifi_off),
                )
                WifiStatus.DISCONNECTED -> StatusPanel(
                    stringResource(R.string.datasource_wifi_disconnected_title),
                    stringResource(R.string.datasource_wifi_disconnected),
                )
                WifiStatus.WAITING, WifiStatus.CONNECTED -> {
                    SignalHead(title, SourceGauge.WIFI, chart, state.reading?.rssiDbm)
                    ChartSection(chart, look, span, onSpan, title)
                }
            }
            if (status == WifiStatus.CONNECTED) FactCard(radioFacts(wifiFields(state.reading)))
        }
        UsedByRow(state.tools, onTool)
    }
}

// ── 预览 ──

private val previewTools = toolChips(ToolCatalog.usingSource(DataSourceId.WIFI)) { true }

@Composable
private fun WifiPreview(
    state: WifiDetailUiState,
    history: Flow<HistorySnapshot>? = null,
    recording: RecorderState = RecorderState.Idle,
    export: SourceExportState = SourceExportState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        WifiDetailScreen(
            state = state,
            history = history ?: MutableStateFlow(HistorySnapshot.empty(1)),
            onBack = {},
            onTool = {},
            recording = recording,
            export = export,
        )
    }
}

private fun rssiHistory(): Flow<HistorySnapshot> {
    val h = RollingHistory(1)
    for (i in 0..200) h.add(i * 50_000_000L, floatArrayOf((-58f + 2f * sin(i * 0.05f) + sin(i * 0.22f)).toInt().toFloat()))
    return MutableStateFlow(h.snapshot())
}

private val previewReading = WifiReading(
    link = WifiLink.CONNECTED,
    rssiDbm = -58,
    frequencyMhz = 5180,
    linkSpeedMbps = 866,
    generation = WifiGeneration.WIFI_6,
    security = WifiSecurity.WPA3_SAE,
    channelWidth = WifiChannelWidth.MHZ_80,
    timestampNanos = 0L,
)

@Preview(name = "数据源 · Wi-Fi（已连接）", widthDp = 390, heightDp = 1000)
@Composable
private fun WifiConnectedPreview() = WifiPreview(
    WifiDetailUiState(reading = previewReading, tools = previewTools),
    rssiHistory(),
)

@Preview(name = "数据源 · Wi-Fi（没有位置权限，窄屏大字）", widthDp = 360, heightDp = 1400, fontScale = 1.5f)
@Composable
private fun WifiLargeFontPreview() = WifiPreview(
    WifiDetailUiState(
        reading = previewReading.copy(channelWidth = null, security = WifiSecurity.WPA_EAP),
        tools = previewTools,
    ),
    export = SourceExportState.Failed,
)

@Preview(name = "数据源 · Wi-Fi（已关闭）", widthDp = 390, heightDp = 800)
@Composable
private fun WifiOffPreview() = WifiPreview(
    WifiDetailUiState(reading = WifiReading(WifiLink.OFF, timestampNanos = 0L), tools = previewTools),
)

@Preview(name = "数据源 · Wi-Fi（录制中掉线）", widthDp = 390, heightDp = 900)
@Composable
private fun WifiDroppedWhileRecordingPreview() = WifiPreview(
    WifiDetailUiState(reading = WifiReading(WifiLink.DISCONNECTED, timestampNanos = 0L), tools = previewTools),
    recording = RecorderState.Recording("preview", 42_000_000_000, 84, 3_900),
)

@Preview(name = "数据源 · Wi-Fi（未连接）", widthDp = 390, heightDp = 800)
@Composable
private fun WifiDisconnectedPreview() = WifiPreview(
    WifiDetailUiState(reading = WifiReading(WifiLink.DISCONNECTED, timestampNanos = 0L), tools = previewTools),
)
