package dev.toolbox.feature.elevator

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
import dev.toolbox.ui.haptics.HapticKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update

/**
 * 电梯测速页的状态（纯数据）。
 *
 * @property available 本机有加速度计（目录要求有，正常进不来没有的情况；这里兜底）。
 * @property hasBarometer 本机有气压计：「走了几米」能用气压高度差修正。
 */
data class ElevatorUiState(
    val available: Boolean = true,
    val hasBarometer: Boolean = true,
    val ride: ElevatorSnapshot = ElevatorSnapshot(),
) {
    val phase: ElevatorPhase get() = ride.phase

    /** 传感器开着、不用碰屏幕的阶段：亮屏、整页不出触感。 */
    val measuring: Boolean get() = available && ride.running

    val canDecreaseFloor: Boolean get() = ride.floorTenths > ElevatorMath.FLOOR_MIN_TENTHS
    val canIncreaseFloor: Boolean get() = ride.floorTenths < ElevatorMath.FLOOR_MAX_TENTHS
}

/**
 * 阶段变化时的触感：运行中自动出了结果给「确认」（人在电梯里不一定盯着屏幕）。手动结束也是从运行到结果，同样给。
 * 被否决回到等启动、取消、打断都不出。
 */
fun resultHaptic(from: ElevatorPhase, to: ElevatorPhase): HapticKind? =
    if (from == ElevatorPhase.MOVING && to == ElevatorPhase.RESULT) HapticKind.CONFIRM else null

/** 一路传感器：读数和注册状态。正式运行时来自 [SensorSource]，测试里换成可控的流。 */
internal class ElevatorInput(val readings: Flow<SensorReading>, val status: Flow<SensorStatus>) {
    constructor(source: SensorSource) : this(source.readings, source.status)
}

/**
 * 电梯测速。无权限：点「开始」以后才订阅加速度计、重力、气压计，待机、出结果以后退订。
 * 所有传感器事件汇成一条流，在 Default 上顺序喂进 [ElevatorEngine]（引擎不线程安全，用 [lock] 包住）；界面状态每秒最多刷新 10 次。
 * 结果只在页面上，离开就没了。
 *
 * @param clock 单调时钟（纳秒，和传感器时间戳同一个基准）。
 * @param frames 界面刷新等帧的办法。
 * @param worker 喂引擎的线程。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ElevatorViewModel internal constructor(
    private val accelerometer: ElevatorInput?,
    private val gravity: ElevatorInput?,
    private val pressure: ElevatorInput?,
    private val clock: () -> Long,
    frames: FrameClock = DisplayFrameClock,
    worker: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    constructor(accelerometer: SensorSource?, gravity: SensorSource?, pressure: SensorSource?) : this(
        accelerometer = accelerometer?.let(::ElevatorInput),
        gravity = gravity?.let(::ElevatorInput),
        pressure = pressure?.let(::ElevatorInput),
        clock = SystemClock::elapsedRealtimeNanos,
    )

    private val lock = Any()
    private val engine = ElevatorEngine(hasGravity = gravity != null)

    /** 传感器要开着（引擎在校准、等启动、运行）。 */
    private val running = MutableStateFlow(false)

    /** 「重试」时加一：先退订再重新订阅。 */
    private val attempt = MutableStateFlow(0)

    /** 用户操作后加一，让状态重算。 */
    private val revision = MutableStateFlow(0)

    private val traceState = MutableStateFlow(ElevatorTrace.EMPTY)

    /** 曲线快照：等启动、运行中约每秒一份，出结果时一份修正后的整段，待机时为空。 */
    val trace: StateFlow<ElevatorTrace> = traceState.asStateFlow()

    private val events: Flow<Unit> = combine(running, attempt) { on, _ -> on }.flatMapLatest { on ->
        val acc = accelerometer
        if (!on || acc == null) {
            flowOf(Unit)
        } else {
            merge(
                acc.readings.map { r -> feed { engine.onAccel(r.timestampNanos, r.x, r.y, r.z) } },
                gravity?.readings?.map { r -> feed { engine.onGravity(r.timestampNanos, r.x, r.y, r.z) } } ?: emptyFlow(),
                pressure?.readings?.map { r -> feed { engine.onPressure(r.timestampNanos, r.x) } } ?: emptyFlow(),
                // 订阅以后系统才报告注册失败：当前值是上一次订阅留下的，跳过
                acc.status.drop(1).filter { it is SensorStatus.Unavailable }.map { feed { engine.fail() } },
                // 一直没有读数（或断了）时靠它发现
                flow {
                    while (true) {
                        delay(TICK_MILLIS)
                        emit(Unit)
                    }
                }.map { feed { engine.tick(clock()) } },
            )
        }
    }
        .flowOn(worker)
        .perFrame(clock = frames, maxHz = LIST_REFRESH_HZ)

    val state: StateFlow<ElevatorUiState> =
        combine(events.onStart { emit(Unit) }, revision) { _, _ -> build() }
            .stateInScreen(viewModelScope, build())

    /** 主按钮：开始 / 再测一次 / 取消 / 手动结束。[shown] 是点下去时页面上显示的阶段（见 [ElevatorEngine.primary]）。 */
    fun primary(shown: ElevatorPhase) = act { engine.primary(clock(), shown) }

    /** 出错后重试：重新订阅、重新开始。 */
    fun retry() {
        act { engine.retry(clock()) }
        attempt.update { it + 1 }
    }

    /** 层高加减一格（0.1 m）。 */
    fun stepFloor(delta: Int) = act { engine.stepFloor(delta) }

    /**
     * 页面不在前台了（退到后台、锁屏、被别的页面盖住）：传感器已经注销，没测完的这一次作废。配置变化重建页面时不调用。
     */
    fun onPageHidden() = act { engine.hide() }

    private fun build(): ElevatorUiState = ElevatorUiState(
        available = accelerometer != null,
        hasBarometer = pressure != null,
        ride = synchronized(lock) { engine.snapshot() },
    )

    /**
     * 在锁里喂一条事件，之后取曲线、看传感器还要不要开着。
     * [running] 也在锁里写：在锁外写的话，自动结束的这一条和主线程上的「再测一次」交错时，
     * 后写的「关」会盖掉先写的「开」，引擎在校准却没有读数也没有时钟。
     */
    private fun feed(block: () -> Unit) {
        val trace = synchronized(lock) {
            block()
            if (!engine.isRunning) running.value = false
            engine.takeTrace()
        }
        if (trace != null) traceState.value = trace
    }

    private fun act(block: () -> Unit) {
        val trace = synchronized(lock) {
            block()
            running.value = engine.isRunning && accelerometer != null
            engine.takeTrace()
        }
        if (trace != null) traceState.value = trace
        revision.update { it + 1 }
    }

    private companion object {
        const val TICK_MILLIS = 500L
    }
}
