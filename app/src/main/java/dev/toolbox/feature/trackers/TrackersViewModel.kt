package dev.toolbox.feature.trackers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.blefinder.freshSnapshot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update

/**
 * 跟踪器雷达。
 *
 * 「附近设备」权限到位（页面调 [setActive]）且没有按「停止扫描」时订阅蓝牙扫描数据源的每秒快照（[readings]），
 * 不另开扫描；按下停止就退订（扫描随即停止），表停在那一刻。离开页面、退到后台时扫描随数据源停止。
 * 不进后台、不用位置、不存记录：记账（[TrackerLog]）只在这个 ViewModel 里。
 *
 * 快照和页面操作合并成一条流按顺序交给 [TrackerLog]，不会被两个线程同时改。
 *
 * @param readings 蓝牙扫描的快照流；本机没有低功耗蓝牙为 null。
 * @param nowNanos 和快照时间戳同一基准的时钟，用来丢掉订阅时重放的旧快照。
 * @param compute 逐份快照的计算放在哪个调度器上（测试里换成测试调度器）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TrackersViewModel(
    private val readings: Flow<BleScanSnapshot>?,
    private val nowNanos: () -> Long,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val active = MutableStateFlow(false)
    private val running = MutableStateFlow(true)
    private val log = TrackerLog()

    /** 上一次交给 [log] 的开关，用来看出「刚停下」。只在合并后的那条流里读写。 */
    private var applied = true

    /** 权限（Android 11 及以下还有定位开关）到位后由页面置 true。 */
    fun setActive(value: Boolean) {
        active.value = value
    }

    fun toggleRunning() = running.update { !it }

    private sealed interface Input {
        data class Running(val value: Boolean) : Input
        data class Snapshot(val value: BleScanSnapshot) : Input
        data object Reset : Input
    }

    private fun scanInputs(source: Flow<BleScanSnapshot>): Flow<Input> =
        combine(active, running, ::Pair).flatMapLatest { (on, run) ->
            when {
                !on -> flowOf<Input>(Input.Reset)
                // 停下：不订阅（扫描停止），也不清空，表停在最后一份
                !run -> emptyFlow()
                else -> flow<Input> {
                    // 数据源会先重放上一份快照，太旧的（别的页面很久以前留下的）不要
                    val since = nowNanos()
                    source.filter { freshSnapshot(it.timestampNanos, since) }.collect { emit(Input.Snapshot(it)) }
                }
            }
        }

    private fun reduce(input: Input): TrackersUiState {
        when (input) {
            is Input.Snapshot -> log.onSnapshot(input.value)
            Input.Reset -> log.reset()
            is Input.Running -> {
                if (applied && !input.value) log.onPaused()
                applied = input.value
            }
        }
        return log.state(present = true, running = applied)
    }

    val state: StateFlow<TrackersUiState> = if (readings == null) {
        running.map { TrackersUiState(present = false, running = it) }
    } else {
        merge(running.map { Input.Running(it) }, scanInputs(readings))
            .map(::reduce)
            .flowOn(compute)
    }.stateInScreen(viewModelScope, TrackersUiState(present = readings != null))
}
