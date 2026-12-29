package dev.toolbox.feature.dualfreq

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.DisplayFrameClock
import dev.toolbox.core.source.FrameClock
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssObservation
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.gnss.GnssSnapshot
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/** 两个页签。 */
enum class DualFreqTab { IONO, SHIFT }

/**
 * 位移页签的状态。
 *
 * @property secondsLeft 当前这一步还剩几秒（倒计时）。
 * @property continuous 此刻载波相位连续、方向已知的卫星数；至少 [PhaseShift.MIN_SATELLITES] 颗才能开始。
 * @property outcome 上一次的结果（[ShiftStep.RESULT] / [ShiftStep.FAILED] 时有）。
 */
data class ShiftView(
    val step: ShiftStep = ShiftStep.IDLE,
    val secondsLeft: Int = 0,
    val continuous: Int = 0,
    val outcome: ShiftOutcome? = null,
) {
    val running: Boolean get() = step == ShiftStep.STILL_BEFORE || step == ShiftStep.MOVING || step == ShiftStep.STILL_AFTER
}

/**
 * 双频实验的界面状态（纯数据）。
 *
 * @property gnssPresent 本机有卫星定位（有原始观测量数据源）。
 * @property receiving 正在接收（权限到位、页面在前台）。
 * @property rawStatus 数据源最近报的状态；还没收到时为 null。
 * @property everRunning 这次接收里收到过观测量（哪怕是空的历元）。
 * @property singleFrequency 看得到卫星满 [DualFreqReducer.DETECT_NANOS] 了，一对双频都没配出来过（同一颗星在 L1 档和
 *   L5 档上都有伪距）。只报 B1I + B1C 这类同在一档的两个频点，或者第二个频点一直没有伪距，也算。
 * @property noPhase 看得到卫星满 [DualFreqReducer.DETECT_NANOS] 了，没有一条观测量的载波相位能用。
 * @property codeOnly 看得到卫星满 [DualFreqReducer.DETECT_NANOS] 了，配得出双频对，但没有一对两个频点的载波相位都能用
 *   （比如 L1 的能用、L5 的一直不能用）：电离层页签只有伪距的估计，永远选不出参考星。
 */
data class DualFreqUiState(
    val gnssPresent: Boolean = true,
    val receiving: Boolean = false,
    val rawStatus: GnssRawStatus? = null,
    val everRunning: Boolean = false,
    val singleFrequency: Boolean = false,
    val noPhase: Boolean = false,
    val codeOnly: Boolean = false,
    val tab: DualFreqTab = DualFreqTab.IONO,
    val iono: TecSnapshot = TecSnapshot(),
    val shift: ShiftView = ShiftView(),
) {
    /** 芯片说不提供原始观测量，而且一个历元都没收到过。 */
    val rawUnsupported: Boolean get() = rawStatus == GnssRawStatus.NOT_SUPPORTED && !everRunning

    /** 「开始测量位移」能不能点。 */
    val canStartShift: Boolean
        get() = receiving && !rawUnsupported && !noPhase && !shift.running &&
            shift.continuous >= PhaseShift.MIN_SATELLITES

    /** 实验进行中：亮屏、整页不出触感。 */
    val measuring: Boolean get() = shift.running
}

/** 进 [DualFreqReducer] 的事件。时间都是开机时钟（elapsedRealtime）纳秒。 */
sealed interface DualFreqEvent {
    /** 开始接收（订阅数据源之前）。 */
    data class Started(val nanos: Long) : DualFreqEvent

    /** 不再接收（没权限、页面不在前台）。进行中的实验作废。 */
    data class Stopped(val nanos: Long) : DualFreqEvent

    data class Measurement(val snapshot: GnssMeasurementSnapshot) : DualFreqEvent

    data class Satellites(val snapshot: GnssSnapshot) : DualFreqEvent

    data class Tick(val nanos: Long) : DualFreqEvent

    data class StartShift(val nanos: Long) : DualFreqEvent

    data object CancelShift : DualFreqEvent

    /** 电离层页签的「重新开始」：丢掉所有弧段。 */
    data object ResetIono : DualFreqEvent
}

/**
 * 双频实验页的归约：开始、停止、观测量、卫星方向、节拍、开始 / 取消实验、重新开始 → [DualFreqUiState]。
 * 纯类，不是线程安全的，只在一个协程里用（ViewModel 把所有事件合成一条流逐条交给它）。
 *
 * 共享流先重放一条旧值：时间戳早于这次开始的观测量历元、卫星状态不收。只报状态的那种（「不支持」「正在开始」）
 * 例外：数据源只在注册时发一次，别的页面先订阅着的话，这边只能从重放里拿到它。
 *
 * 「单频」「不给载波相位」的 15 秒从第一次看到至少 [DETECT_MIN_SATELLITES] 颗卫星的历元算起：
 * 刚启动、冷启动、室内时芯片照样每秒报 RUNNING，但历元是空的，这时还什么都说明不了。
 */
