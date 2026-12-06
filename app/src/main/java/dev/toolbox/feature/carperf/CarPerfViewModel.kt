package dev.toolbox.feature.carperf

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.DisplayFrameClock
import dev.toolbox.core.source.FrameClock
import dev.toolbox.core.source.LIST_REFRESH_HZ
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorSource
import dev.toolbox.core.source.location.GnssLocation
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import dev.toolbox.ui.haptics.HapticKind
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update

/**
 * 车辆性能计页的状态（纯数据）。
 *
 * @property gnssPresent 本机有卫星定位。
 * @property accelPresent 本机有加速度计。
 */
internal data class CarPerfUiState(
    val gnssPresent: Boolean = true,
    val accelPresent: Boolean = true,
    val perf: PerfSnapshot = PerfSnapshot(),
) {
    /** 两样硬件都有才测得了。 */
    val available: Boolean get() = gnssPresent && accelPresent

    val mode: PerfMode get() = perf.mode
    val phase: PerfPhase get() = perf.phase

    /** 布置着：亮屏、整页不出触感、另外两个模式不能选。 */
    val armed: Boolean get() = available && perf.phase.armed

    /** 主按钮能不能点：布置着随时能停；否则要硬件和权限都到位。 */
    fun canToggle(permissionReady: Boolean): Boolean = armed || (available && permissionReady)

    /** 模式选项里哪几项不能选：布置着时除当前以外的。 */
    val disabledModes: Set<PerfMode>
        get() = if (armed) PerfMode.entries.filterTo(mutableSetOf()) { it != mode } else emptySet()

    /** 主读数区放什么。 */
    fun panelKind(permissionReady: Boolean): CarPerfPanelKind = when {
        !available -> CarPerfPanelKind.UNSUPPORTED
        !permissionReady -> CarPerfPanelKind.PROMPT
        else -> CarPerfPanelKind.READING
    }

    /** 结果上要不要挂「定位精度差」「精度未知」：只看当前模式这一次的结果。 */
    val resultQuality: FixQuality?
        get() = if (phase != PerfPhase.RESULT) {
            null
        } else {
            when (mode) {
                PerfMode.ACCEL -> perf.accel?.quality
                PerfMode.BRAKE -> perf.brake?.quality
                PerfMode.CORNER -> null
            }
        }
}

/** 主读数区放什么。 */
internal enum class CarPerfPanelKind { UNSUPPORTED, PROMPT, READING }

/**
 * 阶段变化时的触感：自动出了结果给「确认」，作废给「拒绝」。过弯是用户点停止出的结果，不振。
 * 刹车一两秒就停下时，判出刹车的那次定位已经停了，会从「可以刹车」直接到有结果。
 * 和整页安静同一帧解除，万一被压掉也只是少一下振动。
 */
internal fun outcomeHaptic(from: PerfPhase, to: PerfPhase): HapticKind? = when {
    to == PerfPhase.RESULT &&
        (from == PerfPhase.ACCEL_TIMING || from == PerfPhase.BRAKE_READY || from == PerfPhase.BRAKING) -> HapticKind.CONFIRM
    to == PerfPhase.VOID && from != PerfPhase.VOID -> HapticKind.REJECT
    else -> null
}

/** 一次定位里引擎要的几项。正式运行时来自 [GnssLocation]，测试里直接构造。 */
internal data class PerfFix(val nanos: Long, val speed: Double?, val accuracy: Double?, val bearing: Double?) {
    constructor(location: GnssLocation) : this(
        nanos = location.timestampNanos,
        speed = location.speedMetersPerSecond?.toDouble(),
        accuracy = location.speedAccuracyMetersPerSecond?.toDouble(),
        bearing = location.bearingDegrees?.toDouble(),
    )
}

