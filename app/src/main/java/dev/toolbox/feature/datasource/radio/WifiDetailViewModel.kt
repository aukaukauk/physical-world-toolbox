package dev.toolbox.feature.datasource.radio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.core.source.wifi.WifiSource
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.datasource.ChartSpan
import dev.toolbox.feature.datasource.LATER_HINT_MILLIS
import dev.toolbox.feature.datasource.LaterAction
import dev.toolbox.feature.datasource.toolChips
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * Wi-Fi 数据源页。不需要运行时权限，页面展开完开始收集就订阅；数据源每秒读两次当前连接。
 * 曲线是最近 10 秒的 RSSI，断开时清空。
 */
class WifiDetailViewModel(
    private val wifi: WifiSource?,
    catalog: ToolCatalog,
    hardware: HardwareInventory,
) : ViewModel() {

    private val base = WifiDetailUiState(
        present = wifi != null,
        tools = toolChips(catalog.usingSource(DataSourceId.WIFI)) { hardware.supports(it) },
    )

    private val hint = MutableStateFlow<LaterAction?>(null)
    private var hintJob: Job? = null

    fun onLater(action: LaterAction) {
        hint.value = action
        hintJob?.cancel()
        hintJob = viewModelScope.launch {
            delay(LATER_HINT_MILLIS)
            hint.value = null
        }
    }

    val state: StateFlow<WifiDetailUiState> = if (wifi == null) {
        hint.map { base.copy(laterHint = it) }
    } else {
        combine(wifi.readings.map<_, WifiReading?> { it }.onStart { emit(null) }, hint) { r, h ->
            base.copy(reading = r, laterHint = h)
        }
    }
        .stateInScreen(viewModelScope, base)

    /** 最近 10 秒的 RSSI（dBm）。 */
    val history: StateFlow<HistorySnapshot> = if (wifi == null) {
        MutableStateFlow(HistorySnapshot.empty(1)).asStateFlow()
    } else {
        wifi.readings
            .signalHistory { r -> r.rssiDbm?.takeIf { r.link == WifiLink.CONNECTED } }
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, HistorySnapshot.empty(1))
    }

    /** 曲线纵轴：设计稿的范围，读数超出时往外扩。 */
    val span: StateFlow<ChartSpan> = history
        .map { historySpan(WIFI_SPAN, it) }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, WIFI_SPAN)
}
