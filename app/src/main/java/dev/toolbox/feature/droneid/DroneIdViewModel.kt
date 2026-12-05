package dev.toolbox.feature.droneid

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.bluetooth.BleServiceScan
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update

/**
 * 无人机识别。
 *
 * 「附近设备」权限到位（页面调 [setActive]）且没有按「停止接收」时收集 [adverts]（一个只收 Remote ID 的过滤扫描），
 * 按下停止就退订（扫描随即停止），卡片停在那一刻。离开页面、退到后台时扫描随数据源停止。不存任何记录。
 *
 * 广播、扫描状态、每秒的 tick、开关合成一条流按顺序交给 [DroneIdReducer]：广播只记进表，界面每秒最多刷一次。
 *
 * @param adverts Remote ID 广播流；本机没有低功耗蓝牙为 null。
 * @param nowNanos 和广播时间戳同一基准（elapsedRealtime）的时钟。
 * @param compute 逐条解码放在哪个调度器上（测试里换成测试调度器）。
 * @param tickMillis 界面刷新的间隔。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DroneIdViewModel(
    private val adverts: Flow<BleServiceScan>?,
    private val nowNanos: () -> Long,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    private val tickMillis: Long = TICK_MILLIS,
) : ViewModel() {

    private val active = MutableStateFlow(false)
    private val running = MutableStateFlow(true)
    private val reducer = DroneIdReducer()

    /** 权限（Android 11 及以下还有定位开关）到位后由页面置 true。 */
    fun setActive(value: Boolean) {
        active.value = value
    }

    fun toggleRunning() = running.update { !it }

    private fun ticks(): Flow<DroneInput> = flow {
        while (true) {
            emit(DroneInput.Tick(nowNanos()))
            delay(tickMillis)
        }
    }

    private fun scanInputs(source: Flow<BleServiceScan>): Flow<DroneInput> =
        combine(active, running, ::Pair).flatMapLatest { (on, run) ->
            when {
                !on -> flowOf<DroneInput>(DroneInput.Reset)
                // 停下：不订阅（扫描停止），也不清空，卡片停在最后一刻
                !run -> emptyFlow<DroneInput>()
                else -> merge(source.map<BleServiceScan, DroneInput> { DroneInput.Scan(it) }, ticks())
            }
        }

    val state: StateFlow<DroneIdUiState> = if (adverts == null) {
        running.map { DroneIdUiState(present = false, running = it) }
    } else {
        merge(running.map<Boolean, DroneInput> { DroneInput.Running(it) }, scanInputs(adverts))
            .mapNotNull(reducer::reduce)
            .flowOn(compute)
    }.stateInScreen(viewModelScope, DroneIdUiState(present = adverts != null))

    private companion object {
        const val TICK_MILLIS = 1_000L
    }
}
