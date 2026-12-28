package dev.toolbox.feature.blescan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.bluetooth.BlePacket
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BluetoothScanSource
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.blescan.translate.BleKindGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update

/**
 * 蓝牙扫描页。
 *
 * 「附近设备」权限到位（页面调 [setActive]）且没有按「停止扫描」时订阅数据源，数据源做低延迟 BLE 扫描、每秒一份快照；
 * 按下停止就退订（扫描随即停止），表格停在那一刻。离开页面或退到后台时扫描同样停止。
 *
 * 快照和页面操作合并成一条流按顺序交给 [BleScanTracker]，信号历史在它里面，不会被两个线程同时改。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BleScanViewModel(
    private val source: BluetoothScanSource?,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private val active = MutableStateFlow(false)
    private val shown = MutableStateFlow(true)
    private val controls = MutableStateFlow(BleControls(sort = options.choice(OptionKey.SORT, BleSort.SIGNAL)))
    private val tracker = BleScanTracker()

    /** 上一次交给 [tracker] 的操作。只在合并后的那条流里读写。 */
    private var applied = controls.value

    /** 权限（Android 11 及以下还有定位开关）到位后由页面置 true。 */
    fun setActive(value: Boolean) {
        active.value = value
    }

    /** 页面是不是停在「周围设备」这一档。切到「可配对」时退订（两种扫描抢同一根天线），表格留着，切回来接着扫。 */
    fun setShown(value: Boolean) {
        shown.value = value
    }

    fun toggleRunning() = controls.update { it.copy(running = !it.running) }

    fun setSort(sort: BleSort) {
        controls.update { it.copy(sort = sort) }
        options.put(OptionKey.SORT, sort)
    }

    fun setQuery(query: String) = controls.update { if (it.filter.query == query) it else it.copy(filter = it.filter.copy(query = query)) }

    fun setMinRssi(dbm: Int?) = controls.update { it.copy(filter = it.filter.copy(minRssiDbm = dbm)) }

    fun setConnectableOnly(value: Boolean) = controls.update { it.copy(filter = it.filter.copy(connectableOnly = value)) }

    /** 「种类」筛选；null 为全部。 */
    fun setGroup(group: BleKindGroup?) = controls.update { it.copy(filter = it.filter.copy(group = group)) }

    /** 选中一台设备看详情；null 回到列表。 */
    fun select(address: String?) = controls.update { it.copy(selected = address) }

    /** 这台设备最近收到的包，旧的在前。 */
    fun packets(address: String): List<BlePacket> = source?.packets(address).orEmpty()

    /** 展开、收起列表最下面的「未识别」。 */
    fun toggleUnknown() = controls.update { it.copy(showUnknown = !it.showUnknown) }

    private sealed interface Input {
        data class Controls(val value: BleControls) : Input
        data class Snapshot(val value: BleScanSnapshot) : Input
        data object Reset : Input
    }

    private fun scanInputs(source: BluetoothScanSource): Flow<Input> =
        combine(active, controls.map { it.running }.distinctUntilChanged(), shown) { on, running, visible -> on to (running && visible) }.flatMapLatest { (on, running) ->
            when {
                !on -> flowOf(Input.Reset)
                // 停下，或者切到了「可配对」：不订阅（扫描停止），也不清空，表格停在最后一份
                !running -> emptyFlow()
                else -> source.readings.map { Input.Snapshot(it) }
            }
        }

    private fun reduce(input: Input): BleScanUiState {
        when (input) {
            is Input.Snapshot -> tracker.onSnapshot(input.value)
            Input.Reset -> tracker.reset()
            is Input.Controls -> applied = input.value
        }
        return tracker.state(present = true, controls = applied)
    }

    val state: StateFlow<BleScanUiState> = if (source == null) {
        controls.map { BleScanUiState(present = false, running = it.running) }
    } else {
        merge(controls.map { Input.Controls(it) }, scanInputs(source))
            .map(::reduce)
            .flowOn(Dispatchers.Default)
    }.stateInScreen(viewModelScope, BleScanUiState(present = source != null, sort = controls.value.sort))
}
