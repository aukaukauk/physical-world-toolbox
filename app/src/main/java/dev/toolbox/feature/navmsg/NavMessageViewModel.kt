package dev.toolbox.feature.navmsg

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.DisplayFrameClock
import dev.toolbox.core.source.FrameClock
import dev.toolbox.core.source.gnss.GnssNavReading
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.location.LocationFix
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update

/** 主读数区的状态标签。 */
enum class NavPhase { WAITING, RECEIVING, PAUSED }

/**
 * 导航电文的界面状态（纯数据）。
 *
 * @property receiving 正在接收（权限到位、没暂停、页面在前台）。
 * @property paused 用户点了「暂停接收」。
 * @property unsupported 数据源说芯片不上报电文（照样注册着，收到电文就不算）。
 * @property waitedSeconds 这次开始接收以后（清空也从头算）已经等了多久，只在一条都没有时有意义。
 * @property receivedSeconds 累计接收了多久（暂停的时间不算，清空归零）。
 * @property hasFix 收到过卫星定位，能算头顶延迟。
 * @property zenithDelayMeters 按 GPS 广播模型算的此刻头顶方向 L1 电离层延迟；没有参数或没有定位时为 null。
 */
data class NavMessageUiState(
    val gnssPresent: Boolean = true,
    val receiving: Boolean = false,
    val paused: Boolean = false,
    val unsupported: Boolean = false,
    val waitedSeconds: Int = 0,
    val receivedSeconds: Long = 0,
    val data: NavUiData = NavUiData(),
    val hasFix: Boolean = false,
    val zenithDelayMeters: Double? = null,
) {
    val phase: NavPhase
        get() = when {
            paused -> NavPhase.PAUSED
            data.total > 0 -> NavPhase.RECEIVING
            else -> NavPhase.WAITING
        }

    /** 主读数区换成「本机不支持」：芯片说不上报，而且至今一条也没收到。 */
    val showUnsupported: Boolean get() = unsupported && data.total == 0

    /** 保持亮屏：正在接收，而且不是「本机不支持」（那时等多久也不会来，没必要一直亮着）。 */
    val keepScreenOn: Boolean get() = receiving && !showUnsupported

    /** 正在接收、状态正常，但等了 [SILENT_SECONDS] 秒还一条都没有：说明换成「可能信号弱，也可能不上报」。 */
    val silent: Boolean get() = receiving && !unsupported && data.total == 0 && waitedSeconds >= SILENT_SECONDS

    companion object {
        const val SILENT_SECONDS: Int = 60
    }
}

/** 进 [NavPageReducer] 的事件。时间都是开机时钟（elapsedRealtime）纳秒。 */
sealed interface NavEvent {
    /** 开始接收（注册数据源之前）。 */
    data class Started(val nanos: Long) : NavEvent

    /** 不再接收（暂停、没权限、页面不在前台）。 */
    data class Stopped(val nanos: Long) : NavEvent

    data class Message(val reading: GnssNavReading) : NavEvent

    data class Fix(val latitude: Double, val longitude: Double) : NavEvent

    data class Tick(val nanos: Long) : NavEvent

    /** 第 [generation] 次「清空」；同一次重复送来（重新订阅时）只处理一次。 */
    data class Clear(val generation: Int, val nanos: Long) : NavEvent
}

/**
 * 导航电文页的归约：开始、停止、电文、定位、每秒的节拍、清空 → [NavMessageUiState]。纯类，不是线程安全的，
 * 只在一个协程里用（ViewModel 里所有事件合成一条流，逐条交给它）。
 *
 * 共享流会先重放一条旧值：早于这次开始时刻的读数丢掉。累计接收时长按节拍一段一段加，每段最多
 * [MAX_STEP_NANOS]：退到后台时订阅被停掉、收不到「停止」，回来时不会把后台的时间也算进去。
 *
 * @param wallMillis 系统时间（Unix 毫秒），用来还原截短的周数和算头顶延迟。
 */
class NavPageReducer(private val wallMillis: () -> Long) {
    private val store = NavStore()
    private var sessionStart: Long? = null
    private var waitStart = 0L
    private var lastMark: Long? = null
    private var accumulatedNanos = 0L
    private var now = 0L
    private var sourceStatus: GnssRawStatus? = null
    private var fix: Pair<Double, Double>? = null
    private var clearGeneration = 0
    private var data = NavUiData()
    private var dirty = false

    fun handle(event: NavEvent) {
        when (event) {
            is NavEvent.Started -> {
                sessionStart = event.nanos
                waitStart = event.nanos
                lastMark = event.nanos
                now = event.nanos
            }
            is NavEvent.Stopped -> {
                advance(event.nanos)
                sessionStart = null
                lastMark = null
            }
            is NavEvent.Message -> {
                val start = sessionStart ?: return
                val reading = event.reading
                if (reading.timestampNanos < start) return
                sourceStatus = reading.status
                val message = reading.message ?: return
                store.accept(message, GpsCalendar.referenceWeek(wallMillis()))
                dirty = true
            }
            is NavEvent.Fix -> fix = event.latitude to event.longitude
            is NavEvent.Tick -> advance(event.nanos)
            is NavEvent.Clear -> {
                if (event.generation <= clearGeneration) return
                clearGeneration = event.generation
                store.clear()
                accumulatedNanos = 0
                if (sessionStart != null) {
                    waitStart = event.nanos
                    lastMark = event.nanos
                }
                now = maxOf(now, event.nanos)
                dirty = true
            }
        }
    }

