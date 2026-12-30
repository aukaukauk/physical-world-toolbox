package dev.toolbox.feature.datasource

import dev.toolbox.core.source.FrameClock
import dev.toolbox.core.source.LIST_REFRESH_HZ
import dev.toolbox.core.source.TimerFrameClock
import dev.toolbox.core.source.minFrameIntervalNanos
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/**
 * 一屏读数里的一格。
 *
 * @property readings 这一格的读数，一条条来；null 是这会儿没有读数（没连上、测不出来）。
 * @param show 一条读数要显示成什么，返回 null 也是没有读数。轮到刷新时才算，只算最新的那一条。
 */
internal class ReadingSlot<K, T : Any, V : Any>(val key: K, val readings: Flow<T?>, private val show: (T) -> V?) {
    /** [reading] 是从 [readings] 里来的一条。 */
    @Suppress("UNCHECKED_CAST")
    fun shown(reading: Any): V? = show(reading as T)
}

/**
 * 一屏很多读数的页面（首页、厂商私有传感器的清单）用：各格的读数合成一份「现在各是多少」，还没有读数的格子不在里面。
 *
 * - 先发一份空的。第一条读数来了立即发，之后每秒最多 [LIST_REFRESH_HZ]（10）次，发的总是最新的，最后一条不会丢。
 * - 二三十个传感器错开着来，一秒几百条：来一条只记下来，轮到刷新时每一格才把最新的一条换算一次。
 * - 全部格子合用一个定时，不等屏幕的帧：几个数字不用和画面对齐，不必为它每一帧叫醒主线程。
 * - 每一格都和上一份一样（[same]）时不发。没变的格子给的还是原来那个对象。
 *
 * @param clock 两次刷新之间怎么等；测试里换成虚拟时间。
 * @param nanoClock 单调时钟（纳秒），和 [clock] 同一个基准。
 * @param same 某一格的两个值，显示出来是不是一样。
 */
internal fun <K, V : Any> latestReadings(
    slots: List<ReadingSlot<K, *, V>>,
    clock: FrameClock = TimerFrameClock,
    nanoClock: () -> Long = System::nanoTime,
    same: (key: K, old: V, new: V) -> Boolean = { _, old, new -> old == new },
): Flow<Map<K, V>> = flow {
    emit(emptyMap())
    val board = ReadingBoard(slots, same)
    val interval = minFrameIntervalNanos(LIST_REFRESH_HZ)
    var last = nanoClock()
    // 通道只传刷新通知。上一条还没被接走时，保留它就够了，实际数据仍由 refresh 逐格取最新值。
    channelFlow<Unit> {
        slots.forEachIndexed { i, slot ->
            launch { slot.readings.collect { if (board.put(i, it)) trySend(Unit) } }
        }
    }.buffer(1, BufferOverflow.DROP_LATEST).collect {
        board.refresh()?.let { emit(it) }
        last = clock.awaitPacedFrame(last, interval)
    }
}

/** 各格手里最新的一条，和上一份发出去的样子。 */
private class ReadingBoard<K, V : Any>(
    private val slots: List<ReadingSlot<K, *, V>>,
    private val same: (K, V, V) -> Boolean,
) {
    // 各格可能在不同的线程上收，这里只换一个引用；换算都在刷新的那个协程里
    private val latest = AtomicReferenceArray<Any?>(slots.size)
    private val taken = arrayOfNulls<Any>(slots.size)
    private val shown = LinkedHashMap<K, V>()

    /** 第 [i] 格来了一条。还是手里那一条（或者还是没有）时返回 false。 */
    fun put(i: Int, reading: Any?): Boolean = latest.getAndSet(i, reading) !== reading

    /** 把新来的几条换算出来；和上一份没有区别时返回 null。 */
    fun refresh(): Map<K, V>? {
        var changed = false
        slots.forEachIndexed { i, slot ->
            val reading = latest.get(i)
            if (reading === taken[i]) return@forEachIndexed
            taken[i] = reading
            val value = if (reading == null) null else slot.shown(reading)
            val old = shown[slot.key]
            if (value == null) {
                if (old != null) {
                    shown.remove(slot.key)
                    changed = true
                }
            } else if (old == null || !same(slot.key, old, value)) {
                shown[slot.key] = value
                changed = true
            }
        }
        return if (changed) shown.toMap() else null
    }
}
