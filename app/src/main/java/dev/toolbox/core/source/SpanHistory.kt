package dev.toolbox.core.source

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 数据源页的图表能看多长一段。
 *
 * @property windowNanos 时间窗。
 * @property refreshHz 快照每秒最多出几份。窗口越长，曲线一秒里往左走的距离越短，不用每帧都抄一份。
 */
enum class HistorySpan(val windowNanos: Long, val refreshHz: Int) {
    TEN_SECONDS(HISTORY_WINDOW_NANOS, MAX_REFRESH_HZ),
    ONE_MINUTE(60_000_000_000L, 30),
    TEN_MINUTES(600_000_000_000L, 10),
}

/**
 * 同一路读数同时记三段历史（[HistorySpan]）：每段各自按格抽稀，点数一样多，切换时不用从头积累。
 *
 * 由页面的 ViewModel 持有，不跟着订阅走：页面退到后台再回来，之前那一段还在，中间断开不连线（[breakLine]）。
 * 线程安全。
 */
class SpanHistory private constructor(val axes: Int, spans: List<HistorySpan>) {
    constructor(axes: Int) : this(axes, HistorySpan.entries)

    companion object {
        /** 分量逐行显示时固定只画十秒，没有时间窗开关。录制和导出有各自的缓冲。 */
        fun tenSeconds(axes: Int) = SpanHistory(axes, listOf(HistorySpan.TEN_SECONDS))
    }

    private val histories = Array(spans.size) { RollingHistory(axes, spans[it].windowNanos) }
    private var active: RollingHistory? = null

    val latestNanos: Long? @Synchronized get() = histories.first().latestNanos

    @Synchronized
    fun add(timestampNanos: Long, values: FloatArray) = histories.forEach { it.add(timestampNanos, values) }

    /** 见 [RollingHistory.breakLine]。 */
    @Synchronized
    fun breakLine() = histories.forEach { it.breakLine() }

    @Synchronized
    fun snapshot(span: HistorySpan): HistorySnapshot {
        val history = histories[span.ordinal]
        if (active !== history) {
            active?.dropCache()
            active = history
        }
        return history.snapshot()
    }
}

/**
 * 把读数记进 [history]，按 [span] 选的那一段出快照：第一条读数、换了一段时立即出一份，之后按那一段的
 * [HistorySpan.refreshHz] 出。写和取快照在两个协程里，读数再快也不会等画面。
 *
 * [history] 里已经有点时（页面从后台回来）先断开，再接着记；数据源重放的旧读数不再记一遍。
 *
 * @param maxHz 再限一道快照的频率，分量很多（厂商私有的几十个数）时用。
 * @param clock 等帧的办法，测试里换成虚拟时间。
 */
fun Flow<SensorReading>.recordInto(
    history: SpanHistory,
    span: Flow<HistorySpan>,
    maxHz: Int = MAX_REFRESH_HZ,
    clock: FrameClock = DisplayFrameClock,
): Flow<HistorySnapshot> {
    val upstream = this
    return channelFlow {
        val before = history.latestNanos
        history.breakLine()
        // 记过几次；0 表示还什么都没有，不出快照
        val version = MutableStateFlow(if (before == null) 0L else 1L)
        var delivered = 0L
        val snapshots = launch {
            span.collectLatest { s ->
                version.filter { it > 0 }.perFrame(clock, minOf(maxHz, s.refreshHz)).collect { v ->
                    send(history.snapshot(s))
                    delivered = v
                }
            }
        }
        upstream.collect { r ->
            if (before != null && r.timestampNanos <= before) return@collect
            history.add(r.timestampNanos, r.values)
            version.value += 1
        }
        // 上游结束时，还在等帧的最后几条补发一份
        snapshots.cancelAndJoin()
        if (version.value > delivered) send(history.snapshot(span.first()))
    }
}
