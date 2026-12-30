package dev.toolbox.core.source

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach

/*
 * 界面刷新的统一节拍：每个显示帧最多一次，且不超过给定的频率。
 *
 * - 工具页、数据源详情页：[MAX_REFRESH_HZ]（60 Hz）。传感器也按 60 Hz 注册（[SENSOR_PERIOD_MICROS]），实际可能更快一些
 *   （硬件按自己支持的档位取整），几个传感器加起来就更多。读数文字、曲线快照只需要「每帧最新的那一条」，所以在做任何
 *   要花时间的事（拼界面状态、复制历史快照、建 Map）之前先用 [perFrame] 合并：上游照常逐条收，下游每帧最多算一次。
 *   气泡、表盘、游标这类图形在 120 Hz 屏幕上照样每帧动：界面拿到的是平滑后的轨迹（`core.measure.Trajectory`），
 *   在每个显示帧上求值，不靠 ViewModel 每帧发新状态。
 * - 一屏同时显示很多读数的页面（首页的三格常用读数、分类页的实时卡片、「数据源」列表）：[LIST_REFRESH_HZ]（10 Hz），
 *   传感器也按慢的档位订阅（[LIST_SENSOR_PERIOD_MICROS]）。数字看得清、不闪，也省电。
 *
 * 不要再在各页面里写 `sample(200)` 这类固定间隔。
 */

/** 工具页、数据源详情页的传感器采样和界面刷新上限：60 Hz。 */
const val MAX_REFRESH_HZ: Int = 60

/** 一屏显示很多读数的页面（首页、分类页、数据源列表）的界面刷新上限：10 Hz。 */
const val LIST_REFRESH_HZ: Int = 10

/**
 * 希望屏幕跑的刷新率：120 Hz（MainActivity 按它选显示模式，见 [choosePreferredDisplayMode]）。
 * 和上面两个不是一回事：读数仍按 60 / 10 Hz 刷新，这里管的是转场、按下反馈、气泡这类每帧都画的东西。
 * 185 Hz 之类更高的档位不要：多耗电，界面也用不上。
 */
const val PREFERRED_DISPLAY_HZ: Int = 120

/**
 * 按 [maxHz] 刷新时，两次刷新之间至少隔多久：一个周期的 90%。留 10% 是给帧时间抖动，免得偶尔丢一帧。
 * 60 Hz 时是 15 ms：60 Hz 屏幕每帧刷新；120 Hz 屏幕隔一帧刷新一次（60 Hz，间隔均匀）；90 Hz 屏幕隔一帧（45 Hz）；
 * 144 Hz 屏幕隔两帧（48 Hz）。图形按显示帧求值，不受这个影响。
 */
fun minFrameIntervalNanos(maxHz: Int): Long {
    require(maxHz > 0) { "刷新频率必须为正" }
    return 1_000_000_000L / maxHz * 9 / 10
}

/** [MAX_REFRESH_HZ] 下两次刷新之间至少隔多久（15 ms）。 */
val MIN_FRAME_INTERVAL_NANOS: Long = minFrameIntervalNanos(MAX_REFRESH_HZ)

/** 等下一帧的办法。正式运行时是屏幕的 vsync（[DisplayFrameClock]）或定时（[TimerFrameClock]）；单元测试换成虚拟时间。 */
fun interface FrameClock {
    /** 挂起到下一帧开始，返回帧时间（纳秒）。 */
    suspend fun awaitFrame(): Long

    /** 等到离 [lastFrame] 至少 [minInterval] 的那一帧，返回它的帧时间。 */
    suspend fun awaitPacedFrame(lastFrame: Long, minInterval: Long): Long {
        while (true) {
            val t = awaitFrame()
            if (t - lastFrame >= minInterval) return t
        }
    }
}

