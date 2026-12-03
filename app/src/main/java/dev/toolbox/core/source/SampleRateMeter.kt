package dev.toolbox.core.source

/**
 * 实测采样率：用最近一段时间内读数的时间戳估算每秒多少条。
 *
 * 只保留最近 [windowNanos] 之内、最多 [capacity] 条时间戳。窗口里少于两条时返回 null
 * （例如光线、接近这类「变了才报」的传感器在读数不变时）。纯计算，不碰 Android API，便于单元测试。
 */
class SampleRateMeter(
    private val windowNanos: Long = 1_000_000_000L,
    private val capacity: Int = 512,
) {
    private val stamps = LongArray(capacity)
    private var head = 0 // 最早一条的位置
    private var size = 0

    /** 记录一条读数的时间戳（纳秒），返回当前估算的采样率（Hz）。 */
    fun onSample(timestampNanos: Long): Float? {
        if (size > 0) {
            val latest = stamps[(head + size - 1) % capacity]
            // 时间倒退（传感器重新注册、时钟基准变化）：从头算
            if (timestampNanos < latest) reset()
        }
        if (size == capacity) {
            head = (head + 1) % capacity
            size--
        }
        stamps[(head + size) % capacity] = timestampNanos
        size++
        while (size > 1 && timestampNanos - stamps[head] > windowNanos) {
            head = (head + 1) % capacity
            size--
        }
        return rate()
    }

    fun rate(): Float? {
        if (size < 2) return null
        val first = stamps[head]
        val last = stamps[(head + size - 1) % capacity]
        val span = last - first
        if (span <= 0) return null
        return ((size - 1) * 1e9 / span).toFloat()
    }

    fun reset() {
        head = 0
        size = 0
    }
}
