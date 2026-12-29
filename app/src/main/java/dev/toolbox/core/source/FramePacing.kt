package dev.toolbox.core.source

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.onSuccess
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn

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

    /**
     * 等到离 [lastFrame] 至少 [minInterval] 的那一帧，返回它的帧时间。离目标还远（慢节拍，如 10 Hz）时先睡到差不多，
     * 不在中间的每一帧都醒一次。
     */
    suspend fun awaitPacedFrame(lastFrame: Long, minInterval: Long): Long {
        var t = awaitFrame()
        while (t - lastFrame < minInterval) {
            val remaining = minInterval - (t - lastFrame)
            if (remaining > SLEEP_MARGIN_NANOS) delay((remaining - SLEEP_MARGIN_NANOS) / 1_000_000L)
            t = awaitFrame()
        }
        return t
    }
}

/**
 * 屏幕的帧：主线程 `Choreographer` 的 vsync 回调（`kotlinx.coroutines.android.awaitFrame`）。
 * 帧率跟着屏幕走（60 / 90 / 120 Hz），屏幕降频或熄灭时也跟着慢下来、停下来。可以在任何线程上等。
 * 帧时间和 `System.nanoTime()` 同一个基准。
 *
 * 每等一帧主线程都要醒一次，所以慢节拍不逐帧等：
 * - 一秒 [TIMER_BELOW_HZ] 次以下（列表页的读数、表格）直接用 [TimerFrameClock]。隔了好几帧才换一次的文字，
 *   落在哪一帧上看不出来，主线程只在真的有新内容要画时才醒；
 * - 再快一些、但比一帧慢的（30 Hz 的波形）先睡到那一帧跟前，只等那一帧。
 *
 * 逐帧等的几路共用一个拍子（[SharedBeat]），在同一帧里刷新。
 *
 * app 不在前台时没有帧：后台录制时数据照收照记，给界面算的那一半停着，不费电。
 */
object DisplayFrameClock : FrameClock, DrivenBeat {
    /** app 在不在前台，进程启动时由 `AppContainer` 接上。 */
    @Volatile
    var foreground: StateFlow<Boolean>? = null

    override suspend fun awaitFrame(): Long {
        awaitForeground()
        return kotlinx.coroutines.android.awaitFrame()
    }

    override suspend fun awaitPacedFrame(lastFrame: Long, minInterval: Long): Long {
        if (minInterval > SLOW_INTERVAL_NANOS) return TimerFrameClock.awaitPacedFrame(lastFrame, minInterval)
        return follow(lastFrame, minInterval).also { lastDriven = it }
    }

    private val beat = SharedBeat()

    /** 上一次有人按屏幕的帧刷新是哪一帧。跟着走的（[follow]）不算，不然它们自己就能一直走下去。 */
    @Volatile
    private var lastDriven = NO_FRAME

    override fun isDriven(): Boolean = System.nanoTime() - lastDriven < DRIVEN_NANOS

    override suspend fun follow(lastFrame: Long, minInterval: Long): Long {
        if (minInterval > SKIPS_FRAMES_NANOS) {
            // 上次是不是和别人一起刷新的，要等别人也刷新完才知道：先睡到最早可能用得上的那一帧跟前，再看还要不要接着睡
            sleepUntil(lastFrame + minInterval - EARLY_NANOS - FRAME_LEAD_NANOS)
            sleepUntil(lastFrame + beat.leastInterval(lastFrame, minInterval) - FRAME_LEAD_NANOS)
        }
        return beat.await(this, lastFrame, minInterval)
    }

    private suspend fun sleepUntil(nanos: Long) {
        val left = nanos - System.nanoTime()
        if (left > 0) delay(left / 1_000_000L)
    }

    /** app 不在前台时停在这里，回到前台再接着走。 */
    internal suspend fun awaitForeground() {
        foreground?.let { if (!it.value) it.first { visible -> visible } }
    }
}

/** 页面上有没有哪一路（曲线、跟着声音走的柱子）在按屏幕的帧刷新，有的话跟上它的拍子。正式运行时是 [DisplayFrameClock]。 */
interface DrivenBeat {
    /** 现在有没有。 */
    fun isDriven(): Boolean

    /** 等到离 [lastFrame] 至少 [minInterval] 的那一拍，和它一起刷新。 */
    suspend fun follow(lastFrame: Long, minInterval: Long): Long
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
 * 页面上有曲线在按屏幕的帧往左滚时，60 Hz 的这几路跟着曲线的拍子走，和它画在同一帧里：反正那一帧主线程要醒，
 * 各走各的反而会在两次滚动之间多画一帧。
 *
 * app 不在前台时同样停着。
 */
object TimerFrameClock : FrameClock {
    override suspend fun awaitFrame(): Long = awaitPacedFrame(NO_FRAME, MIN_FRAME_INTERVAL_NANOS)