/**
 * 屏幕的帧：主线程 `Choreographer` 的 vsync 回调（`kotlinx.coroutines.android.awaitFrame`）。
 * 帧率跟着屏幕走（60 / 90 / 120 Hz），屏幕降频或熄灭时也跟着慢下来、停下来。可以在任何线程上等。
 * 帧时间和 `System.nanoTime()` 同一个基准。
 *
 * 每等一帧主线程都要醒一次，所以一秒 [TIMER_BELOW_HZ] 次以下的慢节拍（列表页的读数、表格）用 [TimerFrameClock]：
 * 隔了好几帧才换一次的文字，落在哪一帧上看不出来。其余几路共用一个拍子（[SharedBeat]），在同一帧里刷新。
 *
 * app 不在前台时没有帧：后台录制时数据照收照记，给界面算的那一半停着，不费电。
 */
object DisplayFrameClock : FrameClock {
    /** app 在不在前台，进程启动时由 `AppContainer` 接上。 */
    @Volatile
    var foreground: StateFlow<Boolean>? = null

    override suspend fun awaitFrame(): Long {
        awaitForeground()
        return kotlinx.coroutines.android.awaitFrame()
    }

    private val beat = SharedBeat()

    override suspend fun awaitPacedFrame(lastFrame: Long, minInterval: Long): Long =
        if (minInterval > SLOW_INTERVAL_NANOS) {
            TimerFrameClock.awaitPacedFrame(lastFrame, minInterval)
        } else {
            beat.await(this, lastFrame, minInterval)
        }

    /** app 不在前台时停在这里，回到前台再接着走。 */
    internal suspend fun awaitForeground() {
        foreground?.let { if (!it.value) it.first { visible -> visible } }
    }
}

/**
 * 不跟屏幕、只按时间走的节拍，给文字和平滑轨迹用。
 *
 * [DisplayFrameClock] 每一拍都要主线程醒一次（帧回调只在主线程上来），手机放着不动、画面一点没变时也一秒醒 60 次。
 * 这里在当前协程自己的线程上睡到点，不碰主线程。图形的位置由界面在每个显示帧上求值（`rememberTrajectoryValue`），
 * 不靠这个节拍和屏幕对齐；一整段往左滚的曲线要和帧对齐，仍用 [DisplayFrameClock]。
 *
 * 拍子落在固定的格子上（[nextBeat]）：同一个频率的几路读数不管什么时候开始，都在同一刻刷新，一起画进同一帧。
 * 各走各的拍子时，首页三格每秒各换 10 次就要画 30 帧。
 *
 * app 不在前台时同样停着。
 */
object TimerFrameClock : FrameClock {
    override suspend fun awaitFrame(): Long = awaitPacedFrame(NO_FRAME, MIN_FRAME_INTERVAL_NANOS)

    override suspend fun awaitPacedFrame(lastFrame: Long, minInterval: Long): Long {
        DisplayFrameClock.awaitForeground()
        val now = System.nanoTime()
        val target = nextBeat(now, lastFrame, minInterval)
        delay((target - now + 999_999L) / 1_000_000L)
        return target
    }
}

/**
 * 几路刷新共用的拍子。每一路只管自己的话，120 Hz 屏幕上隔一帧刷新一次的两路可能一路落在单数帧、一路落在双数帧，
 * 加起来每一帧都要画；共用拍子时大家都在同一批帧上刷新，中间那些帧空着。
 *
 * 一拍就是有人刷新的那一帧，下一拍至少隔 [MIN_FRAME_INTERVAL_NANOS]。新来的一路第一次最多多等一帧，之后就对齐了。
 * 可以在任何线程上用。
 */
internal class SharedBeat {
    private val last = AtomicLong(NO_FRAME)

    /** 等到离 [lastFrame] 至少 [minInterval]、又在拍子上的那一帧。 */
    suspend fun await(frames: FrameClock, lastFrame: Long, minInterval: Long): Long {
        while (true) {
            val t = frames.awaitFrame()
            if (t - lastFrame >= minInterval && claim(t)) return t
        }
    }

    /** 帧 [t] 上能不能刷新：是这一拍，或者离这一拍够远（那它就是新的一拍）。醒晚了、帧已经过去的不拦。 */
    fun claim(t: Long): Boolean {
        while (true) {
            val beat = last.get()
            if (t <= beat) return true
            if (t - beat < MIN_FRAME_INTERVAL_NANOS) return false
            if (last.compareAndSet(beat, t)) return true
        }
    }
}

