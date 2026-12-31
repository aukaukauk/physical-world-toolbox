package dev.toolbox.feature.gmeter

import dev.toolbox.core.record.FAST_ROW_INTERVAL_NANOS
import dev.toolbox.core.record.RowThrottle
import kotlin.math.abs

/**
 * 加速度计比录的快（约 200 条对 100 行）：两行之间收到的几条里，留合成加速度离 1 g 最远的那条，照原样写，磕一下的尖峰不会漏。
 * 时刻也是那一条自己的，所以一行比一行晚。在一条线程上按顺序调用。
 */
internal class PeakRows(private val write: (row: DoubleArray, timestampNanos: Long) -> Unit) {
    private val throttle = RowThrottle(FAST_ROW_INTERVAL_NANOS)
    private var next = DoubleArray(GMeterRecording.COLUMNS.size)
    private var kept = DoubleArray(GMeterRecording.COLUMNS.size)
    private var keptNanos = 0L
    private var keptPeak = NOTHING

    fun reset() {
        throttle.reset()
        keptPeak = NOTHING
    }

    /** 下一条读数，[fill] 把它写成一行。 */
    fun add(timestampNanos: Long, fill: (DoubleArray) -> Unit) {
        fill(next)
        val total = next[GMeterRecording.TOTAL]
        // 读数不全的一条也占一行，但比任何有数的都靠后
        val peak = if (total.isNaN()) 0.0 else abs(total - 1)
        if (peak > keptPeak) {
            next = kept.also { kept = next }
            keptPeak = peak
            keptNanos = timestampNanos
        }
        if (!throttle.tryPass(timestampNanos)) return
        write(kept, keptNanos)
        keptPeak = NOTHING
    }

    private companion object {
        const val NOTHING = -1.0
    }
}
