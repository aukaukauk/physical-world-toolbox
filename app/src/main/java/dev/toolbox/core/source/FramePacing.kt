package dev.toolbox.core.source

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow

/*
 * 界面刷新的统一节拍：每个显示帧最多一次，且不超过 [MAX_REFRESH_HZ]。
 *
 * 传感器按约 120 Hz 注册（[SENSOR_PERIOD_MICROS]），实际可能更快一些（硬件按自己支持的档位取整），几个传感器
 * 加起来就更多；屏幕每秒画 60–120 帧。读数文字、气泡、表盘、曲线快照都只需要「每帧最新的那一条」，所以在做任何
 * 要花时间的事（拼界面状态、复制历史快照、建 Map）之前先用 [perFrame] 合并：上游照常逐条收，下游每帧最多算一次。
 * 不要再在各页面里写 `sample(200)` 这类固定间隔。
 */

/** 传感器采样和界面刷新的上限：120 Hz（目标机型的屏幕就是 120 Hz）。 */
const val MAX_REFRESH_HZ: Int = 120

/**
 * 两次刷新之间至少隔多久：120 Hz 一帧的 90%（7.5 ms）。留 10% 是给 120 Hz 屏幕的帧时间抖动，免得偶尔丢一帧；
 * 144 Hz 屏幕一帧 6.9 ms，不够这么久，就隔一帧刷新一次（72 Hz，间隔均匀）。
 */
const val MIN_FRAME_INTERVAL_NANOS: Long = 1_000_000_000L / MAX_REFRESH_HZ * 9 / 10

/** 等下一帧的办法。正式运行时是屏幕的 vsync（[DisplayFrameClock]）；单元测试换成虚拟时间。 */
fun interface FrameClock {
    /** 挂起到下一帧开始，返回帧时间（纳秒）。 */
    suspend fun awaitFrame(): Long
}

/**
 * 屏幕的帧：主线程 `Choreographer` 的 vsync 回调（`kotlinx.coroutines.android.awaitFrame`）。
 * 帧率跟着屏幕走（60 / 90 / 120 Hz），屏幕降频或熄灭时也跟着慢下来、停下来。可以在任何线程上等。
 */
object DisplayFrameClock : FrameClock {
    override suspend fun awaitFrame(): Long = kotlinx.coroutines.android.awaitFrame()
}

/** 等到离 [lastFrame] 至少 [MIN_FRAME_INTERVAL_NANOS] 的那一帧，返回它的帧时间。 */
private suspend fun FrameClock.awaitPacedFrame(lastFrame: Long): Long {
    var t = awaitFrame()
    while (t - lastFrame < MIN_FRAME_INTERVAL_NANOS) t = awaitFrame()
    return t
}

/**
 * 每帧最多发一次（且不超过 [MAX_REFRESH_HZ]），发的总是最新值。
 *
 * - 来一个值时如果这一帧还没发过，立即发出（不额外等一帧）；然后等到下一帧。等的期间来的值只留最新一个，
 *   下一帧一到就发它。读数比帧快时每帧发一次；比帧慢时每条都发，一条不丢、不延迟。
 * - 最后一个值一定会发出去（不会因为合并而丢掉「停下来时的那一条」）。
 * - 上游没有新值时什么也不做，不占帧。
 * - 上游在自己的协程里逐条收（`conflate`），不会被慢的下游卡住；下游的计算每帧最多一次。
 *   上游和下游在两个协程里跑：两边如果要碰同一份可变状态，要自己加锁（见 [historySnapshots]）。
 */
fun <T> Flow<T>.perFrame(clock: FrameClock = DisplayFrameClock): Flow<T> {
    val upstream = this
    return flow {
        // 每个收集者自己记上一次的帧
        var lastFrame = NO_FRAME
        upstream.conflate().collect { value ->
            emit(value)
            lastFrame = clock.awaitPacedFrame(lastFrame)
        }
    }
}

/** 「还没有上一帧」：离任何帧时间都足够远，减法也不会溢出。 */
private const val NO_FRAME = Long.MIN_VALUE / 2

/**
 * 每帧发一次帧时间（同样不超过 [MAX_REFRESH_HZ]）。给不靠新读数推动、但随时间变化的值用：测光表的时间加权平均、
 * 数据源曲线在读数不变时往左滚。收集期间一直按帧醒来，只在页面可见时收集（`stateInScreen` 会在没人看时停掉）。
 */
fun frameTicks(clock: FrameClock = DisplayFrameClock): Flow<Long> = flow {
    var lastFrame = NO_FRAME
    while (true) {
        lastFrame = clock.awaitPacedFrame(lastFrame)
        emit(lastFrame)
    }
}
