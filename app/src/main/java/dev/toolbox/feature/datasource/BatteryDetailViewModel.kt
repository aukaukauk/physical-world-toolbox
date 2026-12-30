package dev.toolbox.feature.datasource

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.RowThrottle
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SpanHistory
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatterySource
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
import kotlinx.coroutines.flow.onStart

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
) : ViewModel(), RecordingPage {

    private val base = BatteryDetailUiState(
        present = battery != null,
        tools = toolChips(catalog.usingSource(DataSourceId.BATTERY)) { hardware.supports(it) },
    )

    /** 录制器。电池读数的时间戳是 `elapsedRealtimeNanos`，录制器用同一个时钟。 */
    override val recorder = sourceRecorder(records, viewModelScope, appScope)

    /** 「导出 CSV」：最近 10 秒的每一条读数（约每秒 4 行），列和录制的一样（[BatteryDetailRecording]）。 */
    val exporter = SourceCsvExporter(viewModelScope)
    private val recent = RecentRows(BatteryDetailRecording.COLUMNS.size)
    private val row = DoubleArray(BatteryDetailRecording.COLUMNS.size)
    private val throttle = RowThrottle(BatteryDetailRecording.MIN_ROW_INTERVAL_NANOS)

    /** 每条读数都经过这里（Default 线程上一条接一条）：放进导出的缓冲；在录时每秒最多追加一行。 */
    private fun take(r: BatteryReading) {
        BatteryDetailRecording.fill(r, row)
        recent.add(r.timestampNanos, row)
        val start = recorder.startedAtNanos ?: return
        if (throttle.tryPass(r.timestampNanos, start)) recorder.append(row, r.timestampNanos)
    }

    /** 开始 / 停止录制。[title] 是页面标题（「电池」）。 */
    fun toggleRecording(title: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            recorder.start(
                tool = null,
                toolName = title,
                columns = BatteryDetailRecording.COLUMNS,
                sourceKey = DataSourceId.BATTERY.key.encode(),
            )
        }
    }

    fun dismissRecording() = recorder.dismiss()

    fun export(context: Context, title: String) =
        exporter.export(context, title, BatteryDetailRecording.COLUMNS, recent.snapshot())

    fun dismissExport() = exporter.dismiss()

    override val pipeline: Flow<*> get() = state

    override fun onCleared() {
        recorder.close()
    }

    val state: StateFlow<BatteryDetailUiState> = if (battery == null) {
        flowOf(base)
    } else {
        battery.readings
            .onEach(::take)
            // 页面上不写读数的时间，只有时间不一样的不用再画
            .distinctUntilChanged { old, new -> old == new.copy(timestampNanos = old.timestampNanos) }
            .onStart<BatteryReading?> { emit(null) }
            .map { r -> base.copy(reading = r) }
    }
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, base)

    private val _chartSpan = MutableStateFlow(HistorySpan.TEN_SECONDS)

    /** 图表看多长。 */
    val chartSpan: StateFlow<HistorySpan> = _chartSpan.asStateFlow()

    fun selectSpan(value: HistorySpan) {
        _chartSpan.value = value
    }

    /** 图表的三段历史。页面在后台时留着，回来接着记，中间断开。 */
    private val spans = SpanHistory(axes = 1)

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