/**
 * [TimerFrameClock] 的下一拍：[now] 之后、离 [lastFrame] 至少 [minInterval] 的第一个格点。格点是整拍的整数倍，
 * 所以同一个频率的各路对得齐；来晚了就落到后面的格点上，不会连着补几拍。
 *
 * [minInterval] 是一拍的九成（见 [minFrameIntervalNanos]），那一成是给屏幕的帧留的余量；这里没有帧，按整拍算。
 */
internal fun nextBeat(now: Long, lastFrame: Long, minInterval: Long): Long {
    val period = minInterval / 9 * 10
    val earliest = maxOf(now + 1, lastFrame + minInterval)
    return Math.floorDiv(earliest + period - 1, period) * period
}

/** 每秒不到这么多次的节拍不和屏幕对齐，见 [DisplayFrameClock]。 */
internal const val TIMER_BELOW_HZ = 24

private val SLOW_INTERVAL_NANOS = minFrameIntervalNanos(TIMER_BELOW_HZ)

/**
 * 每帧最多发一次（且不超过 [maxHz]），发的总是最新值。
 *
 * - 来一个值时如果这一帧还没发过，立即发出（不额外等一帧）；然后等到下一帧。等的期间来的值只留最新一个，
 *   下一帧一到就发它。读数比帧快时每帧发一次；比帧慢时每条都发，一条不丢、不延迟。
 * - 最后一个值一定会发出去（不会因为合并而丢掉「停下来时的那一条」）。
 * - 上游没有新值时什么也不做，不占帧。
 * - 上游在自己的协程里逐条收（`conflate`），不会被慢的下游卡住；下游的计算每帧最多一次。
 *   上游和下游在两个协程里跑：两边如果要碰同一份可变状态，要自己加锁（见 [SpanHistory]）。
 */
fun <T> Flow<T>.perFrame(clock: FrameClock = DisplayFrameClock, maxHz: Int = MAX_REFRESH_HZ): Flow<T> {
    val upstream = this
    val minInterval = minFrameIntervalNanos(maxHz)
    return flow {
        // 每个收集者自己记上一次的帧
        var lastFrame = NO_FRAME
        upstream.conflate().collect { value ->
            emit(value)
            lastFrame = clock.awaitPacedFrame(lastFrame, minInterval)
        }
    }
}

/**
 * 每个值等到下一拍再发，和正在按屏幕的帧动的图形画进同一帧，最多晚一拍；等的时候来的值只留最新一个。
 *
 * [perFrame] 对来得比拍子慢的读数（麦克风一秒 50 帧）是一到就发，落在哪一帧上是随意的，图形和数字各画各的，屏幕要多画一倍的帧。
 */
fun <T> Flow<T>.onBeat(clock: FrameClock = DisplayFrameClock): Flow<T> =
    conflate().onEach { clock.awaitPacedFrame(NO_FRAME, MIN_FRAME_INTERVAL_NANOS) }

/** 「还没有上一帧」：离任何帧时间都足够远，减法也不会溢出。 */
internal const val NO_FRAME = Long.MIN_VALUE / 2

/**
 * 每帧发一次帧时间（同样不超过 [maxHz]）。给不靠新读数推动、但随时间变化的值用：测摇杆漂移时的倒计时、
 * 读卡器探测的计时。收集期间一直按帧醒来，只在页面可见时收集（`stateInScreen` 会在没人看时停掉）。
 */
fun frameTicks(clock: FrameClock = DisplayFrameClock, maxHz: Int = MAX_REFRESH_HZ): Flow<Long> {
    val minInterval = minFrameIntervalNanos(maxHz)
    return flow {
        var lastFrame = NO_FRAME
        while (true) {
            lastFrame = clock.awaitPacedFrame(lastFrame, minInterval)
            emit(lastFrame)
        }
    }
}
