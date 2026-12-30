package dev.toolbox.core.record

/**
 * 每 [intervalNanos] 最多收一行。读数自带时间戳，重放的旧帧不能顶掉本次录制的第一行。
 * 一个读数流一份，在读数线程上按顺序调用。
 */
internal class RowThrottle(private val intervalNanos: Long) {
    private var last: Long? = null
    private var origin: Long? = null

    fun reset() {
        last = null
        origin = null
    }

    /** 同一个收集器可能跨过多次开始和停止，中间未必见过未录制时的读数。 */
    fun tryPass(timestampNanos: Long, startedAtNanos: Long): Boolean {
        if (timestampNanos < startedAtNanos) return false
        if (origin != startedAtNanos) {
            last = null
            origin = startedAtNanos
        }
        return tryPass(timestampNanos)
    }

    /** 连续采样，或上游已按录制会话创建收集器并过滤重放。 */
    fun tryPass(timestampNanos: Long): Boolean {
        val previous = last
        if (previous != null && timestampNanos - previous < intervalNanos) return false
        last = timestampNanos
        return true
    }
}
