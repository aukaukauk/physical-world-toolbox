package dev.toolbox.feature.laserdistance

import dev.toolbox.core.catalog.TofSample
import dev.toolbox.core.catalog.TofValues
import kotlin.time.Duration.Companion.nanoseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest

/**
 * 逐条吃读数：挑出可信的，记住最近一次可信读数的时刻和测到过的最短距离。
 * 读数和取状态在传感器线程上，「重测最短」和锁定在主线程上，所以方法都加锁。
 */
class LaserTracker {
    private var lastReliableNanos: Long? = null
    private var heardNanos: Long? = null
    private val active = MutableStateFlow(false)
    private var previousMm: Float? = null
    private var shortest: Float? = null

    /** 锁定读数期间不更新最短：这时手机多半已经拿开了。 */
    @get:Synchronized
    @set:Synchronized
    var paused: Boolean = false
        set(value) {
            field = value
            previousMm = null
        }

    /** 测到过的最短距离（mm）；还没有为 null。 */
    @get:Synchronized
    val shortestMm: Float? get() = shortest

    /** 收一条读数，[sample] 为 null 表示解析不了。可信的返回距离（mm），不可信的返回 null。 */
    @Synchronized
    fun accept(sample: TofSample?, nanos: Long): Float? {
        if (!heardNanos.within(nanos)) previousMm = null
        heardNanos = nanos
        val mm = sample?.takeIf { it.reliable }?.distanceMm
        if (mm != null) {
            lastReliableNanos = nanos
            // 连续两条都到过才算：孤零零一条偏短的读数会一直留在「最短」里
            val before = previousMm
            if (before != null && !paused) {
                val both = maxOf(before, mm)
                shortest = minOf(shortest ?: both, both)
            }
        }
        previousMm = mm
        if (!active.value) active.value = true
        return mm
    }

    @Synchronized
    fun signal(nanos: Long): LaserSignal = when {
        lastReliableNanos.within(nanos) -> LaserSignal.OK
        heardNanos.within(nanos) -> LaserSignal.LOST
        else -> LaserSignal.WAITING
    }

    /**
     * 平滑停稳、传感器又没再发，就没有下一帧来检查信号。只等下一次可能过期的时刻，
     * 连续上报时不为每份读数重启定时器，完全断流后等新读数唤醒。
     */
    internal fun expiry(now: () -> Long = System::nanoTime): Flow<Unit> = flow {
        emit(Unit)
        while (true) {
            if (!active.value) active.first { it }
            val remaining = untilExpiry(now())
            if (remaining != null) delay(remaining.nanoseconds)
            if (signal(now()) != LaserSignal.OK) emit(Unit)
        }
    }

    @Synchronized
    private fun untilExpiry(now: Long): Long? {
        val start = lastReliableNanos?.takeIf { it.within(now) } ?: heardNanos?.takeIf { it.within(now) }
        if (start == null) {
            active.value = false
            return null
        }
        return TofValues.HOLD_NANOS - (now - start) + 1L
    }

    /**
     * [since] 时重新打开了传感器，到 [nanos] 还在等第一条可信的读数。和 [signal] 一样最多等 [TofValues.HOLD_NANOS]，
     * 再久就算测不到了。
     */
    @Synchronized
    fun awaitingAfter(since: Long, nanos: Long): Boolean =
        lastReliableNanos.let { it == null || it < since } && nanos - since <= TofValues.HOLD_NANOS

    @Synchronized
    fun resetShortest() {
        shortest = null
        previousMm = null
    }

    private fun Long?.within(nanos: Long): Boolean = this != null && nanos - this <= TofValues.HOLD_NANOS
}

/**
 * 锁定解除满 [TofValues.HOLD_NANOS] 以后换成 null。平时由新读数触发重新判断；重新打开的传感器要是一条读数都不来，
 * 就靠这一下，不然锁定时的距离会一直当成现在的写着。
 *
 * @param releasedAt 解除的时刻；还锁定着为 null。
 * @param now 和 [releasedAt] 同一个时钟。
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T : Any> Flow<T?>.droppedAfterRelease(now: () -> Long = System::nanoTime, releasedAt: (T) -> Long?): Flow<T?> =
    transformLatest { hold ->
        emit(hold)
        val released = hold?.let(releasedAt) ?: return@transformLatest
        delay((released + TofValues.HOLD_NANOS - now()).nanoseconds)
        emit(null)
    }

/** 现在有没有读数。 */
enum class LaserSignal {
    /** 传感器还没给过读数，或者停了。 */
    WAITING,

    /** 有可信的读数。 */
    OK,

    /** 传感器在报，但都不可信：太远，或者反光太弱。 */
    LOST,
}
