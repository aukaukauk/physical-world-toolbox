package dev.toolbox.feature.datasource.radio

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.StopCause
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.BluetoothScanSource
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.datasource.toolChips
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart

/**
 * 蓝牙数据源页。权限到位（页面调 [setActive]）才订阅，订阅期间数据源做低延迟 BLE 扫描；
 * 页面不收集（离开一秒后）或 app 退到后台时扫描停止。数据源每秒一份快照，表格也就每秒换一次。
 *
 * 录制：每份快照一行摘要（[BluetoothRecording]）。时间戳用快照自带的 `elapsedRealtimeNanos`，录制器的时钟也用它。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BluetoothDetailViewModel(
    private val source: BluetoothScanSource?,
    catalog: ToolCatalog,
    hardware: HardwareInventory,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel(), RecordingPage {

    /** 还没有扫描结果时也知道蓝牙关没关：关着时第一帧就是说明，不先摆出表格再换掉。 */
    private fun offNow(): BleScanState? = BleScanState.BLUETOOTH_OFF.takeIf { source?.offNow() == true }

    private val base = BluetoothDetailUiState(
        present = source != null,
        scan = offNow(),
        tool = toolChips(listOf(catalog[ToolId.BLE_SCAN])) { hardware.supports(it) }.first(),
    )

    /** 权限到位后由页面置 true。 */
    private val active = MutableStateFlow(false)

    override val recorder = Recorder(
        store = records,
        scope = viewModelScope,
        finishScope = appScope,
        clock = SystemClock::elapsedRealtimeNanos,
    )

    private val row = DoubleArray(BluetoothRecording.COLUMNS.size)

    /** 录制中权限被收回（页面置 false）：扫描停了，停止并保存已经录下的。 */
    fun setActive(value: Boolean) {
        if (!value && active.value) recorder.stop(StopCause.SOURCE_LOST)
        active.value = value
    }

    /**
     * 录制按钮：没在录就开始（扫描状态要能扫，见 [BluetoothRecording.canStart]），在录就停止并保存。
     * [title] 是页面标题，拼进记录的默认标题。
     */
    fun toggleRecording(title: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
            return
        }
        if (!active.value || !BluetoothRecording.canStart(state.value.scan)) return
        recorder.start(tool = null, toolName = title, columns = BluetoothRecording.COLUMNS, sourceKey = BluetoothRecording.SOURCE_KEY)
    }

    fun dismissRecording() = recorder.dismiss()

    override val pipeline: Flow<*> get() = state

    override fun onCleared() = recorder.close()

    /** 每份快照都经过这里（在合并成界面状态之前）：录一行，或者因为权限、定位没了停止录制。 */
    private fun record(snapshot: BleScanSnapshot) {
        // 建文件期间还不能追加，但必须接住中断。录制器会在文件就绪时按这个原因收尾。
        if (BluetoothRecording.stopsRecording(snapshot.state)) {
            recorder.stop(StopCause.SOURCE_LOST)
            return
        }
        if (!recorder.isRecording) return
        BluetoothRecording.fill(snapshot, row)
        recorder.append(row, snapshot.timestampNanos)
    }

    val state: StateFlow<BluetoothDetailUiState> = if (source == null) {
        flowOf(base)
    } else {
        active.flatMapLatest { on ->
            if (!on) flowOf(null) else source.readings.onEach { record(it) }.onStart<BleScanSnapshot?> { emit(null) }
        }.map { s -> if (s == null) base.copy(scan = offNow()) else bluetoothDetailState(base, s) }
    }
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, base)
}