class DualFreqReducer {
    private val tec = TecTracker()
    private val pairer = DualPairer()
    private val picker = PhasePicker()
    private val continuity = PhaseContinuity()
    private val shift = ShiftSession()

    private var sessionStart: Long? = null
    private var now = 0L
    private var rawStatus: GnssRawStatus? = null
    private var statusNanos = Long.MIN_VALUE
    private var everRunning = false
    private var detectSince: Long? = null
    private var sawPair = false
    private var sawPairPhase = false
    private var sawPhase = false
    private var directions: Map<Int, SatDirection> = emptyMap()
    private var iono = TecSnapshot()
    private var ionoDirty = false

    fun handle(event: DualFreqEvent) {
        when (event) {
            is DualFreqEvent.Started -> {
                sessionStart = event.nanos
                now = maxOf(now, event.nanos)
                rawStatus = null
                statusNanos = Long.MIN_VALUE
                everRunning = false
                detectSince = null
                sawPair = false
                sawPairPhase = false
                sawPhase = false
                directions = emptyMap()
                tec.reset()
                pairer.reset()
                picker.reset()
                continuity.reset()
                shift.cancel()
                ionoDirty = true
            }
            is DualFreqEvent.Stopped -> {
                sessionStart = null
                now = maxOf(now, event.nanos)
                shift.cancel()
            }
            is DualFreqEvent.Measurement -> measurement(event.snapshot)
            is DualFreqEvent.Satellites -> {
                val start = sessionStart ?: return
                if (event.snapshot.timestampNanos < start) return
                directions = event.snapshot.satellites
                    .filter { it.hasPosition && it.elevationDegrees.isFinite() && it.azimuthDegrees.isFinite() }
                    .associate {
                        satelliteKey(it.constellationType, it.svid) to
                            SatDirection(it.elevationDegrees.toDouble(), it.azimuthDegrees.toDouble())
                    }
            }
            is DualFreqEvent.Tick -> {
                if (sessionStart == null) return
                now = maxOf(now, event.nanos)
                shift.tick(now, directions)
            }
            is DualFreqEvent.StartShift -> {
                now = maxOf(now, event.nanos)
                if (state(gnssPresent = true).canStartShift) shift.start(event.nanos)
            }
            DualFreqEvent.CancelShift -> shift.cancel()
            DualFreqEvent.ResetIono -> {
                tec.reset()
                pairer.reset()
                ionoDirty = true
            }
        }
    }

    private fun measurement(snapshot: GnssMeasurementSnapshot) {
        val start = sessionStart ?: return
        val nanos = snapshot.timestampNanos
        if (snapshot.status != GnssRawStatus.RUNNING) {
            // 只报状态的：重放的旧值也收，只是不让旧的盖过新的
            if (nanos < statusNanos) return
            statusNanos = nanos
            rawStatus = snapshot.status
            return
        }
        if (nanos < start) return
        statusNanos = maxOf(statusNanos, nanos)
        rawStatus = snapshot.status
        now = maxOf(now, nanos)
        everRunning = true
        val observations = snapshot.observations
        if (detectSince == null && satelliteCount(observations) >= DETECT_MIN_SATELLITES) detectSince = nanos
        if (!sawPhase && observations.any(::hasUsablePhase)) sawPhase = true
        val serial = snapshot.reference?.serial
        // 电离层页签的「单频」「只有伪距」看真正配出来的双频对：任意两个频点、任意一条的载波相位都不算数
        val pairs = pairer.pairs(observations)
        if (pairs.isNotEmpty()) sawPair = true
        if (!sawPairPhase && pairs.any { it.gfPhaseMeters != null }) sawPairPhase = true
        tec.update(TecEpoch(snapshot.timestampNanos, serial, pairs), directions)
        ionoDirty = true
        val phases = picker.pick(observations)
        continuity.update(snapshot.timestampNanos, serial, phases)
        shift.epoch(snapshot.timestampNanos, serial, phases, directions)
    }

    /** 当前的界面状态（[DualFreqUiState.tab] 由 ViewModel 填）。 */
    fun state(gnssPresent: Boolean): DualFreqUiState {
        if (ionoDirty) {
            iono = tec.snapshot()
            ionoDirty = false
        }
        val since = detectSince
        val detected = since != null && now - since >= DETECT_NANOS
        return DualFreqUiState(
            gnssPresent = gnssPresent,
            receiving = sessionStart != null,
            rawStatus = rawStatus,
            everRunning = everRunning,
            singleFrequency = detected && !sawPair,
            noPhase = detected && !sawPhase,
            codeOnly = detected && sawPair && !sawPairPhase,
            iono = iono,
            shift = ShiftView(
                step = shift.step(now),
                secondsLeft = shift.secondsLeft(now),
                continuous = continuity.count(directions),
                outcome = shift.outcome,
            ),
        )
    }

