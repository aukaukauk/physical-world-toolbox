package dev.toolbox.core.audio

import kotlin.math.min

/** 最近 [size] 个采样的环形缓冲。只在建的时候分配内存；不是线程安全的。 */
internal class SampleRing(val size: Int) {
    private val buffer = FloatArray(size)
    private var pos = 0

    /** 缓冲里有多少个采样，最多 [size]。 */
    var filled = 0
        private set

    /** 接上一帧采样；比缓冲长时只留最后 [size] 个。 */
    fun push(samples: FloatArray) {
        var from = (samples.size - size).coerceAtLeast(0)
        var remaining = samples.size - from
        while (remaining > 0) {
            val chunk = min(remaining, size - pos)
            System.arraycopy(samples, from, buffer, pos, chunk)
            pos = (pos + chunk) % size
            filled = min(size, filled + chunk)
            from += chunk
            remaining -= chunk
        }
    }

    /** 按时间顺序（最旧的在前）拷到 [out] 开头，返回拷了多少个。 */
    fun copyTo(out: FloatArray): Int {
        // 没满时从 0 开始写，满了以后最旧的在 pos
        val oldest = if (filled < size) 0 else pos
        System.arraycopy(buffer, oldest, out, 0, filled - oldest)
        System.arraycopy(buffer, 0, out, filled - oldest, oldest)
        return filled
    }

    fun clear() {
        pos = 0
        filled = 0
    }
}
