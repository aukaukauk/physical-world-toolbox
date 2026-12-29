package dev.toolbox.feature.datasource

import android.os.SystemClock
import dev.toolbox.core.source.DisplayFrameClock
import dev.toolbox.core.source.FrameClock
import dev.toolbox.core.source.HISTORY_BUCKETS
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.core.source.MAX_REFRESH_HZ
import dev.toolbox.core.source.MIN_FRAME_INTERVAL_NANOS
import dev.toolbox.core.source.NO_FRAME
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SpanHistory
import dev.toolbox.core.source.minFrameIntervalNanos
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 多久没有新读数就开始补点。连续上报的传感器两条读数之间远不到这么久，不会被补点。 */
private const val HOLD_AFTER_NANOS = 100_000_000L

/** 提前这么久开始按帧等，第一个补的点才落在刚满 [HOLD_AFTER_NANOS] 的那一帧上；比最慢的一帧长就行。 */
private const val WAKE_EARLY_NANOS = 40_000_000L

/** 补的点隔多远：60 Hz 的一帧。 */
private const val HOLD_STEP_NANOS = 1_000_000_000L / 60

/** 离上一个点超过这么久，中间缺的也补上。比最慢的一帧（45 Hz）长，每帧都来补的时候一次正好一个。 */
private const val HOLD_GAP_NANOS = 28_000_000L

/** 一屏全平以后再多等这么久，线左端的圆头也滚出了图。 */
private const val EDGE_NANOS = 500_000_000L

/** 读数变过的要再等这么久：纵轴慢慢收到位（`settleAutoRange`，时间常数 0.4 秒），收完画面才真的不动。 */
private const val AXIS_SETTLE_NANOS = 10_000_000_000L

/** 图表最长看多久，更早的点补了也没处看。 */
private val LONGEST_NANOS = HistorySpan.entries.maxOf { it.windowNanos }

/**
 * 把读数记进 [history]，按 [span] 选的那一段出快照，出法和 `recordInto` 一样；另外，读数停着的时候曲线照样往左滚。
 *
 * 「变化时才上报」的传感器读数不变时不会有新读数，而曲线的时间窗是按最新一个点算的（`ReadingChart`），曲线就会停住不动，
 * 看起来像卡死了。这里在 0.1 秒没有新读数以后，每出一份快照就照着上一条补一个点，平的一段就是「读数没变」，见 [HeldLine]。
 *
 * - 只给曲线的历史用，读数文字和实测采样率不经过这里。
 * - 整个一屏都是同一个数时，往左滚画面也不变：不补点、不出快照、不等帧，等到数变了再说，中间缺的点那时一次补齐。
 *   同一个数还在一条条来的，照样记，只是不去叫醒主线程。
 * - 读数在它来的那条线程上记，快照在主线程上取（[drawOn]）：曲线每一帧都要主线程来画，在帧回调里顺手抄一份就行，
 *   不用为每一帧再去叫醒别的线程。
 *
 * @param maxHz 再限一道快照的频率，分量很多（厂商私有的几十个数）时用。
 * @param now 读数用的那个时钟。第一条读数早于现在时按现在算：重新订阅先收到的是数据源重放的旧读数，照它原来的时间画，
 *   会在图外面。
 * @param frames 帧时钟；测试里换成虚拟时间。
 * @param nanoClock 单调时钟（纳秒），只用差值；测试里换成虚拟时间。
 */
