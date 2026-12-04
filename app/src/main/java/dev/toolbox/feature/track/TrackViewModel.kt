package dev.toolbox.feature.track

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.location.LocationFix
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 轨迹测量的界面状态（纯数据）。
 *
 * @property locating 页面已经打开卫星定位（有权限、定位开关开着）。
 * @property fixAccuracyMeters 最近一次定位的精度；还没定位或者已经超过 [TrackModel.FIX_STALE_MILLIS] 没有新结果为 null。
 * @property hasFix 最近有定位结果（精度可能为空）。
 * @property distanceMeters 走过的距离；还没有点为 null。
 * @property shape 轨迹的平面形状、是否闭合、面积。
 */
internal data class TrackUiState(
    val recordState: RecordState = RecordState.IDLE,
    val autoStopped: Boolean = false,
    val locating: Boolean = false,
    val hasFix: Boolean = false,
    val fixAccuracyMeters: Float? = null,
    val pointCount: Int = 0,
    val distanceMeters: Double? = null,
    val elapsedMillis: Long = 0,
    val closedManually: Boolean = false,
    val shape: TrackShape = TrackShape.of(emptyList(), false),
    val lastDecision: FixDecision? = null,
    val exportHint: Boolean = false,
    val clearArmed: Boolean = false,
) {
    val recording: Boolean get() = recordState == RecordState.RECORDING
    val hasPoints: Boolean get() = pointCount > 0
}

/** 记录状态和最近一次定位 → 界面状态（纯函数，有单元测试）。 */
internal object TrackModel {
    /** 这么久没有新的定位结果就当作没有信号。 */
    const val FIX_STALE_MILLIS = 5_000L

    fun uiState(
        session: TrackSession,
        fix: TrackPoint?,
        locating: Boolean,
        now: Long,
        exportHint: Boolean = false,
        clearArmed: Boolean = false,
    ): TrackUiState {
        val fresh = fix != null && now - fix.timeMillis <= FIX_STALE_MILLIS
        return TrackUiState(
            recordState = session.state,
            autoStopped = session.autoStopped,
            locating = locating,
            hasFix = fresh,
            fixAccuracyMeters = if (fresh) fix.accuracyMeters else null,
            pointCount = session.points.size,
            distanceMeters = if (session.points.isEmpty()) null else session.distanceMeters,
            elapsedMillis = session.elapsedMillis(now),
            closedManually = session.closedManually,
            shape = TrackShape.of(session.points, session.closedManually),
            lastDecision = session.lastDecision,
            exportHint = exportHint,
            clearArmed = clearArmed,
        )
    }

    fun point(fix: LocationFix) = TrackPoint(GeoPoint(fix.latitude, fix.longitude), fix.accuracyMeters, fix.timestampNanos / 1_000_000)
}

/**
 * 轨迹测量。只在这一页开着、app 在前台时记录：卫星定位由数据源在退到后台时关掉，页面同时把记录停下
 * （[onBackground]），回来后由用户点「继续记录」。没有后台服务，离开这一页轨迹就丢了（这一版不保存）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class TrackViewModel(
    private val location: LocationSource,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : ViewModel() {
    private val active = MutableStateFlow(false)
    private val session = MutableStateFlow(TrackSession())
    private val exportHint = MutableStateFlow(false)
    private val clearArmed = MutableStateFlow(false)
    private var exportJob: Job? = null
    private var clearJob: Job? = null

    /** 精确位置权限和定位开关都到位、页面也展开完了才打开卫星定位。 */
    fun setActive(value: Boolean) {
        active.value = value
    }

    fun toggleRecording() = session.update { if (it.recording) it.stop(clock()) else it.start(clock()) }

    /** 退到后台、锁屏：停下记录（卫星定位这时也关了），回来由用户决定继续。 */
    fun onBackground() = session.update { it.stop(clock(), auto = true) }

    fun undo() = session.update { it.undo() }

    fun toggleClosed() = session.update { it.toggleClosed() }

    /** 清空要点两次：第一次按钮变成「再点一次清空」，3 秒内再点才清。 */
    fun clear() {
        clearJob?.cancel()
        if (clearArmed.value) {
            clearArmed.value = false
            session.value = TrackSession()
        } else {
            clearArmed.value = true
            clearJob = viewModelScope.launch {
                delay(CLEAR_CONFIRM_MILLIS)
                clearArmed.value = false
            }
        }
    }

    /** 导出 GPX 这一版不做：按钮文字换成「后续版本提供」约两秒。 */
    fun onExport() {
        exportJob?.cancel()
        exportHint.value = true
        exportJob = viewModelScope.launch {
            delay(EXPORT_HINT_MILLIS)
            exportHint.value = false
        }
    }

    /** 最近一次定位。每个结果先交给记录状态处理（记录中才会记点）。 */
    private val fixes: Flow<TrackPoint?> = active.flatMapLatest { on ->
        if (on) {
            location.gnssFixes
                .map { TrackModel.point(it) }
                .onEach { p -> session.update { it.onFix(p) } }
                .map<TrackPoint, TrackPoint?> { it }
                .onStart { emit(null) }
        } else {
            flowOf(null)
        }
    }

    /** 每秒一次：用时和「多久没有新定位」靠它刷新。 */
    private val ticks: Flow<Long> = flow {
        while (true) {
            emit(clock())
            delay(TICK_MILLIS)
        }
    }

    private data class Extras(val locating: Boolean, val exportHint: Boolean, val clearArmed: Boolean)

    val state: StateFlow<TrackUiState> =
        combine(
            session,
            fixes,
            ticks,
            combine(active, exportHint, clearArmed, ::Extras),
        ) { s, fix, _, extras ->
            TrackModel.uiState(s, fix, extras.locating, clock(), extras.exportHint, extras.clearArmed)
        }
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, TrackUiState())

    companion object {
        const val EXPORT_HINT_MILLIS = 2_000L
        const val CLEAR_CONFIRM_MILLIS = 3_000L
        private const val TICK_MILLIS = 1_000L
    }
}
