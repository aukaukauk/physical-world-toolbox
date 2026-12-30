package dev.toolbox.feature.steps

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.stateInScreen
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 计步页的状态。
 *
 * @property available 本机有计步器（目录要求有，正常进不来没有的情况；这里兜底）。
 * @property hasDetector 本机还有步伐检测（步频更及时）。
 * @property failure 权限到位、已经订阅，计步器却注册不上（或还没拿到权限的旧状态）：给「重试」。
 */
data class PedometerUiState(
    val available: Boolean = true,
    val hasDetector: Boolean = false,
    val snapshot: StepSnapshot = StepSnapshot(),
    val strideCm: Int = StepTracker.DEFAULT_STRIDE_CM,
    val failure: Boolean = false,
) {
    val canDecreaseStride: Boolean get() = strideCm > StepTracker.MIN_STRIDE_CM
    val canIncreaseStride: Boolean get() = strideCm < StepTracker.MAX_STRIDE_CM
}

/**
 * @param detectorKey 步伐检测传感器的键（数据源目录里没有它的 [DataSourceId]，按清单里的类型找）；本机没有为 null。
 * @param clock 单调时钟（纳秒），测试里换掉。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PedometerViewModel(
    sources: DataSources,
    detectorKey: SourceKey?,
    private val strideStore: StrideStore,
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos,
) : ViewModel() {

    private val counter = sources.sensor(DataSourceId.STEP_COUNTER)
    private val detector = detectorKey?.let(sources::sensor)

    private val lock = Any()
    private val tracker = StepTracker()

    /** 权限到位、页面展开完：可以订阅了。 */
    private val active = MutableStateFlow(false)

    /** 「重试」时加一：先注销再重新注册。 */
    private val attempt = MutableStateFlow(0)

    /** 用户操作（清零、开始 / 停止记录）后加一，让状态重算。 */
    private val revision = MutableStateFlow(0)

    private val stride = MutableStateFlow(StepTracker.DEFAULT_STRIDE_CM)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            strideStore.load()?.let { saved -> stride.value = saved.coerceIn(StepTracker.MIN_STRIDE_CM, StepTracker.MAX_STRIDE_CM) }
        }
    }

    /**
     * 订阅计步器和步伐检测（权限到位以后才订阅：没有权限时数据源不注册），外加每秒一次的时钟（用时、步频要走）。
     * 每次（重新）开始订阅先告诉会话「重新开始接收」：从后台回来时，计步器报的新总数里含期间走的步数。
     */
    private val ticks: Flow<Unit> = combine(active, attempt) { a, _ -> a }.flatMapLatest { ready ->
        val c = counter
        if (!ready || c == null) {
            flowOf(Unit)
        } else {
            merge(
                c.readings.map { r -> synchronized(lock) { tracker.onCounter(r.values[0], clock()) } },
                detector?.readings?.map { r -> synchronized(lock) { tracker.onDetector(r.timestampNanos) } } ?: emptyFlow(),
                flow {
                    while (true) {
                        emit(Unit)
                        delay(TICK_MILLIS)
                    }
                },
            ).onStart { synchronized(lock) { tracker.activate(clock()) } }
        }
    }

    private val counterStatus: Flow<SensorStatus?> = counter?.status ?: flowOf(null)

    val state: StateFlow<PedometerUiState> =
        combine(ticks.onStart { emit(Unit) }, revision, stride, active, counterStatus) { _, _, s, a, status ->
            val snap = synchronized(lock) { tracker.snapshot(clock()) }
            PedometerUiState(
                available = counter != null,
                hasDetector = detector != null,
                snapshot = snap,
                strideCm = s,
                failure = a && status is SensorStatus.Unavailable && !snap.hasReading,
            )
        }.stateInScreen(viewModelScope, PedometerUiState(available = counter != null, hasDetector = detector != null))

    fun setActive(ready: Boolean) {
        active.value = ready
    }

    /** 重新注册计步器（注册失败或拿到权限前的旧状态时）。 */
    fun retry() {
        attempt.update { it + 1 }
    }

    /** 清零：从现在重新数，柱状图清空，步行记录作废。 */
    fun reset() {
        synchronized(lock) { tracker.reset(clock()) }
        revision.update { it + 1 }
    }

    /** 记录一次步行 / 停止记录。 */
    fun toggleWalk() {
        synchronized(lock) {
            val now = clock()
            if (tracker.snapshot(now).mode == StepMode.WALKING) tracker.stopWalk(now) else tracker.startWalk(now)
        }
        revision.update { it + 1 }
    }

    fun changeStride(deltaCm: Int) {
        val next = (stride.value + deltaCm).coerceIn(StepTracker.MIN_STRIDE_CM, StepTracker.MAX_STRIDE_CM)
        if (next == stride.value) return
        stride.value = next
        strideStore.save(next)
    }

    private companion object {
        const val TICK_MILLIS = 1_000L
    }
}
