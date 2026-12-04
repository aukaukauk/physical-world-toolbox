package dev.toolbox.feature.datasource.radio

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BluetoothScanSource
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

/**
 * 蓝牙数据源页。权限到位（页面调 [setActive]）才订阅，订阅期间数据源做低延迟 BLE 扫描；
 * 页面不收集（离开一秒后）或 app 退到后台时扫描停止。数据源每秒一份快照，表格也就每秒换一次。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BluetoothDetailViewModel(
    private val source: BluetoothScanSource?,
    catalog: ToolCatalog,
    hardware: HardwareInventory,
) : ViewModel() {

    private val base = BluetoothDetailUiState(
        present = source != null,
        tool = toolChips(listOf(catalog[ToolId.BLE_SCAN])) { hardware.supports(it) }.first(),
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

    val state: StateFlow<BluetoothDetailUiState> = if (source == null) {
        hint.map { base.copy(laterHint = it) }
    } else {
        val snapshots = active.flatMapLatest { on ->
            if (!on) flowOf(null) else source.readings.onStart<BleScanSnapshot?> { emit(null) }
        }
        combine(snapshots, hint) { s, h -> bluetoothDetailState(base, s).copy(laterHint = h) }
    }
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, base)
}
