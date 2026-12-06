package dev.toolbox.feature.pdr

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.DisplayFrameClock
import dev.toolbox.core.source.FrameClock
import dev.toolbox.core.source.LIST_REFRESH_HZ
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorSource
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.steps.StepTracker
import dev.toolbox.feature.steps.StrideStore
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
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
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 室内步行轨迹页的状态（纯数据）。
 *
 * @property hasDetector 本机有步伐检测传感器（目录里用计步器代替这一项，这里按类型再查一次）。
 * @property hasGyro 本机有游戏旋转向量（陀螺模式能用）。
 * @property hasCompass 本机有旋转向量（指南针模式能用）。
 * @property failure 已经订阅，步伐检测或当前的方向传感器却注册不上：给「重试」。
 * @property distanceMeters 走过的距离；还没开始为 null。
 * @property fromStartMeters 最后一个点离起点多远；还没开始为 null。
 * @property floors 楼层变化；没有气压计或还没开始为 null。
 */
internal data class PdrUiState(
    val hasDetector: Boolean = true,
    val hasGyro: Boolean = true,
    val hasCompass: Boolean = true,
    val hasBarometer: Boolean = true,
    val failure: Boolean = false,
    val recordState: PdrState = PdrState.IDLE,
    val mode: HeadingMode = HeadingMode.GYRO,
    val autoStopped: Boolean = false,
    val limitReached: Boolean = false,
    val points: List<PdrPoint> = emptyList(),
    val steps: Int = 0,
    val distanceMeters: Double? = null,
    val fromStartMeters: Double? = null,
    val floors: Int? = null,
    val elapsedMillis: Long = 0,
    val strideCm: Int = StepTracker.DEFAULT_STRIDE_CM,
    val clearArmed: Boolean = false,
) {
    /** 步伐检测和至少一种方向都有才画得了。 */
    val available: Boolean get() = hasDetector && (hasGyro || hasCompass)
    val recording: Boolean get() = recordState == PdrState.RECORDING

    /** 走过至少一步：返回要二次确认。 */
    val hasTrack: Boolean get() = steps > 0

    /** 开始过就能清空：还没迈步时参照也已经锁住，要换参照只能先清空。 */
    val canClear: Boolean get() = recordState != PdrState.IDLE

    /** 地图上「当前楼层」：和它不同的线段画淡一些。 */
    val currentFloor: Int get() = floors ?: points.lastOrNull()?.floor ?: 0

    val canDecreaseStride: Boolean get() = strideCm > StepTracker.MIN_STRIDE_CM
    val canIncreaseStride: Boolean get() = strideCm < StepTracker.MAX_STRIDE_CM

    /** 主按钮能不能点：记录中随时能停；否则要权限、硬件都到位，没出错，也没到上限。 */
    fun canToggle(permissionReady: Boolean): Boolean =
        recording || (permissionReady && available && !failure && !limitReached)

    /**
     * 主读数区放什么：没权限又没走过时给权限提示；出错且不在记录中给「重试」；其余画轨迹。
     * 已经走过的轨迹在权限收回以后照样显示；记录中出错也不盖掉正在画的轨迹。
     */
    fun panelKind(permissionReady: Boolean): PdrPanelKind = when {
        !permissionReady && !hasTrack -> PdrPanelKind.PROMPT
        failure && !recording -> PdrPanelKind.FAILURE
        else -> PdrPanelKind.TRACK
    }

    /** 轨迹上方的状态标签。停下时到上限优先于退后台自动停。 */
    val status: PdrStatus
        get() = when (recordState) {
            PdrState.RECORDING -> if (hasTrack) PdrStatus.RECORDING else PdrStatus.WAITING
            PdrState.STOPPED -> when {
                limitReached -> PdrStatus.LIMIT
                autoStopped -> PdrStatus.AUTO_STOPPED
                else -> PdrStatus.STOPPED
            }
            PdrState.IDLE -> PdrStatus.IDLE
        }

    /** 方向参照的哪几项不能选：本机缺的；开始记录以后另一项（换参照轨迹会折一下，要先清空）。 */
    val disabledModes: Set<HeadingMode>
        get() = buildSet {
            if (!hasGyro) add(HeadingMode.GYRO)
            if (!hasCompass) add(HeadingMode.COMPASS)
            if (recordState != PdrState.IDLE) HeadingMode.entries.filterTo(this) { it != mode }
        }
}

