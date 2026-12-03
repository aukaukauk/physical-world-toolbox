package dev.toolbox.feature.datasource

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 麦克风数据源页的计算：电平（dBFS）和波形抽取。纯函数，不依赖真实的麦克风，单元测试覆盖。
 *
 * 采样已归一化到 −1..1（见 `AudioFrame`），所以 0 dBFS 是满幅方波的均方根。
 * 满幅正弦波的均方根是 1/√2，约 −3.0 dBFS。
 */
object AudioLevelMath {

    /** 电平下限。全零的帧（静音、刚打开）返回它，而不是负无穷。 */
    const val FLOOR_DBFS = -120f

    /** 均方根。空数组返回 0。 */
    fun rms(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var sum = 0.0
        for (s in samples) sum += s.toDouble() * s
        return sqrt(sum / samples.size).toFloat()
    }

    /** 均方根换算成 dBFS，不低于 [FLOOR_DBFS]。 */
    fun dbfs(rms: Float): Float {
        if (rms <= 0f || rms.isNaN()) return FLOOR_DBFS
        return max(FLOOR_DBFS, (20.0 * log10(rms.toDouble())).toFloat())
    }

    /** 一帧的电平。 */
    fun levelDbfs(samples: FloatArray): Float = dbfs(rms(samples))

    /**
     * 滚动缓冲：把 [incoming] 接在 [buffer] 后面，只保留最后 [capacity] 个采样。返回新数组，不改参数。
     */
    fun appendRolling(buffer: FloatArray, incoming: FloatArray, capacity: Int): FloatArray {
        require(capacity > 0) { "capacity 必须大于 0" }
        val total = buffer.size + incoming.size
        if (total <= capacity) return buffer + incoming
        val out = FloatArray(capacity)
        if (incoming.size >= capacity) {
            incoming.copyInto(out, 0, incoming.size - capacity, incoming.size)
        } else {
            val keep = capacity - incoming.size
            buffer.copyInto(out, 0, buffer.size - keep, buffer.size)
            incoming.copyInto(out, keep)
        }
        return out
    }

    /**
     * 波形抽取：把采样均分成 [buckets] 段，每段取最小值和最大值，
     * 结果按 `[min0, max0, min1, max1, …]` 排列，长度是 2 × 段数。
     * 采样数少于段数时，段数降为采样数（每段一个采样）。空输入返回空数组。
     * 值裁到 −1..1，超出满幅的采样（个别机型会给）不会画出界。
     */
    fun minMaxEnvelope(samples: FloatArray, buckets: Int): FloatArray {
        require(buckets > 0) { "buckets 必须大于 0" }
        val n = samples.size
        if (n == 0) return FloatArray(0)
        val count = min(buckets, n)
        val out = FloatArray(count * 2)
        for (b in 0 until count) {
            val start = (b.toLong() * n / count).toInt()
            val end = ((b + 1).toLong() * n / count).toInt()
            var lo = Float.POSITIVE_INFINITY
            var hi = Float.NEGATIVE_INFINITY
            for (i in start until end) {
                val s = samples[i]
                if (s < lo) lo = s
                if (s > hi) hi = s
            }
            out[b * 2] = lo.coerceIn(-1f, 1f)
            out[b * 2 + 1] = hi.coerceIn(-1f, 1f)
        }
        return out
    }
}