    private fun advance(nanos: Long) {
        val mark = lastMark
        if (mark != null && nanos > mark) accumulatedNanos += minOf(nanos - mark, MAX_STEP_NANOS)
        if (mark != null) lastMark = nanos
        now = maxOf(now, nanos)
    }

    /** 当前的界面状态（[NavMessageUiState.paused] 由 ViewModel 填）。 */
    fun state(gnssPresent: Boolean): NavMessageUiState {
        if (dirty) {
            data = store.snapshot()
            dirty = false
        }
        val receiving = sessionStart != null
        val position = fix
        val iono = data.gpsIono
        val zenith = if (iono != null && position != null) {
            val leap = data.leap?.current ?: GpsCalendar.DEFAULT_LEAP_SECONDS
            val secondsOfDay = GpsCalendar.gpsSecondsOfDay(wallMillis(), leap)
            Klobuchar.zenithDelayMeters(iono.alpha, iono.beta, position.first, position.second, secondsOfDay)
        } else {
            null
        }
        return NavMessageUiState(
            gnssPresent = gnssPresent,
            receiving = receiving,
            unsupported = sourceStatus == GnssRawStatus.NOT_SUPPORTED,
            waitedSeconds = if (receiving) ((now - waitStart).coerceAtLeast(0) / 1_000_000_000L).toInt() else 0,
            receivedSeconds = accumulatedNanos / 1_000_000_000L,
            data = data,
            hasFix = position != null,
            zenithDelayMeters = zenith,
        )
    }

    companion object {
        /** 两次节拍之间最多算这么长的接收时间。 */
        const val MAX_STEP_NANOS: Long = 5_000_000_000L
    }
}

/**
 * 导航电文。权限和定位开关都到位（页面调用 [setActive]）、没有暂停时订阅电文和卫星定位；暂停、离开页面、
 * 退到后台时由数据源注销。收到的内容留在 ViewModel 里，暂停再继续、回到前台都接着攒，「清空」才丢掉。
 *
 * 每条电文都在 [compute]（默认 Default）上交给 [NavPageReducer]，之后每秒最多两次出界面状态。
 *
 * @param messages 电文数据源的读数；本机没有卫星定位时为 null。
 * @param fixes 卫星定位结果，只用来算头顶延迟。
 * @param elapsedNanos 开机时钟（`SystemClock.elapsedRealtimeNanos`）。
 * @param wallMillis 系统时间（`System.currentTimeMillis`）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NavMessageViewModel(
    private val messages: Flow<GnssNavReading>?,
    private val fixes: Flow<LocationFix>,
    private val elapsedNanos: () -> Long,
    wallMillis: () -> Long,
    frameClock: FrameClock = DisplayFrameClock,
    compute: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    val gnssPresent: Boolean = messages != null

    private val permitted = MutableStateFlow(false)
    private val paused = MutableStateFlow(false)
    private val clears = MutableStateFlow(0)
    private val reducer = NavPageReducer(wallMillis)

    /** 权限和定位开关都到位后由页面置 true。本机没有卫星定位时始终不打开。 */
    fun setActive(value: Boolean) {
        permitted.value = value && gnssPresent
    }

    /** 暂停 / 继续接收。暂停时注销数据源，已收到的留着。 */
    fun togglePause() = paused.update { !it }

    /** 清空已收到的全部内容。 */
    fun clear() = clears.update { it + 1 }

    private val receiving: Flow<Boolean> = combine(permitted, paused) { on, held -> on && !held }.distinctUntilChanged()

    private fun session(source: Flow<GnssNavReading>): Flow<NavEvent> = flow {
        val start = elapsedNanos()
        emit(NavEvent.Started(start))
        emitAll(
            merge(
                // 共享流先重放的那一条可能是别的时候留下的：早于开始时刻的不要
                source.filter { it.timestampNanos >= start }.map { NavEvent.Message(it) },
                fixes.map { NavEvent.Fix(it.latitude, it.longitude) },
                ticks(),
            ),
        )
    }

    /** 每秒一次：刷新「已等」「已接收」和头顶延迟。 */
    private fun ticks(): Flow<NavEvent> = flow {
        while (true) {
            delay(TICK_MILLIS)
            emit(NavEvent.Tick(elapsedNanos()))
        }
    }

    private val events: Flow<NavEvent> = merge(
        receiving.flatMapLatest { on ->
            val source = messages
            if (on && source != null) session(source) else flow { emit(NavEvent.Stopped(elapsedNanos())) }
        },
        clears.map { NavEvent.Clear(it, elapsedNanos()) },
    )

    val state: StateFlow<NavMessageUiState> = events
        .map {
            reducer.handle(it)
            reducer.state(gnssPresent)
        }
        .flowOn(compute)
        .perFrame(frameClock, maxHz = UI_MAX_HZ)
        .combine(paused) { s, held -> s.copy(paused = held) }
        .stateInScreen(viewModelScope, NavMessageUiState(gnssPresent = gnssPresent))

    private companion object {
        const val TICK_MILLIS = 1_000L
        const val UI_MAX_HZ = 2
    }
}
