package dev.toolbox.feature.cellsignal

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.cellular.CellState
import dev.toolbox.core.source.cellular.CellularReading
import dev.toolbox.core.source.cellular.CellularSource
import dev.toolbox.core.source.cellular.SimCellsSnapshot
import dev.toolbox.core.startingWithLast
import dev.toolbox.core.stateInScreen
import dev.toolbox.ui.components.SeriesPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/**
 * 蜂窝信号页。
 *
 * 信号强度（数据卡）不需要权限，页面展开完就订阅；每张卡的服务小区和邻区要精确位置权限，权限到位
 * （页面调 [setActive]）后才订阅，大约 3 秒请求一次。曲线是最近 60 秒的主读数，每秒一个点。
 * 离开页面或退到后台时都注销（数据源按前台和订阅者开关）。
 *
 * 录制（[recorder]）：数据卡每报一次信号就记一行（[CellRecording]），时间戳用读数自带的 `elapsedRealtimeNanos`。
 * 调制解调器变了才报，信号不变时记录里的行就稀疏；曲线那样按秒补的点不进记录。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CellSignalViewModel(
    private val cellular: CellularSource?,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel(), RecordingPage {

    private val active = MutableStateFlow(false)
    private val slot = MutableStateFlow<Int?>(null)

    /** 录制器。离开页面、锁屏也接着录（[RecordingPage]）。 */
    override val recorder = Recorder(
        store = records,
        scope = viewModelScope,
        finishScope = appScope,
        clock = SystemClock::elapsedRealtimeNanos,
    )

    /** 最新的各卡小区信息（没有权限、还没收到为 null）；录制的每一行取服务小区的 PCI、信道号用。 */
    @Volatile
    private var latestCells: SimCellsSnapshot? = null

    /** 刚点了开始、还没记过一行：录制器一开始就先记一行当时的读数。只在主线程上读写。 */
    private var seedPending = false

    /** 精确位置权限和定位开关都到位后由页面置 true。 */
    fun setActive(value: Boolean) {
        active.value = value
    }

    /** 双卡时看哪一张。只换页面上画的，录制的一直是数据卡。 */
    fun selectSlot(slotIndex: Int) {
        slot.value = slotIndex
    }

    // 每一条读数都经过这里（曲线、界面状态的合并在下游），录制在这里追加
    private val signal: StateFlow<CellularReading?> =
        (cellular?.readings ?: emptyFlow()).onEach(::record).stateInScreen(viewModelScope, null)

    init {
        // 调制解调器变了才报：信号稳定时开始录制后可能很久都没有新读数。录制器一开始先记一行
        // 手里最新的读数（页面开着，它就是现在的状态），时间是开始的那一刻
        viewModelScope.launch {
            recorder.state
                .map { (it as? RecorderState.Recording)?.recordId }
                .distinctUntilChanged()
                .collect { id ->
                    if (id == null || !seedPending) return@collect
                    seedPending = false
                    signal.value?.let { recorder.append(CellRecording.row(it, latestCells), SystemClock.elapsedRealtimeNanos()) }
                }
        }
    }

    private fun record(reading: CellularReading) {
        if (!recorder.isRecording) return
        seedPending = false
        recorder.append(CellRecording.row(reading, latestCells), reading.timestampNanos)
    }

    /**
     * 录制按钮：没在录就开始，在录就停止并保存。[toolName] 是工具名（页面从资源里取），拼进默认标题。
     * 飞行模式、没有卡、无服务时也能录（状态一列写明，指标为空）；切换数据卡后接着录（「卡槽」一列会变）。
     */
    fun toggleRecording(toolName: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            seedPending = true
            recorder.start(ToolId.CELLULAR, toolName, CellRecording.COLUMNS, sourceKey = CellRecording.SOURCE_KEY)
        }
    }

    /** 「已保存」「出错」的提示看过了。 */
    fun dismissRecording() = recorder.dismiss()

    override val pipeline: Flow<*> get() = state

    override fun onCleared() {
        recorder.close()
    }

    private var keptCells: SimCellsSnapshot? = null

    private fun Flow<SimCellsSnapshot?>.keepingLast() = map { now -> now?.keepingCells(keptCells).also { keptCells = it } }

    private val series = SignalSeries()

    /** 每秒取一次最近的主读数，攒成 60 秒的曲线（只给界面，不进记录）。离开一会儿再回来接着画，中间断开。 */
    private val history: Flow<List<SeriesPoint>> = flow {
        series.add(SystemClock.elapsedRealtimeNanos(), null)
        while (true) {
            val r = signal.value
            val live = r?.state == CellState.IN_SERVICE
            series.add(SystemClock.elapsedRealtimeNanos(), r?.primary?.power?.takeIf { live }?.toFloat())
            emit(series.points())
            delay(SAMPLE_MILLIS)
        }
    }

    // 录制用的是数据源原样给的；页面上画的在卡还没回结果时接着用离开前的
    private val cells: Flow<SimCellsSnapshot?> = active.flatMapLatest { on ->
        if (on && cellular != null) cellular.simCells else flowOf(null)
    }.onEach { latestCells = it }.keepingLast().startingWithLast()

    val state: StateFlow<CellSignalUiState> = if (cellular == null) {
        flowOf(CellSignalUiState(present = false))
    } else {
        // 曲线每秒添一个点，信号和小区几秒才变一次：曲线添点时不用把小区重新整理一遍
        combine(signal, cells, slot) { r, c, s -> buildCellState(true, r, c, emptyList(), slot = s) }
            .combine(history) { page, points -> page.copy(history = points) }
            .flowOn(Dispatchers.Default)
    }.stateInScreen(viewModelScope, CellSignalUiState(present = cellular != null))

    companion object {
        const val SAMPLE_MILLIS = 1_000L
    }
}
