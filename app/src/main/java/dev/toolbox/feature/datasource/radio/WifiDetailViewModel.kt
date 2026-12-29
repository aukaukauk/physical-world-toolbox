package dev.toolbox.feature.datasource.radio

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.core.source.SpanHistory
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.core.source.wifi.WifiSource
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.datasource.RecentRows
import dev.toolbox.feature.datasource.SourceCsvExporter
import dev.toolbox.feature.datasource.sourceRecorder
import dev.toolbox.feature.datasource.toolChips
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart

/**
 * Wi-Fi 数据源页。不需要运行时权限，页面展开完开始收集就订阅；数据源每秒读两次当前连接。
 * 曲线是最近 10 秒的 RSSI，断开时清空。
 */
class WifiDetailViewModel(
    private val wifi: WifiSource?,
    catalog: ToolCatalog,
    hardware: HardwareInventory,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel(), RecordingPage {

    private val base = WifiDetailUiState(
        present = wifi != null,
        // 没连上时第一帧就是说明，不先摆出曲线和参数再换掉
        reading = wifi?.blockedNow(),
        tools = toolChips(catalog.usingSource(DataSourceId.WIFI)) { hardware.supports(it) },
    )

    /** 录制器。Wi-Fi 读数的时间戳是 `elapsedRealtimeNanos`，录制器用同一个时钟。 */
    override val recorder = sourceRecorder(records, viewModelScope, appScope)

    /** 「导出 CSV」：最近 10 秒的读数（约 20 行），列和录制的一样（[WifiDetailRecording]）。 */
    val exporter = SourceCsvExporter(viewModelScope)
    private val recent = RecentRows(WifiDetailRecording.COLUMNS.size)
    private val row = DoubleArray(WifiDetailRecording.COLUMNS.size)

    /** 每条读数（约 500 ms 一条）都经过这里：放进导出的缓冲，在录时追加一行。断开、关闭时也录（各列留空）。 */
    private fun take(r: WifiReading) {
        WifiDetailRecording.fill(r, row)
        recent.add(r.timestampNanos, row)
        if (recorder.isRecording) recorder.append(row, r.timestampNanos)
    }

    /** 开始 / 停止录制。[title] 是页面标题（「Wi-Fi」）。 */
    fun toggleRecording(title: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            recorder.start(
                tool = null,
                toolName = title,
                columns = WifiDetailRecording.COLUMNS,
                sourceKey = DataSourceId.WIFI.key.encode(),
            )
        }
    }

    fun dismissRecording() = recorder.dismiss()

    fun export(context: Context, title: String) =
        exporter.export(context, title, WifiDetailRecording.COLUMNS, recent.snapshot())

    fun dismissExport() = exporter.dismiss()

    override val pipeline: Flow<*> get() = state

    override fun onCleared() {
        recorder.close()
    }

    val state: StateFlow<WifiDetailUiState> = if (wifi == null) {
        flowOf(base)
    } else {
        wifi.readings
            .onEach(::take)
            // 页面上不写读数的时间，只有时间不一样的不用再画
            .distinctUntilChanged { old, new -> old == new.copy(timestampNanos = old.timestampNanos) }
            .map<_, WifiReading?> { it }
            .onStart { emit(wifi.blockedNow()) }
            .map { r -> base.copy(reading = r) }
    }
        .stateInScreen(viewModelScope, base)

    private val _chartSpan = MutableStateFlow(HistorySpan.TEN_SECONDS)

    /** 图表看多长。 */
    val chartSpan: StateFlow<HistorySpan> = _chartSpan.asStateFlow()

    fun selectSpan(value: HistorySpan) {
        _chartSpan.value = value
    }

    /** 图表的三段历史。页面在后台时留着，回来接着记，中间断开。 */
    private val spans = SpanHistory(axes = 1)

    /** RSSI（dBm）的历史。 */
    val history: StateFlow<HistorySnapshot> = if (wifi == null) {
        MutableStateFlow(HistorySnapshot.empty(1)).asStateFlow()
    } else {
        wifi.readings
            .signalHistory(spans, chartSpan) { r -> r.rssiDbm?.takeIf { r.link == WifiLink.CONNECTED } }
            .stateInScreen(viewModelScope, HistorySnapshot.empty(1))
    }
}
