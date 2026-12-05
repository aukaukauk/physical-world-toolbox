package dev.toolbox.feature.jumprope

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.SCREEN_STOP_TIMEOUT_MILLIS
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.historySnapshots
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update

/**
 * 跳绳计数。只在「计数中」按 100 Hz 订阅加速度计，每条读数喂给 [JumpCounter]（Default 线程），
 * 得到滤波后的合加速度和一份计数结果，一起发进一条共享的流。两个下游：计数结果存进 [JumpRopeSession]
 * （停止后界面继续显示最后一份），合加速度给曲线。结果只留在 ViewModel 里，离开页面即清。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class JumpRopeViewModel(
    sources: DataSources,
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos,
) : ViewModel() {
    private val source = sources.sensor(DataSourceId.ACCELEROMETER)

    private val session = MutableStateFlow(JumpRopeSession())

    /** 「重试」时加一：先注销再重新注册。 */
    private val attempt = MutableStateFlow(0)

    private val sensitivityState = MutableStateFlow(Sensitivity.MEDIUM)

    /** 主线程写、读数线程每条读一次。 */
    @Volatile
    private var sensitivity = Sensitivity.MEDIUM

    /**
     * 这一段的计数器。停止 / 继续不换；只在没在计数（没有读数协程）时由「清零」换新的，
     * 每次开始订阅时读一次。
     */
    @Volatile
    private var counter = JumpCounter { sensitivity }

    /** 一条读数处理完的结果：滤波后的合加速度（一维读数）和到这一条为止的计数。 */
    private class JumpFrame(val epoch: Int, val reading: SensorReading, val snapshot: JumpSnapshot)

    private val counting: Flow<Boolean> = session.map { it.counting }.distinctUntilChanged()

    // 不重放：计数结果另存在 session 里，曲线一开始就是空的；重放旧的一条会在清零后把旧数写回去
    private val frames: SharedFlow<JumpFrame> = combine(counting, attempt) { on, _ -> on }
        .flatMapLatest { on ->
            val s = source
            if (!on || s == null) {
                emptyFlow()
            } else {
                flow {
                    // 数据流会先补发最近一条，可能是别的页面留下的旧读数
                    val since = clock()
                    val c = counter
                    val epoch = session.value.epoch
                    s.readings(PERIOD_MICROS).collect { r ->
                        if (r.timestampNanos < since) return@collect
                        val g = c.add(r.timestampNanos, r.x, r.y, r.z)
                        val reading = SensorReading(floatArrayOf(g), r.timestampNanos, r.accuracy, r.sampleRateHz)
                        emit(JumpFrame(epoch, reading, c.snapshot(r.timestampNanos)))
                    }
                }
            }
        }
        .flowOn(Dispatchers.Default)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 0)

    /** 把计数结果记进 session；只在开始时发一次，让界面状态那一路一直收着读数。 */
    private val tracking: Flow<Unit> = frames
        .map { it.epoch to it.snapshot }
        .distinctUntilChanged()
        .onEach { (epoch, snap) -> session.update { it.onSnapshot(epoch, snap) } }
        .map { }
        .onStart { emit(Unit) }
        .distinctUntilChanged()

    private val status: Flow<SensorStatus> = source?.status ?: flowOf(SensorStatus.Idle)

    val state: StateFlow<JumpRopeUiState> = combine(session, status, sensitivityState, tracking) { s, st, sens, _ ->
        JumpRopeUiState(
            available = source != null,
            counting = s.counting,
            snapshot = s.snapshot,
            failure = s.counting && st is SensorStatus.Unavailable,
            sensitivity = sens,
        )
    }.stateInScreen(viewModelScope, JumpRopeUiState(available = source != null))

    /** 最近 10 秒滤波后的合加速度（g）。清零时换一份空的。 */
    val history: StateFlow<HistorySnapshot> = session
        .map { it.epoch }
        .distinctUntilChanged()
        .flatMapLatest { epoch -> frames.filter { it.epoch == epoch }.map { it.reading }.historySnapshots(axes = 1) }
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, HistorySnapshot.empty(1))

    /** 主按钮：开始 / 继续 ↔ 停止。 */
    fun toggle() {
        if (source == null) return
        session.update { it.toggle() }
    }

    /** 停止（离开页面、退到后台时也调用）。数留着。 */
    fun stop() = session.update { it.stop() }

    /** 清零：只在没在计数时可用，这时没有读数协程在碰计数器。 */
    fun clear() {
        if (!session.value.canClear) return
        counter = JumpCounter { sensitivity }
        session.update { it.clear() }
    }

    fun selectSensitivity(index: Int) {
        val s = Sensitivity.entries.getOrNull(index) ?: return
        sensitivity = s
        sensitivityState.value = s
    }

    fun retry() = attempt.update { it + 1 }

    private companion object {
        /** 100 Hz：落地峰宽一两百毫秒，够分辨（未实测）。别的页面要得更快时会收到更密的读数，计数器按真实时间戳算。 */
        const val PERIOD_MICROS = 10_000
    }
}
