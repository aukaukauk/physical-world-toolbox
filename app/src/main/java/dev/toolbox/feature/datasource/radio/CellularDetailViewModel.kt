package dev.toolbox.feature.datasource.radio

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.core.source.SpanHistory
import dev.toolbox.core.source.cellular.CellInfoSnapshot
import dev.toolbox.core.source.cellular.CellularReading
import dev.toolbox.core.source.cellular.CellularSource
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.datasource.RecentRows
import dev.toolbox.feature.datasource.SourceCsvExporter
import dev.toolbox.feature.datasource.sourceRecorder
import dev.toolbox.feature.datasource.toolChips
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * 蜂窝小区数据源页。
 *
 * 信号强度不需要权限，页面展开完开始收集就订阅（调制解调器几秒报一次）；小区身份要精确位置权限，
 * 权限到位（页面调 [setActive]）、并且在服务中才订阅，大约三秒请求一次。曲线是最近 10 秒的主读数，不在服务中时清空。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CellularDetailViewModel(
    private val cellular: CellularSource?,
    catalog: ToolCatalog,
    hardware: HardwareInventory,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel(), RecordingPage {

    private val base = CellularDetailUiState(
        present = cellular != null,
        tools = toolChips(catalog.usingSource(DataSourceId.CELLULAR)) { hardware.supports(it) },
    )

    /** 精确位置权限到位后由页面置 true。 */
    private val active = MutableStateFlow(false)

    fun setActive(value: Boolean) {
        active.value = value
    }

    /** 录制器。蜂窝读数的时间戳是 `elapsedRealtimeNanos`，录制器用同一个时钟。 */
    override val recorder = sourceRecorder(records, viewModelScope, appScope)

    /** 「导出 CSV」：最近 10 秒的信号读数，列和录制的一样（[CellularDetailRecording]）。 */
    val exporter = SourceCsvExporter(viewModelScope)
    private val recent = RecentRows(CellularDetailRecording.COLUMNS.size)
    private val row = DoubleArray(CellularDetailRecording.COLUMNS.size)

    /** 最近一次小区信息（没有权限、不在服务中时为 null），填小区身份那几列。 */
    @Volatile
    private var latestCells: CellInfoSnapshot? = null

    /** 最近一条信号读数；开始录制时先记它一行。 */
    @Volatile
    private var latestReading: CellularReading? = null

    /** 刚点了开始、还没记过一行。 */
    private val seedPending = AtomicBoolean(false)

    init {
        // 调制解调器变了才报：信号稳定时开始录制后可能很久都没有新读数。录制器一开始先记一行
        // 手里最新的读数（页面开着，它就是现在的状态），时间是开始的那一刻
        viewModelScope.launch {
            recorder.state
                .map { (it as? RecorderState.Recording)?.recordId }
                .distinctUntilChanged()
                .collect { id ->
                    if (id == null || !seedPending.compareAndSet(true, false)) return@collect
                    val r = latestReading ?: return@collect
                    val seed = DoubleArray(CellularDetailRecording.COLUMNS.size)
                    CellularDetailRecording.fill(r, latestCells, seed)
                    recorder.append(seed, SystemClock.elapsedRealtimeNanos())
                }
        }
    }

    /**
     * 每条信号读数都经过这里：放进导出的缓冲，在录时追加一行。飞行模式、无服务时也录（状态一列写明，信号各列留空）。
     */
    private fun take(r: CellularReading) {
        latestReading = r
        CellularDetailRecording.fill(r, latestCells, row)
        recent.add(r.timestampNanos, row)
        if (recorder.isRecording) {
            seedPending.set(false)
            recorder.append(row, r.timestampNanos)
        }
    }

    /** 开始 / 停止录制。[title] 是页面标题（「蜂窝小区」）。 */
    fun toggleRecording(title: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            seedPending.set(true)
            recorder.start(
                tool = null,
                toolName = title,
                columns = CellularDetailRecording.COLUMNS,
                sourceKey = DataSourceId.CELLULAR.key.encode(),
            )
        }
    }

    fun dismissRecording() = recorder.dismiss()

    fun export(context: Context, title: String) =
        exporter.export(context, title, CellularDetailRecording.COLUMNS, recent.snapshot())

    fun dismissExport() = exporter.dismiss()

    override val pipeline: Flow<*> get() = state

    override fun onCleared() {
        recorder.close()
    }

    val state: StateFlow<CellularDetailUiState> = if (cellular == null) {
        flowOf(base)
    } else {
        val signal = cellular.readings.map<_, CellularReading?> { it }.onStart { emit(null) }
        // 只在有权限、且页面在显示读数时读小区信息；飞行模式、没有卡、无服务时不去请求
        val live = signal.map { cellularStatus(true, it?.state) == CellularStatus.LIVE }
        val cells = combine(active, live) { on, l -> on && l }
            .distinctUntilChanged()
            .flatMapLatest { on ->
                if (on) cellular.cellInfo.map<_, CellInfoSnapshot?> { it }.onStart { emit(null) } else flowOf(null)
            }
            .onEach { latestCells = it }
        // 录制和导出另订阅一次信号（数据源是共享的热流，只注册一次）：每条读数都要经过，不能被 combine 合并掉
        val recorded = cellular.readings.onEach(::take).map { }.onStart { emit(Unit) }
        combine(signal, cells, recorded) { r, c, _ -> base.copy(reading = r, cells = c) }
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

    /** 主读数（dBm）的历史。 */
    val history: StateFlow<HistorySnapshot> = if (cellular == null) {
        MutableStateFlow(HistorySnapshot.empty(1)).asStateFlow()
    } else {
        cellular.readings
            .signalHistory(spans, chartSpan) { it.primary?.power }
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, HistorySnapshot.empty(1))
    }
}