/** 主读数区放什么。 */
internal enum class PdrPanelKind { PROMPT, FAILURE, TRACK }

/** 轨迹上方的状态标签。 */
internal enum class PdrStatus { IDLE, WAITING, RECORDING, LIMIT, AUTO_STOPPED, STOPPED }

/** 记录状态 → 界面状态（纯函数，有单元测试）。 */
internal object PdrModel {
    fun uiState(
        session: PdrSession,
        floors: Int?,
        nowNanos: Long,
        strideCm: Int,
        hasDetector: Boolean = true,
        hasGyro: Boolean = true,
        hasCompass: Boolean = true,
        hasBarometer: Boolean = true,
        failure: Boolean = false,
        clearArmed: Boolean = false,
    ): PdrUiState {
        val started = session.state != PdrState.IDLE
        val last = session.points.lastOrNull()
        return PdrUiState(
            hasDetector = hasDetector,
            hasGyro = hasGyro,
            hasCompass = hasCompass,
            hasBarometer = hasBarometer,
            failure = failure,
            recordState = session.state,
            mode = session.mode,
            autoStopped = session.autoStopped,
            limitReached = session.limitReached,
            points = session.points,
            steps = session.steps,
            distanceMeters = if (started) session.distanceMeters else null,
            fromStartMeters = if (started && last != null) hypot(last.east, last.north) else null,
            floors = if (hasBarometer && started) floors else null,
            elapsedMillis = session.elapsedMillis(nowNanos),
            strideCm = strideCm,
            clearArmed = clearArmed,
        )
    }
}

/** 一路传感器：读数和注册状态。正式运行时来自 [SensorSource]，测试里换成可控的流。 */
internal class PdrInput(val readings: Flow<SensorReading>, val status: Flow<SensorStatus>) {
    constructor(source: SensorSource) : this(source.readings, source.status)
}