/**
 * 车辆性能计。精确位置权限到位、页面展开完以后（[setActive]）订阅卫星定位和加速度计；
 * 所有事件汇成一条流，在 [worker] 上顺序喂进 [PerfEngine]（用 [lock] 包住），界面状态每秒最多刷新 10 次。
 * 另有每 100 ms 一次的时钟：计时、超时、定位断了没有新读数时也要走。结果只在页面上，离开就没了。
 *
 * @param fixes 卫星定位；本机没有卫星定位时为 null。
 * @param accelerometer 加速度计读数；本机没有时为 null。
 * @param clock 单调时钟（纳秒，和读数时间戳同一个基准）。
 * @param log 每次加速出结果时写一行「卫星速度晚多少」的线索，给真机上标定用。
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class CarPerfViewModel(
    private val fixes: Flow<PerfFix>?,
    private val accelerometer: Flow<SensorReading>?,
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val log: (String) -> Unit = { Log.i(TAG, it) },
    frames: FrameClock = DisplayFrameClock,
    worker: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    constructor(location: LocationSource, accelerometer: SensorSource?, gnssPresent: Boolean) : this(
        fixes = if (gnssPresent) location.gnssLocations.map(::PerfFix) else null,
        accelerometer = accelerometer?.readings,
    )

    private val lock = Any()
    private val engine = PerfEngine()

    /** 权限到位、页面展开完：可以订阅了。 */
    private val active = MutableStateFlow(false)

    /** 用户操作后加一，让状态重算。 */
    private val revision = MutableStateFlow(0)

    private val available = fixes != null && accelerometer != null

    private val events: Flow<Unit> = active.flatMapLatest { on ->
        val fixFlow = fixes
        val accFlow = accelerometer
        if (!on || fixFlow == null || accFlow == null) {
            flowOf(Unit)
        } else {
            flow {
                // 订阅时 replay 的定位可能是别的页面留下的旧值：这之前的丢掉
                feed { engine.activate(clock()) }
                emit(Unit)
                emitAll(
                    merge(
                        fixFlow.map { f -> feed { engine.onFix(f.nanos, f.speed, f.accuracy, f.bearing) } },
                        accFlow.map { r -> feed { engine.onAccel(r.timestampNanos, r.x, r.y, r.z) } },
                        flow {
                            while (true) {
                                delay(TICK_MILLIS)
                                emit(Unit)
                            }
                        }.map { feed { engine.tick(clock()) } },
                    ),
                )
            }
        }
    }
        .flowOn(worker)
        .perFrame(clock = frames, maxHz = LIST_REFRESH_HZ)

    val state: StateFlow<CarPerfUiState> =
        combine(events.onStart { emit(Unit) }, revision) { _, _ -> build() }
            .stateInScreen(viewModelScope, build())

    /**
     * 权限、定位开关到位且页面展开完时为 true。变成 false（收回权限、关了定位）时布置着的这一次作废，
     * 支架姿态也清掉。
     */
    fun setActive(value: Boolean) {
        val on = value && available
        if (on == active.value) return
        if (!on) act { engine.deactivate() }
        active.value = on
    }

    /** 退到后台、锁屏：定位和加速度计这时都关了，布置着的这一次作废。配置变化重建页面时不调用。 */
    fun onBackground() = act { engine.deactivate() }

    /**
     * 主按钮：开始 ↔ 停止。[shownArmed] 是点下去时页面上按钮的样子，只有它和引擎一致时才做事：
     * 引擎刚自动出了结果、按钮还没换回「开始」时点的不会马上又布置一次；按钮还没换成「停止」时连点的第二下
     * 也不会把刚布置的这一次停掉。
     */
    fun primary(shownArmed: Boolean) = act {
        val armed = engine.phase.armed
        when {
            armed && shownArmed -> engine.stop()
            !armed && !shownArmed -> engine.arm(clock())
        }
    }

    fun selectMode(mode: PerfMode) = act { engine.selectMode(mode) }

    /** 清空成绩。 */
    fun reset() = act { engine.reset() }

    private fun build(): CarPerfUiState = CarPerfUiState(
        gnssPresent = fixes != null,
        accelPresent = accelerometer != null,
        perf = synchronized(lock) { engine.snapshot(clock()) },
    )

    private fun feed(block: () -> Unit) {
        val lag = synchronized(lock) {
            block()
            engine.takeLagProbe()
        }
        if (lag != null) log(String.format(Locale.ROOT, "zero-speed time minus accelerometer start: %.3f s", lag))
    }

    private fun act(block: () -> Unit) {
        feed(block)
        revision.update { it + 1 }
    }

    private companion object {
        const val TAG = "CarPerf"
        const val TICK_MILLIS = 100L
    }
}
