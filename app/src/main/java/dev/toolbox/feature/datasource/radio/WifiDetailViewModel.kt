package dev.toolbox.feature.datasource.radio

import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.core.source.wifi.WifiSource
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.datasource.SourceDetailViewModel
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
) : SourceDetailViewModel(DataSourceId.WIFI, WifiDetailRecording.COLUMNS, records, appScope) {

    private val base = WifiDetailUiState(
        present = wifi != null,
        // 没连上时第一帧就是说明，不先摆出曲线和参数再换掉
        reading = wifi?.blockedNow(),
        tools = toolChips(catalog.usingSource(DataSourceId.WIFI)) { hardware.supports(it) },
    )

    /** 每条读数（约 500 ms 一条）都经过这里：放进导出的缓冲，在录时追加一行。断开、关闭时也录（各列留空）。 */
    private fun take(r: WifiReading) {
        WifiDetailRecording.fill(r, row)
        recent.add(r.timestampNanos, row)
        if (recorder.isRecording) recorder.append(row, r.timestampNanos)
    }

    override val pipeline: Flow<*> get() = state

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

    /** RSSI（dBm）的历史。 */
    val history: StateFlow<HistorySnapshot> = if (wifi == null) {
        MutableStateFlow(HistorySnapshot.empty(1)).asStateFlow()
    } else {
        wifi.readings
            .signalHistory(spans, chartSpan) { r -> r.rssiDbm?.takeIf { r.link == WifiLink.CONNECTED } }
            .stateInScreen(viewModelScope, HistorySnapshot.empty(1))
    }
}
