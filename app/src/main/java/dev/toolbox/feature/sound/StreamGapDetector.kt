package dev.toolbox.feature.sound

/**
 * 录音有没有断档：麦克风每帧的时间戳是读出来的时刻，会有抖动，但不会比「第一帧 + 已收到的采样数」早。
 * 取这个差的最小值当基准，某一帧比基准晚了超过 [toleranceNanos]，就是中间丢了数据（例如这边处理太慢、被系统挤掉）。
 */
class StreamGapDetector(private val toleranceNanos: Long = 60_000_000L) {
    private var base: Long? = null
    private var received = 0L

    /** 收到一帧。返回 false 表示这一帧之前丢了数据（调用方应从头再来）；之后从这一帧重新计。 */
    fun accept(timestampNanos: Long, samples: Int, sampleRate: Int): Boolean {
        val expectedOffset = received * 1_000_000_000L / sampleRate
        val skew = timestampNanos - expectedOffset
        val b = base
        received += samples
        if (b == null || skew < b) {
            base = skew
            return true
        }
        if (skew - b > toleranceNanos) {
            base = timestampNanos
            received = samples.toLong()
            return false
        }
        return true
    }

    fun reset() {
        base = null
        received = 0L
    }
}