    companion object {
        /** 收了这么久还没有双频星（或没有载波相位），就说本机不支持。 */
        const val DETECT_NANOS: Long = 15_000_000_000L

        /** 一个历元里至少看到这么多颗卫星，才开始算那 15 秒。 */
        const val DETECT_MIN_SATELLITES: Int = 4

        private fun satelliteCount(observations: List<GnssObservation>): Int =
            observations.mapTo(HashSet()) { satelliteKey(it.constellationType, it.svid) }.size
    }
}

/**
 * 双频实验。权限和定位开关都到位（页面调用 [setActive]）时订阅原始观测量（完整跟踪，载波相位才连续）和卫星状态；
 * 关掉时由数据源注销，进行中的实验作废。
 *
 * 每个事件都在 [compute]（默认 Default）上交给 [DualFreqReducer]，内容变了才出界面状态，每秒最多 [UI_MAX_HZ] 次。
 *
 * @param measurements 原始观测量（`GnssMeasurementSource.readings`）；本机没有卫星定位时为 null。
 * @param satellites 卫星状态（仰角、方位）；没有时为 null。
 * @param elapsedNanos 开机时钟（`SystemClock.elapsedRealtimeNanos`），和观测量的时间戳同一个基准。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DualFreqViewModel(
    private val measurements: Flow<GnssMeasurementSnapshot>?,
    private val satellites: Flow<GnssSnapshot>?,
    private val elapsedNanos: () -> Long,
    frameClock: FrameClock = DisplayFrameClock,
    compute: CoroutineDispatcher = Dispatchers.Default,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    val gnssPresent: Boolean = measurements != null

    private val active = MutableStateFlow(false)
    private val tab = MutableStateFlow(options.choice(OptionKey.VIEW, DualFreqTab.IONO))
    private val commands = MutableSharedFlow<DualFreqEvent>(extraBufferCapacity = COMMAND_BUFFER)
    private val reducer = DualFreqReducer()

    /** 权限和定位开关都到位后由页面置 true。本机没有卫星定位时始终不打开。 */
    fun setActive(value: Boolean) {
        active.value = value && gnssPresent
    }

    fun selectTab(value: DualFreqTab) {
        tab.value = value
        options.put(OptionKey.VIEW, value)
    }

    /** 开始测位移；条件不够时归约里不理会。 */
    fun startShift() {
        commands.tryEmit(DualFreqEvent.StartShift(elapsedNanos()))
    }

    fun cancelShift() {
        commands.tryEmit(DualFreqEvent.CancelShift)
    }

    /** 电离层页签的「重新开始」。 */
    fun resetIono() {
        commands.tryEmit(DualFreqEvent.ResetIono)
    }

    private fun session(source: Flow<GnssMeasurementSnapshot>): Flow<DualFreqEvent> = flow {
        val start = elapsedNanos()
        emit(DualFreqEvent.Started(start))
        emitAll(
            merge(
                // 共享流先重放的那一条可能是别的页面留下的：早于开始时刻的历元不要；只报状态的照收（见归约）
                source.filter { it.timestampNanos >= start || it.status != GnssRawStatus.RUNNING }
                    .map { DualFreqEvent.Measurement(it) },
                (satellites ?: emptyFlow()).filter { it.timestampNanos >= start }.map { DualFreqEvent.Satellites(it) },
                ticks(),
            ),
        )
    }

    /** 倒计时和「满 15 秒」的判断靠它往前走。 */
    private fun ticks(): Flow<DualFreqEvent> = flow {
        while (true) {
            delay(TICK_MILLIS)
            emit(DualFreqEvent.Tick(elapsedNanos()))
        }
    }

    private val events: Flow<DualFreqEvent> = merge(
        active.flatMapLatest { on ->
            val source = measurements
            if (on && source != null) session(source) else flow { emit(DualFreqEvent.Stopped(elapsedNanos())) }
        },
        commands,
    )

    val state: StateFlow<DualFreqUiState> = events
        .map {
            reducer.handle(it)
            reducer.state(gnssPresent)
        }
        // 定时的那几拍多半什么也没变：就地丢掉，不等帧，也不叫醒主线程
        .distinctUntilChanged()
        .perFrame(frameClock, maxHz = UI_MAX_HZ)
        .flowOn(compute)
        .combine(tab) { s, t -> s.copy(tab = t) }
        .stateInScreen(viewModelScope, DualFreqUiState(gnssPresent = gnssPresent, tab = tab.value))

    private companion object {
        const val TICK_MILLIS = 250L
        const val UI_MAX_HZ = 4
        const val COMMAND_BUFFER = 8
    }
}
