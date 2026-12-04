package dev.toolbox.feature.cellsignal

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.cellular.CellState
import dev.toolbox.core.source.cellular.CellularReading
import dev.toolbox.core.source.cellular.CellularSource
import dev.toolbox.core.source.cellular.SimCellsSnapshot
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * 蜂窝信号页。
 *
 * 信号强度（数据卡）不需要权限，页面展开完就订阅；每张卡的服务小区和邻区要精确位置权限，权限到位
 * （页面调 [setActive]）后才订阅，大约 3 秒请求一次。曲线是最近 60 秒的主读数，每秒一个点。
 * 离开页面或退到后台时都注销（数据源按前台和订阅者开关）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CellSignalViewModel(private val cellular: CellularSource?) : ViewModel() {

    private val active = MutableStateFlow(false)
    private val recordHint = MutableStateFlow(false)
    private var hintJob: Job? = null

    /** 精确位置权限和定位开关都到位后由页面置 true。 */
    fun setActive(value: Boolean) {
        active.value = value
    }

    /** 录制以后统一做：按钮文字换成「后续版本提供」约两秒。 */
    fun onRecord() {
        hintJob?.cancel()
        recordHint.value = true
        hintJob = viewModelScope.launch {
            delay(RECORD_HINT_MILLIS)
            recordHint.value = false
        }
    }

    private val signal: StateFlow<CellularReading?> =
        (cellular?.readings ?: emptyFlow()).stateInScreen(viewModelScope, null)

    /** 每秒取一次最近的主读数，攒成 60 秒的曲线。 */
    private val history: Flow<List<SeriesPoint>> = flow {
        val series = SignalSeries()
        while (true) {
            val r = signal.value
            val live = r?.state == CellState.IN_SERVICE
            series.add(SystemClock.elapsedRealtimeNanos(), r?.primary?.power?.takeIf { live }?.toFloat())
            emit(series.points())
            delay(SAMPLE_MILLIS)
        }
    }

    private val cells: Flow<SimCellsSnapshot?> = active.flatMapLatest { on ->
        if (on && cellular != null) cellular.simCells.map<SimCellsSnapshot, SimCellsSnapshot?> { it }.onStart { emit(null) } else flowOf(null)
    }

    val state: StateFlow<CellSignalUiState> = if (cellular == null) {
        recordHint.map { CellSignalUiState(present = false, recordHint = it) }
    } else {
        combine(signal, cells, history, recordHint) { r, c, h, hint -> buildCellState(true, r, c, h, hint) }
            .flowOn(Dispatchers.Default)
    }.stateInScreen(viewModelScope, CellSignalUiState(present = cellular != null))

    companion object {
        const val RECORD_HINT_MILLIS = 2_000L
        const val SAMPLE_MILLIS = 1_000L
    }
}
