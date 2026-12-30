package dev.toolbox.core.record

/**
 * 每 [intervalNanos] 最多放行一次，时间戳是读数自带的（`elapsedRealtimeNanos`）。没有比上一次放行的新（重放的旧读数）时不放行。
 * 一个读数流一份，在同一个线程上按顺序调用；开始新的一次录制时 [reset]，第一条读数一定放行。
 */
class RowThrottle(private val intervalNanos: Long) {
    private var last: Long? = null

    fun reset() {
        last = null
    }

    fun tryPass(timestampNanos: Long): Boolean {
        val previous = last
        if (previous != null && timestampNanos - previous < intervalNanos) return false
        last = timestampNanos
        return true
    }
}

/** 传感器、麦克风这类快的数据源，每秒最多录约 100 行：两行至少隔 10 ms。 */
const val FAST_ROW_INTERVAL_NANOS: Long = 10_000_000L