/**
 * 室内步行轨迹。权限到位、页面展开完以后订阅步伐检测、当前参照的方向传感器和气压计（方向要在第一步之前就有）；
 * 只在点了「开始」以后记步子。所有事件汇成一条流，在 [worker] 上顺序喂进 [PdrEngine]（用 [lock] 包住），
 * 界面状态每秒最多刷新 10 次。方向读数不单独触发刷新，步子、楼层变化和每秒一次的时钟才触发。
 *
 * 退到后台时由页面调 [onBackground] 停下；没有后台服务，轨迹不保存，离开这一页就没了。
 *
 * @param gyroHeading 游戏旋转向量；本机没有为 null。
 * @param compassHeading 旋转向量；本机没有为 null。
 * @param clock 单调时钟（纳秒，和传感器时间戳同一个基准）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PdrViewModel(
    private val detector: PdrInput?,
    private val gyroHeading: PdrInput?,
    private val compassHeading: PdrInput?,
    private val pressure: PdrInput?,
    private val strideStore: StrideStore,
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos,
    frames: FrameClock = DisplayFrameClock,
    worker: CoroutineDispatcher = Dispatchers.Default,
    io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val lock = Any()
    private val engine = PdrEngine(
        hasBarometer = pressure != null,
        initialMode = if (gyroHeading != null) HeadingMode.GYRO else HeadingMode.COMPASS,
    )

    /** 权限到位、页面展开完：可以订阅了。 */
    private val active = MutableStateFlow(false)

    /** 「重试」时加一：先退订再重新订阅。 */
    private val attempt = MutableStateFlow(0)

    /** 当前的方向参照，决定订阅哪一路方向。 */
    private val mode = MutableStateFlow(engine.session.mode)

    /** 用户操作后加一，让状态重算。 */
    private val revision = MutableStateFlow(0)

    private val clearArmed = MutableStateFlow(false)

    // 只在主线程读写
    private var clearJob: Job? = null

    init {
        viewModelScope.launch(io) {
            strideStore.load()?.let { saved ->
                synchronized(lock) { engine.strideCm = saved }
                revision.update { it + 1 }
            }
        }
    }

    private fun headingInput(m: HeadingMode): PdrInput? = when (m) {
        HeadingMode.GYRO -> gyroHeading
        HeadingMode.COMPASS -> compassHeading
    }

    private val events: Flow<Unit> = combine(active, attempt, mode) { on, _, m -> if (on) m else null }
        .flatMapLatest { m ->
            val steps = detector
            if (m == null || steps == null) {
                flowOf(Unit)
            } else {
                merge(
                    steps.readings.mapNotNull { r -> if (feed { engine.onStep(r.timestampNanos) }) Unit else null },
                    headingInput(m)?.readings?.mapNotNull<SensorReading, Unit> { r ->
                        feed { engine.onHeading(m, r.timestampNanos, r.values) }
                        null
                    } ?: emptyFlow(),
                    pressure?.readings?.mapNotNull { r -> if (feed { engine.onPressure(r.timestampNanos, r.x) }) Unit else null }
                        ?: emptyFlow(),
                    // 用时要走
                    flow {
                        while (true) {
                            delay(TICK_MILLIS)
                            emit(Unit)
                        }
                    },
                )
            }
        }
        .flowOn(worker)
        .perFrame(clock = frames, maxHz = LIST_REFRESH_HZ)

    /** 订阅以后步伐检测或当前的方向传感器注册不上。 */
    private val failure: Flow<Boolean> = combine(active, mode) { on, m -> if (on) m else null }.flatMapLatest { m ->
        val steps = detector
        val heading = m?.let(::headingInput)
        if (m == null || steps == null || heading == null) {
            flowOf(false)
        } else {
            combine(steps.status, heading.status) { a, b -> a is SensorStatus.Unavailable || b is SensorStatus.Unavailable }
        }
    }

    val state: StateFlow<PdrUiState> =
        combine(events.onStart { emit(Unit) }, revision, failure.onStart { emit(false) }, clearArmed) { _, _, failed, armed ->
            build(failed, armed)
        }.stateInScreen(viewModelScope, build(failed = false, armed = false))

    fun setActive(value: Boolean) {
        active.value = value
    }

    /** 主按钮：开始 / 停止 / 继续。 */
    fun toggle() = act { engine.toggle(clock()) }

    /** 退到后台、锁屏：停下（传感器这时也关了），回来由用户决定继续。 */
    fun onBackground() = act { engine.stop(clock(), auto = true) }

    /** 重新注册传感器（注册失败时）。 */
    fun retry() {
        attempt.update { it + 1 }
    }

    /** 换方向参照（只在待机时有效）。 */
    fun selectMode(m: HeadingMode) {
        if (headingInput(m) == null) return
        act { engine.setMode(m) }
        mode.value = synchronized(lock) { engine.session.mode }
    }

    fun changeStride(deltaCm: Int) {
        val next = synchronized(lock) {
            val before = engine.strideCm
            engine.strideCm = before + deltaCm
            engine.strideCm.takeIf { it != before }
        } ?: return
        strideStore.save(next)
        revision.update { it + 1 }
    }

    /** 清空要点两次：第一次按钮变成「再点一次清空」，3 秒内再点才清。 */
    fun clear() {
        clearJob?.cancel()
        if (clearArmed.value) {
            clearArmed.value = false
            act { engine.clear() }
        } else {
            clearArmed.value = true
            clearJob = viewModelScope.launch {
                delay(CLEAR_CONFIRM_MILLIS)
                clearArmed.value = false
            }
        }
    }

    private fun build(failed: Boolean, armed: Boolean): PdrUiState = synchronized(lock) {
        PdrModel.uiState(
            session = engine.session,
            floors = engine.floors,
            nowNanos = clock(),
            strideCm = engine.strideCm,
            hasDetector = detector != null,
            hasGyro = gyroHeading != null,
            hasCompass = compassHeading != null,
            hasBarometer = pressure != null,
            failure = failed,
            clearArmed = armed,
        )
    }

    private fun <T> feed(block: () -> T): T = synchronized(lock) { block() }

    private fun act(block: () -> Unit) {
        synchronized(lock) { block() }
        revision.update { it + 1 }
    }

    companion object {
        const val CLEAR_CONFIRM_MILLIS = 3_000L
        private const val TICK_MILLIS = 1_000L
    }
}
