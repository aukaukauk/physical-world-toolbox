package dev.toolbox.feature.datasource.radio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.cellular.CellInfoSnapshot
import dev.toolbox.core.source.cellular.CellularReading
import dev.toolbox.core.source.cellular.CellularSource
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.datasource.ChartSpan
import dev.toolbox.feature.datasource.LATER_HINT_MILLIS
import dev.toolbox.feature.datasource.LaterAction
import dev.toolbox.feature.datasource.toolChips
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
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
) : ViewModel() {

    private val base = CellularDetailUiState(
        present = cellular != null,
        tools = toolChips(catalog.usingSource(DataSourceId.CELLULAR)) { hardware.supports(it) },
    )

    /** 精确位置权限到位后由页面置 true。 */
    private val active = MutableStateFlow(false)
    private val hint = MutableStateFlow<LaterAction?>(null)
    private var hintJob: Job? = null

    fun setActive(value: Boolean) {
        active.value = value
    }

    fun onLater(action: LaterAction) {
        hint.value = action
        hintJob?.cancel()
        hintJob = viewModelScope.launch {
            delay(LATER_HINT_MILLIS)
            hint.value = null
        }
    }

    val state: StateFlow<CellularDetailUiState> = if (cellular == null) {
        hint.map { base.copy(laterHint = it) }
    } else {
        val signal = cellular.readings.map<_, CellularReading?> { it }.onStart { emit(null) }
        // 只在有权限、且页面在显示读数时读小区信息；飞行模式、没有卡、无服务时不去请求
        val live = signal.map { cellularStatus(true, it?.state) == CellularStatus.LIVE }
        val cells = combine(active, live) { on, l -> on && l }
            .distinctUntilChanged()
            .flatMapLatest { on ->
                if (on) cellular.cellInfo.map<_, CellInfoSnapshot?> { it }.onStart { emit(null) } else flowOf(null)
            }
        combine(signal, cells, hint) { r, c, h -> base.copy(reading = r, cells = c, laterHint = h) }
    }
        .stateInScreen(viewModelScope, base)

    /** 最近 10 秒的主读数（dBm）。 */
    val history: StateFlow<HistorySnapshot> = if (cellular == null) {
        MutableStateFlow(HistorySnapshot.empty(1)).asStateFlow()
    } else {
        cellular.readings
            .signalHistory { it.primary?.power }
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, HistorySnapshot.empty(1))
    }

    /** 曲线纵轴：设计稿的范围，读数超出时往外扩。 */
    val span: StateFlow<ChartSpan> = history
        .map { historySpan(CELL_SPAN, it) }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, CELL_SPAN)
}