    override suspend fun awaitPacedFrame(lastFrame: Long, minInterval: Long): Long {
        DisplayFrameClock.awaitForeground()
        if (minInterval <= SLOW_INTERVAL_NANOS && DisplayFrameClock.isDriven()) {
            return DisplayFrameClock.follow(lastFrame, minInterval)
        }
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

    /** 有几路一起刷新的拍子，最近的两拍。 */
    private class Shared(val newest: Long, val before: Long)

    /** 要记两拍：慢的那一路问「上次是不是和别人一起的」时，别人可能已经一起走到下一拍了。 */
    private val shared = AtomicReference(Shared(NO_FRAME, NO_FRAME))

    /**
     * 要隔 [minInterval] 的这一路，实际隔多久就可以刷新。
     *
     * 90 Hz 屏上 60 Hz 的那几路每两帧（22 ms）一拍。30 Hz 的波形等到第三帧时不在拍子上，等到第四帧一秒就只剩 22 次；
     * 所以上次是和别人一起刷新的，就提前一点，跟上它们的下一拍：屏幕没有多画，波形还更顺。
     * 60、120 Hz 屏上下一拍（17 ms）离得远，不受影响。
     */
    fun leastInterval(lastFrame: Long, minInterval: Long): Long {
        if (minInterval !in SKIPS_FRAMES_NANOS..SLOW_INTERVAL_NANOS) return minInterval
        val known = shared.get()
        return if (lastFrame == known.newest || lastFrame == known.before) minInterval - EARLY_NANOS else minInterval
    }

    /** 等到离 [lastFrame] 至少 [minInterval]（和别人一起刷新的可以提前，见 [leastInterval]）、又在拍子上的那一帧。 */
    suspend fun await(frames: FrameClock, lastFrame: Long, minInterval: Long): Long {
        var t = frames.awaitFrame()
        while (t - lastFrame < leastInterval(lastFrame, minInterval) || !claim(t)) t = frames.awaitFrame()
        return t
    }

    /** 帧 [t] 上能不能刷新：是这一拍，或者离这一拍够远（那它就是新的一拍）。醒晚了、帧已经过去的不拦。 */
    fun claim(t: Long): Boolean {
        while (true) {
            val beat = last.get()
            if (t == beat) share(t)
            if (t <= beat) return true
            if (t - beat < MIN_FRAME_INTERVAL_NANOS) return false
            if (last.compareAndSet(beat, t)) return true
        }
    }

    private fun share(t: Long) {
        while (true) {
            val known = shared.get()
            if (t <= known.newest || shared.compareAndSet(known, Shared(t, known.newest))) return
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

/** 慢节拍先睡到离目标还差这么多（比 60 Hz 的一帧长），再按帧等。 */
private const val SLEEP_MARGIN_NANOS = 20_000_000L

/** 每秒不到这么多次的节拍不和屏幕对齐，见 [DisplayFrameClock]。 */
internal const val TIMER_BELOW_HZ = 24

private val SLOW_INTERVAL_NANOS = minFrameIntervalNanos(TIMER_BELOW_HZ)

/** 跟着别人的拍子时最多提前这么久，见 [SharedBeat.leastInterval]。 */
private const val EARLY_NANOS = 9_500_000L

/** 两次刷新至少隔这么久时，中间一定有用不上的帧。 */
private const val SKIPS_FRAMES_NANOS = 20_000_000L

/** 这么久之内有人按屏幕的帧刷新过，就算正在走。比 30 Hz 的一拍长。 */
private const val DRIVEN_NANOS = 50_000_000L

/** 比最早能用的那一刻早这么多去等帧：留给线程醒来和登记回调的时间。 */
private const val FRAME_LEAD_NANOS = 5_000_000L

/**
 * 每帧最多发一次（且不超过 [maxHz]），发的总是最新值。
 *
 * - 来一个值时如果这一帧还没发过，立即发出（不额外等一帧）；然后等到下一帧。等的期间来的值只留最新一个，
 *   下一帧一到就发它。读数比帧快时每帧发一次；比帧慢时每条都发，一条不丢、不延迟。
 * - 最后一个值一定会发出去（不会因为合并而丢掉「停下来时的那一条」）。
 * - 上游没有新值时什么也不做，不占帧。
 * - 上游在自己的协程里逐条收（`conflate`），不会被慢的下游卡住；下游的计算每帧最多一次。
 *   上游和下游在两个协程里跑：两边如果要碰同一份可变状态，要自己加锁（见 [historySnapshots]）。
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
 * 页面上有曲线在按屏幕的帧往左滚时，和它画进同一帧；没有时来一个发一个，不等。
 *
 * [perFrame] 只对来得比拍子快的读数对得齐。来得比拍子慢的（麦克风一秒 50 帧）一到就立即发，落在哪一帧上是随意的：
 * 曲线滚一次画一帧，读数变一次又画一帧，90 Hz 的屏幕上本来一秒 45 帧就够，结果画了 80 帧。
 * 等的时候又来了新的，发最新的那个。
 */
fun <T> Flow<T>.onBeat(beat: DrivenBeat = DisplayFrameClock): Flow<T> {
    val upstream = this
    return flow {
        coroutineScope {
            val values = upstream.buffer(Channel.CONFLATED).produceIn(this)
            var lastFrame = NO_FRAME
            for (arrived in values) {
                var newest = arrived
                if (beat.isDriven()) {
                    lastFrame = beat.follow(lastFrame, MIN_FRAME_INTERVAL_NANOS)
                    values.tryReceive().onSuccess { newest = it }
                }
                emit(newest)
            }
        }
    }
}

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
