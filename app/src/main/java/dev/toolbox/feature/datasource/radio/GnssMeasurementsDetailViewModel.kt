package dev.toolbox.feature.datasource.radio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssMeasurementSource
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.datasource.LATER_HINT_MILLIS
import dev.toolbox.feature.datasource.LaterAction
import dev.toolbox.feature.datasource.toolChips
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/** 表格每秒最多换两次：GNSS 多数是每秒一个历元，个别芯片更快，再快也看不清。 */
private const val TABLE_MAX_HZ = 2

/**
 * GNSS 原始观测量页。精确位置权限到位、系统定位打开（页面调 [setActive]）才注册观测量回调；
 * 页面不收集（离开一秒后）或 app 退到后台时注销。表格每秒最多换 [TABLE_MAX_HZ] 次。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GnssMeasurementsDetailViewModel(
    private val source: GnssMeasurementSource?,
    catalog: ToolCatalog,
    hardware: HardwareInventory,
) : ViewModel() {

    private val base = GnssMeasurementsDetailUiState(
        present = source != null,
        tool = toolChips(listOf(catalog[ToolId.SKY_VIEW])) { hardware.supports(it) }.first(),
    )

    /** 权限到位后由页面置 true。 */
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

    val state: StateFlow<GnssMeasurementsDetailUiState> = if (source == null) {
        hint.map { base.copy(laterHint = it) }
    } else {
        val snapshots = active.flatMapLatest { on ->
            if (!on) {
                flowOf(null)
            } else {
                source.readings
                    .perFrame(maxHz = TABLE_MAX_HZ)
                    .onStart<GnssMeasurementSnapshot?> { emit(null) }
            }
        }
        combine(snapshots, hint) { s, h -> gnssMeasurementsDetailState(base, s).copy(laterHint = h) }
    }
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, base)
}
