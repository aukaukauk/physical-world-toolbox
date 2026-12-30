package dev.toolbox.feature.datasource

import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.RowThrottle
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatterySource
import dev.toolbox.core.startingWithLast
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach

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
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : SourceDetailViewModel(DataSourceId.BATTERY, BatteryDetailRecording.COLUMNS, records, appScope) {

    private val base = BatteryDetailUiState(
        present = battery != null,
        tools = toolChips(catalog.usingSource(DataSourceId.BATTERY)) { hardware.supports(it) },
    )

    private val throttle = RowThrottle(BatteryDetailRecording.MIN_ROW_INTERVAL_NANOS)

    /** 每条读数都经过这里（Default 线程上一条接一条）：放进导出的缓冲；在录时每秒最多追加一行。 */
    private fun take(r: BatteryReading) {
        BatteryDetailRecording.fill(r, row)
        recent.add(r.timestampNanos, row)
        if (!recorder.isRecording) {
            throttle.reset()
            return
        }
        if (throttle.tryPass(r.timestampNanos)) recorder.append(row, r.timestampNanos)
    }

    override val pipeline: Flow<*> get() = state

    val state: StateFlow<BatteryDetailUiState> = if (battery == null) {
        flowOf(base)
    } else {
        battery.readings
            .onEach(::take)
            // 页面上不写读数的时间，只有时间不一样的不用再画
            .distinctUntilChanged { old, new -> old == new.copy(timestampNanos = old.timestampNanos) }
            .startingWithLast()
            .map { r -> base.copy(reading = r) }
    }
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, base)

    /**
     * 电流（mA）的历史。读数每 250 ms 一条，两条之间每帧补一个同样的点（[recordHeld]），曲线平滑地往左滚，
     * 不是每 250 ms 跳一下。本机不上报电流时没有点。
     */
    val history: StateFlow<HistorySnapshot> = if (battery == null) {
        MutableStateFlow(HistorySnapshot.empty(1)).asStateFlow()
    } else {
        battery.readings
            .mapNotNull { r ->
                r.currentMilliAmps?.let { SensorReading(floatArrayOf(it), r.timestampNanos, SensorAccuracy.HIGH, null) }
            }
            .recordHeld(spans, chartSpan)
            .stateInScreen(viewModelScope, HistorySnapshot.empty(1))
    }
}