internal fun Flow<SensorReading>.recordHeld(
    history: SpanHistory,
    span: Flow<HistorySpan>,
    maxHz: Int = MAX_REFRESH_HZ,
    now: () -> Long = SystemClock::elapsedRealtimeNanos,
    frames: FrameClock = DisplayFrameClock,
    drawOn: CoroutineContext = Dispatchers.Main.immediate,
    nanoClock: () -> Long = System::nanoTime,
): Flow<HistorySnapshot> {
    val upstream = this
    return channelFlow {
        val line = HeldLine(history, now, nanoClock)
        // 只用来把下面叫醒，有没有新东西要画看 line.version
        val fresh = Channel<Unit>(Channel.CONFLATED)
        // 画的那一边歇着，只有数变了才用叫它
        val asleep = AtomicBoolean()
        var delivered = 0L
        val snapshots = launch(drawOn) {
            span.collectLatest { s ->
                // 歇着的时候没补的点先补上，换过去第一眼就是现在的样子
                line.hold()
                val interval = minFrameIntervalNanos(minOf(maxHz, s.refreshHz))
                var lastFrame = NO_FRAME
                // 刚等到一帧：补的点只落在帧上，读数大约 0.1 秒一条的传感器不会时不时多出一个台阶
                var onFrame = false
                var shown = 0L
                // 歇着时画着的那一份：整屏都是同一个数，数不变就不用再画。没歇着是 null
                var still: HistorySnapshot? = null
                while (true) {
                    while (line.version == shown || (still != null && line.isFlat(s.windowNanos))) {
                        val wait = line.untilHold(s.windowNanos)
                        if (wait == HeldLine.FOREVER) {
                            asleep.set(true)
                            try {
                                fresh.receive()
                            } finally {
                                asleep.set(false)
                            }
                            onFrame = false
                        } else if (wait > WAKE_EARLY_NANOS) {
                            withTimeoutOrNull((wait - WAKE_EARLY_NANOS + 999_999L) / 1_000_000L) { fresh.receive() }
                            onFrame = false
                        } else if (!onFrame || !line.hold()) {
                            lastFrame = frames.awaitPacedFrame(lastFrame, interval)
                            onFrame = true
                        }
                    }
                    still?.let { rested ->
                        // 歇了一阵，数变了：先把原来那幅画挪到现在画一帧，下一帧再画变了的。图表的纵轴按数据的时间慢慢收，
                        // 时间要是一下子跳过去几十秒，这一段收的过程就没有了
                        val late = (history.latestNanos ?: 0L) - HOLD_STEP_NANOS - rested.endNanos
                        if (late > 0) {
                            send(rested.movedBy(late))
                            frames.awaitFrame()
                            // 重新起步，落在大家共用的拍子上
                            lastFrame = frames.awaitPacedFrame(NO_FRAME, MIN_FRAME_INTERVAL_NANOS)
                        }
                    }
                    shown = line.version
                    val picture = history.snapshot(s)
                    // 先抄再问：问的时候还平着，抄下来的那份一定也平
                    still = picture.takeIf { line.isFlat(s.windowNanos) }
                    send(picture)
                    delivered = shown
                    lastFrame = frames.awaitPacedFrame(lastFrame, interval)
                    onFrame = true
                }
            }
        }
        try {
            upstream.collect { r -> if (line.take(r) || !asleep.get()) fresh.trySend(Unit) }
        } finally {
            // 离开页面时也补到这一刻，回来以后断口就在离开的地方
            line.hold()
        }
        // 上游结束时，还在等帧的最后几条补发一份
        snapshots.cancelAndJoin()
        if (line.version > delivered) send(history.snapshot(span.first()))
    }
}

/** 同一幅画，整个往后挪 [nanos]：图的右边缘是最新的一个点，一起挪了以后画出来还是原样。 */
private fun HistorySnapshot.movedBy(nanos: Long): HistorySnapshot {
    val stride = axes + 1
    return HistorySnapshot(
        axes = axes,
        windowNanos = windowNanos,
        endNanos = endNanos + nanos,
        times = LongArray(size) { timeAt(it) + nanos },
        data = FloatArray(size * stride) { i ->
            val a = i % stride
            if (a < axes) valueAt(i / stride, a) else magnitudeAt(i / stride)
        },
    )
}

/**
 * 一路读数和照着它补的点，都从这里记进 [history]。纯计算，线程安全，单元测试覆盖。
 *
 * - 补的点数值照抄上一条，时间往后推实际过去的时长，和每秒 60 次一直在上报的读数一样密：按住图表看某一刻时，手指下面总有一个点。
 *   隔了很久才来补的，越早的点越稀，仍有每像素一个。
 * - 时间戳不会倒退：真读数的时间早于已经补出去的点时，按已补到的时间算（滚动历史遇到倒退会清空）。
 * - [history] 里已经有点时（页面从后台回来）先断开，再接着记。
 */
