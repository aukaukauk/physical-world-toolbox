package dev.toolbox.feature.datasource

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatterySource
import dev.toolbox.core.source.historySnapshots
import dev.toolbox.core.stateInScreen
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
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * 电池数据源页。有人收集 [state] / [history] 时才订阅电池（[stateInScreen]），页面展开完才收集
 * （`collectAsStateWhenSettled`），离开页面或退到后台就停，数据源随之注销广播、停止轮询。
 *
 * 读数每秒约 4 次（[dev.toolbox.core.source.battery.BATTERY_POLL_MILLIS]），不需要再降频。
 */
class BatteryDetailViewModel(
    private val battery: BatterySource?,
    catalog: ToolCatalog,
    hardware: HardwareInventory,
) : ViewModel() {

    private val base = BatteryDetailUiState(
        present = battery != null,
        tools = toolChips(catalog.usingSource(DataSourceId.BATTERY)) { hardware.supports(it) },
    )

    private val hint = MutableStateFlow<LaterAction?>(null)
    private var hintJob: Job? = null

    /** 录制、导出这一版都不做：按钮文字换成「后续版本提供」约两秒。 */
    fun onLater(action: LaterAction) {
        hint.value = action
        hintJob?.cancel()
        hintJob = viewModelScope.launch {
            delay(LATER_HINT_MILLIS)
            hint.value = null
        }
    }

    val state: StateFlow<BatteryDetailUiState> = if (battery == null) {
        hint.map { base.copy(laterHint = it) }
    } else {
        combine(battery.readings.onStart<BatteryReading?> { emit(null) }, hint) { r, h ->
            base.copy(reading = r, laterHint = h)
        }
    }
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, base)

    /**
     * 最近 10 秒的电流（mA）。读数每 250 ms 一条，两条之间每帧补一个同样的点（[holdLast]），曲线平滑地往左滚，
     * 不是每 250 ms 跳一下。本机不上报电流时没有点。
     */
    val history: StateFlow<HistorySnapshot> = if (battery == null) {
        MutableStateFlow(HistorySnapshot.empty(1)).asStateFlow()
    } else {
        battery.readings
            .mapNotNull { r ->
                r.currentMilliAmps?.let { SensorReading(floatArrayOf(it), r.timestampNanos, SensorAccuracy.HIGH, null) }
            }
            .holdLast()
            .historySnapshots(axes = 1)
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, HistorySnapshot.empty(1))
    }

    /** 曲线的纵轴。取整到好读的刻度，电流小幅波动时不变，图表不跟着重组。 */
    val span: StateFlow<ChartSpan?> = history
        .map(::batterySpan)
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, null)
}
