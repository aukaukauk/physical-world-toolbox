package dev.toolbox.feature.gnsstime

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.AudioOutput
import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.active
import dev.toolbox.core.audio.outputRouteOrLast
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssMeasurementSource
import dev.toolbox.core.source.location.GnssLocation
import dev.toolbox.core.source.location.LocationSource
import dev.toolbox.core.stateInScreenWhenChanged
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
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/**
 * 卫星授时的界面状态（纯数据）。
 *
 * @property gnssPresent 本机有卫星定位。
 * @property hasSpeaker 本机有扬声器：没有时不能放嘀声。
 * @property route 声音从哪里出来：在放时是 `AudioTrack` 实际的路由，没在放时是系统给媒体声音选的设备。
 * @property stopReason 嘀声上一次不是用户自己停的原因；为 null 不提示。
 * @property autoStop 嘀声被页面自己停了的原因（太久没有卫星时间、改走外接设备）；没有为 null。
 */
data class GnssTimeUiState(
    val gnssPresent: Boolean = true,
    val reading: GnssTimeReading = GnssTimeReading(),
    val hasSpeaker: Boolean = true,
    val ticking: Boolean = false,
    val route: OutputRoute = OutputRoute.SPEAKER,
    val stopReason: StopReason? = null,
    val autoStop: AutoStop? = null,
) {
    val locked: Boolean get() = reading.phase == TimePhase.LOCKED

    /**
     * 能开始嘀声：已对上、历元配对过（没配对的晚了回调延迟，嘀声会晚几十到几百毫秒）、有扬声器、
     * 声音不走耳机或蓝牙（它们的延迟让嘀声对不准）。
     */
    val canTick: Boolean get() = locked && !reading.unpaired && hasSpeaker && !route.external

    /** 主按钮可点：能开始，或者正在放（总能停）。 */
    val tickButtonEnabled: Boolean get() = ticking || canTick

    /** 嘀声放不了或停了的原因：走耳机时不能放（放到一半改走的算已停）；否则是上一次嘀声为什么停了。页面只把走耳机这两种写在按钮上。 */
    val tickNotice: TickNotice?
        get() = when {
            hasSpeaker && route.external -> if (autoStop == AutoStop.EXTERNAL) TickNotice.ROUTED_AWAY else TickNotice.EXTERNAL
            ticking -> null
            autoStop == AutoStop.EXPIRED -> TickNotice.EXPIRED
            stopReason != null -> TickNotice.STOPPED
            else -> null
        }
}

/** 嘀声相关的提示。 */
enum class TickNotice { EXTERNAL, ROUTED_AWAY, EXPIRED, STOPPED }

/** 订阅里合并成一条的事件，按顺序交给 [GnssTimeEngine]。 */
private sealed interface TimeEvent {
    class Epoch(val snapshot: GnssMeasurementSnapshot) : TimeEvent
    class Fix(val fix: GnssLocation) : TimeEvent
    data object Tick : TimeEvent
    class Network(val millis: Long?, val ertNanos: Long) : TimeEvent
}