internal class HeldLine(
    private val history: SpanHistory,
    private val now: () -> Long,
    private val nanoClock: () -> Long,
) {
    /** 手里这条读数；还没有时为 null。 */
    private var held: FloatArray? = null
    private var receivedAt = 0L

    /** 手里这条记在什么时候，补的点从它往后推。 */
    private var heldNanos = 0L

    /** 已经记到什么时候。 */
    private var latest = history.latestNanos ?: Long.MIN_VALUE

    /** 从什么时候起一直是手里这几个数。 */
    private var flatSince = 0L

    /** 图上有过别的数（或者断开过）。 */
    private var varied = latest != Long.MIN_VALUE

    /** 记过几次；0 表示还什么都没有。 */
    @Volatile
    var version = if (varied) 1L else 0L
        private set

    init {
        history.breakLine()
    }

    /** 来了一条读数。返回画出来的数变没变；第一条也算变。 */
    @Synchronized
    fun take(reading: SensorReading): Boolean {
        val before = held
        val t = if (before == null) {
            maxOf(reading.timestampNanos, now(), latest)
        } else {
            // 停着的时候该补没补的点先补上，不然平的一段会画成一条斜线
            val until = heldNanos + (nanoClock() - receivedAt)
            if (until - maxOf(latest, heldNanos + HOLD_AFTER_NANOS) > HOLD_GAP_NANOS) fill(before, until - HOLD_STEP_NANOS / 2)
            maxOf(reading.timestampNanos, latest)
        }
        val changed = before == null || !same(before, reading.values)
        if (changed) {
            flatSince = t
            if (before != null) varied = true
        }
        held = reading.values
        receivedAt = nanoClock()
        heldNanos = t
        add(t, reading.values)
        return changed
    }

    /** 读数停了 0.1 秒以上时照着它补到这一刻。返回补了没有。 */
    @Synchronized
    fun hold(): Boolean {
        val values = held ?: return false
        val idle = nanoClock() - receivedAt
        if (idle < HOLD_AFTER_NANOS || heldNanos + idle <= latest) return false
        fill(values, heldNanos + idle)
        return true
    }

    /**
     * 再过多久没有新读数就该补点（纳秒），不大于 0 是现在就补。还没有读数、或者补了画面也不变（[isFlat]）时是 [FOREVER]。
     */
    @Synchronized
    fun untilHold(windowNanos: Long): Long =
        if (held == null || isFlat(windowNanos)) FOREVER else HOLD_AFTER_NANOS - (nanoClock() - receivedAt)

    /** 看 [windowNanos] 这么长时，整屏已经是同一个数、纵轴也收到位了：接着往左滚，画出来还是这个样子。 */
    @Synchronized
    fun isFlat(windowNanos: Long): Boolean =
        held != null && latest - flatSince >= windowNanos + if (varied) AXIS_SETTLE_NANOS else EDGE_NANOS

    private fun fill(values: FloatArray, until: Long) {
        // 第一个补的点在刚停满 0.1 秒的时候
        var t = maxOf(latest, heldNanos + HOLD_AFTER_NANOS - HOLD_STEP_NANOS, until - LONGEST_NANOS)
        while (until - t > HOLD_GAP_NANOS) {
            t += maxOf(HOLD_STEP_NANOS, (until - t) / HISTORY_BUCKETS)
            add(t, values)
        }
        add(until, values)
    }

    private fun add(t: Long, values: FloatArray) {
        history.add(t, values)
        latest = t
        version++
    }

    /** 只比画得出来的那几个分量。 */
    private fun same(a: FloatArray, b: FloatArray): Boolean {
        for (i in 0 until history.axes) {
            val x = if (i < a.size) a[i] else Float.NaN
            val y = if (i < b.size) b[i] else Float.NaN
            if (x != y && !(x.isNaN() && y.isNaN())) return false
        }
        return true
    }

    companion object {
        const val FOREVER = Long.MAX_VALUE
    }
}