/**
 * 卫星授时。权限和定位开关都到位后（页面调用 [setActive]）才订阅原始观测量（不要完整跟踪）和卫星定位；
 * 离开页面或退到后台时由数据源注销。每个历元在 [Dispatchers.Default] 上采一次系统钟、交给 [GnssTimeEngine]。
 *
 * 整秒嘀声用自己的 [AudioOutput]（临时焦点）：每个「已对上」而且配对过的历元重算一次下一个整秒落在音频流的
 * 第几帧，差不到半毫秒不换（[GnssTimeMath.nextPlan]）。超过一分钟没有新的配对过的卫星时间、或者途中改走耳机
 * 和蓝牙时自动停（何时停、何时重排见 [GnssTimeTick]）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GnssTimeViewModel(
    private val measurements: GnssMeasurementSource?,
    private val location: LocationSource,
    context: Context,
    private val hasSpeaker: Boolean,
) : ViewModel() {

    val gnssPresent: Boolean = measurements != null

    private val active = MutableStateFlow(false)
    private val output = AudioOutput(context)
    private val generator = SecondTickGenerator(output.sampleRate)
    private val autoStop = MutableStateFlow<AutoStop?>(null)

    init {
        // 开始前已经拦住了外接设备；放到一半插耳机、连蓝牙时这里停下
        viewModelScope.launch {
            output.state.collect {
                if (GnssTimeTick.stopForRoute(it)) {
                    autoStop.value = AutoStop.EXTERNAL
                    output.stop()
                }
            }
        }
    }

    // 跑动的时钟按它把每秒一次的刷新对齐到卫星整秒；只在订阅协程里写
    @Volatile
    private var clockAnchor: TimeAnchor? = null

    /** 权限和定位开关都到位后由页面置 true。本机没有卫星定位时始终不打开；关掉时嘀声一起停。 */
    fun setActive(value: Boolean) {
        active.value = value && gnssPresent
        if (!active.value) {
            stopTick()
            autoStop.value = null
        }
    }

    private val readings: Flow<GnssTimeReading> = active.flatMapLatest { on ->
        val source = measurements
        if (!on) lastShown = null
        if (!on || source == null) flowOf(GnssTimeReading()) else session(source)
    }.flowOn(Dispatchers.Default)

    /** 最近一份有时间的读数，和它是什么时候的。只在 [readings] 里读写。 */
    private var lastShown: Pair<GnssTimeReading, Long>? = null

    /** 离开一会儿再回来要重新对时，头几秒接着写离开前的结果，时钟照走；过了 [KEEP_SECONDS] 秒还没对上才写在等。 */
    private fun shown(engine: GnssTimeEngine, now: Long): GnssTimeReading {
        val reading = engine.reading(now)
        if (reading.phase != TimePhase.WAITING) {
            lastShown = reading to now
            return reading
        }
        val (last, at) = lastShown?.takeIf { reading.waitedSeconds < KEEP_SECONDS } ?: return reading
        return last.copy(satelliteUnixMillis = last.satelliteUnixMillis?.plus((now - at) / 1_000_000L))
    }

    private fun session(source: GnssMeasurementSource): Flow<GnssTimeReading> = flow {
        val engine = GnssTimeEngine(SystemClock.elapsedRealtimeNanos(), ::zoneOffsetSeconds)
        clockAnchor = null
        emit(shown(engine, SystemClock.elapsedRealtimeNanos()))
        merge(
            source.listReadings.map { TimeEvent.Epoch(it) },
            location.gnssLocations.map { TimeEvent.Fix(it) },
            ticks(),
            networkTimes(),
        ).collect { event ->
            val now = SystemClock.elapsedRealtimeNanos()
            var pairedEpoch = false
            when (event) {
                is TimeEvent.Epoch -> {
                    engine.acceptEpoch(event.snapshot, now, sampleClocks())
                    // 引擎只在已对上而且配对过时记下这一刻：没配对的历元不重排嘀声，也不推迟自动停
                    pairedEpoch = engine.lastPairedLockedNanos == now
                }
                is TimeEvent.Fix -> engine.acceptFix(event.fix, now, sampleClocks())
                is TimeEvent.Network -> {
                    val millis = event.millis
                    if (millis == null) engine.clearNetworkTime() else engine.acceptNetworkTime(millis, event.ertNanos)
                }
                TimeEvent.Tick -> Unit
            }
            val flag = autoStop.value
            val step = GnssTimeTick.step(
                ticking = output.state.value.active,
                pairedEpoch = pairedEpoch,
                timerTick = event == TimeEvent.Tick,
                hasPlan = generator.plan != null,
                lastPairedNanos = engine.lastPairedLockedNanos,
                nowNanos = now,
                autoStop = flag,
            )
            when (step.action) {
                TickAction.RETIME -> retimeTick(engine.lockedAnchor)
                TickAction.STOP -> output.stop()
                TickAction.NONE -> Unit
            }
            // 主线程这时可能刚改过（开始嘀声、改走耳机）：只在没被改过时写
            if (step.autoStop != flag) autoStop.compareAndSet(flag, step.autoStop)
            clockAnchor = engine.anchor
            emit(shown(engine, now))
        }
    }

    /** 每秒一次，对齐到卫星时间的整秒（还没有时按开机时钟每秒一次）：刷新跑动的时钟和「已等 / 丢了几秒」。 */
    private fun ticks(): Flow<TimeEvent> = flow {
        while (true) {
            emit(TimeEvent.Tick)
            val utc = clockAnchor?.utcAt(SystemClock.elapsedRealtimeNanos())
            val wait = utc?.let { GnssTimeMath.nanosToNextSecond(it) / 1_000_000L } ?: TICK_MILLIS
            // 整秒之后多等 1 毫秒，免得刚好落在整秒前一点、显示还是上一秒
            delay(wait.coerceIn(MIN_TICK_MILLIS, TICK_MILLIS) + 1)
        }
    }

    /** Android 13 起每 10 秒取一次系统网络对时；拿不到发 null。更早的系统什么也不发。 */
    private fun networkTimes(): Flow<TimeEvent> =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            emptyFlow()
        } else {
            flow {
                while (true) {
                    val e1 = SystemClock.elapsedRealtimeNanos()
                    val millis = networkMillis()
                    val e2 = SystemClock.elapsedRealtimeNanos()
                    emit(TimeEvent.Network(millis, e1 + (e2 - e1) / 2))
                    delay(NETWORK_MILLIS)
                }
            }
        }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun networkMillis(): Long? = runCatching { SystemClock.currentNetworkTimeClock().millis() }.getOrNull()

    private fun sampleClocks(): ClockSample? =
        GnssTimeMath.sampleClocks(SystemClock::elapsedRealtimeNanos, System::currentTimeMillis)

    private fun zoneOffsetSeconds(unixMillis: Long): Int =
        runCatching { ZoneId.systemDefault().rules.getOffset(Instant.ofEpochMilli(unixMillis)).totalSeconds }.getOrDefault(0)

    /** 按最近一个「已对上」而且配对过的历元重排嘀声；没在放、音频时钟还没有时什么也不做。 */
    private fun retimeTick(anchor: TimeAnchor?) {
        if (anchor == null || !output.state.value.active) return
        val frameZero = output.frameToNanos(0) ?: return
        val delta = GnssTimeMath.ertMinusNanoTime(SystemClock::elapsedRealtimeNanos, System::nanoTime)
        val next = GnssTimeMath.planTick(anchor.utcNanos, anchor.ertNanos, delta, frameZero, output.sampleRate)
        generator.plan = GnssTimeMath.nextPlan(generator.plan, next, output.sampleRate)
    }

    val state: StateFlow<GnssTimeUiState> = combine(
        readings,
        output.state,
        outputRouteOrLast(context),
        autoStop,
    ) { reading, out, predicted, stopped ->
        GnssTimeUiState(
            gnssPresent = gnssPresent,
            reading = reading,
            hasSpeaker = hasSpeaker,
            ticking = out.active,
            route = (out as? AudioOutputState.Playing)?.route ?: predicted,
            stopReason = (out as? AudioOutputState.Idle)?.lastStop?.takeIf { it != StopReason.REQUESTED },
            autoStop = stopped,
        )
    }.stateInScreenWhenChanged(viewModelScope, GnssTimeUiState(gnssPresent = gnssPresent, hasSpeaker = hasSpeaker), Dispatchers.Default)

    /** 开始 / 停止整秒嘀声。 */
    fun toggleTick() {
        if (output.state.value.active) stopTick() else startTick()
    }

    private fun startTick() {
        if (!state.value.canTick) return
        autoStop.value = null
        // 先不排：等音频时钟有了，下一个历元或下一秒再排，开头最多静一两秒
        generator.plan = null
        output.gain = AudioLevel.dbToGain(TICK_LEVEL_DB)
        output.start(generator)
    }

    /** 立即停止嘀声。离开页面、退到后台时页面调用。 */
    fun stopTick() = output.stop()

    override fun onCleared() = output.release()

    private companion object {
        const val TICK_MILLIS = 1_000L
        const val MIN_TICK_MILLIS = 50L
        const val NETWORK_MILLIS = 10_000L
        const val TICK_LEVEL_DB = -12.0
        const val KEEP_SECONDS = 5
    }
}
