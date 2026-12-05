package dev.toolbox.feature.carperf

import kotlin.math.abs

/**
 * 手机在支架上的姿态：车平稳时重力在机身坐标里的向量 `gRef`（m/s²，静止时长度约 9.8）。
 *
 * 每两次定位之间把原始加速度求平均；这一秒算「平稳」才并入（权重 0.5 的指数平均）。平稳 = 前后两次速度都低于
 * [STILL_SPEED]，或者速度变化率低于 [MAX_SPEED_RATE]、两次都有方向角而且方向变化率低于 [MAX_TURN_RATE]
 * （直线匀速）。攒够 [NEEDED_SECONDS] 个平稳秒才有效。
 *
 * 不用系统的重力或线性加速度：持续几秒的 0.3–0.5 g 会不会被系统的重力估计吃掉一部分，各厂商不一样。
 * 车平稳时加速度计的平均值就是重力，不依赖这一点。
 *
 * 不线程安全，由 [PerfEngine] 在锁里调用。
 */
internal class GravityReference {

    private val times = LongArray(CAPACITY)
    private val xs = FloatArray(CAPACITY)
    private val ys = FloatArray(CAPACITY)
    private val zs = FloatArray(CAPACITY)
    private var head = 0
    private var size = 0

    private var previous: FixPoint? = null
    private var reference: DoubleArray? = null
    private var steadySeconds = 0

    private class FixPoint(val nanos: Long, val speed: Double?, val bearing: Double?)

    /** 攒够平稳秒了。 */
    val valid: Boolean get() = reference != null && steadySeconds >= NEEDED_SECONDS

    /** 有效时的 `gRef`（拷贝）；还没攒够为 null。 */
    val vector: DoubleArray? get() = if (valid) reference?.copyOf() else null

    /** 已经并入的平稳秒数。 */
    val steadyCount: Int get() = steadySeconds

    fun onAccel(nanos: Long, x: Float, y: Float, z: Float) {
        if (size > 0 && nanos < times[(head - 1 + CAPACITY) % CAPACITY]) {
            // 时间倒退：之前攒的样本不能再和新的比
            head = 0
            size = 0
        }
        times[head] = nanos
        xs[head] = x
        ys[head] = y
        zs[head] = z
        head = (head + 1) % CAPACITY
        if (size < CAPACITY) size++
    }

    /**
     * 来了一次定位：判断它和上一次之间这一段平不平稳，平稳就并入。
     *
     * @return 这一段的平均方向和 `gRef` 差了 [MOVED_DEGREES] 以上（支架动过）：`gRef` 换成新的、重新计数。
     *   调用方要清掉已知的车头方向。
     */
    fun onFix(nanos: Long, speed: Double?, bearing: Double?): Boolean {
        val p = previous
        previous = FixPoint(nanos, speed, bearing)
        if (p == null) return false
        val dtNanos = nanos - p.nanos
        if (dtNanos <= 0 || dtNanos > MAX_INTERVAL_NANOS) return false
        if (!steady(p, speed, bearing, dtNanos / 1e9)) return false
        val mean = meanBetween(p.nanos, nanos) ?: return false
        val ref = reference
        if (ref == null) {
            reference = mean
            steadySeconds = 1
            return false
        }
        if (PerfMath.angleDegrees(ref, mean) > MOVED_DEGREES) {
            reference = mean
            steadySeconds = 1
            return true
        }
        for (i in 0..2) ref[i] = ref[i] * (1 - WEIGHT) + mean[i] * WEIGHT
        steadySeconds++
        return false
    }

    fun reset() {
        head = 0
        size = 0
        previous = null
        reference = null
        steadySeconds = 0
    }

    private fun steady(p: FixPoint, speed: Double?, bearing: Double?, dtSeconds: Double): Boolean {
        val v0 = p.speed ?: return false
        val v1 = speed ?: return false
        if (v0 < STILL_SPEED && v1 < STILL_SPEED) return true
        if (abs(v1 - v0) / dtSeconds >= MAX_SPEED_RATE) return false
        val b0 = p.bearing ?: return false
        val b1 = bearing ?: return false
        return abs(bearingDifference(b0, b1)) / dtSeconds < MAX_TURN_RATE
    }

    /** `(from, to]` 里样本的平均；太少时为 null。 */
    private fun meanBetween(from: Long, to: Long): DoubleArray? {
        var sx = 0.0
        var sy = 0.0
        var sz = 0.0
        var n = 0
        for (k in 0 until size) {
            val i = (head - 1 - k + 2 * CAPACITY) % CAPACITY
            val t = times[i]
            if (t <= from) break
            if (t > to) continue
            sx += xs[i]
            sy += ys[i]
            sz += zs[i]
            n++
        }
        if (n < MIN_SAMPLES) return null
        return doubleArrayOf(sx / n, sy / n, sz / n)
    }

    companion object {
        /** 前后两次都低于它（m/s）算停着。 */
        const val STILL_SPEED = 0.5

        /** 直线匀速：速度变化率低于它（m/s²）。待真机定。 */
        const val MAX_SPEED_RATE = 0.3

        /** 直线匀速：方向变化率低于它（度 / 秒）。待真机定。 */
        const val MAX_TURN_RATE = 2.0

        /** 新的一秒在指数平均里的权重。 */
        const val WEIGHT = 0.5

        /** 攒够这么多平稳秒才有效。 */
        const val NEEDED_SECONDS = 2

        /** 新的一秒和 `gRef` 差这么多度：支架动过了。 */
        const val MOVED_DEGREES = 5.0

        /** 两次定位隔得比这久（纳秒）就不算这一段。 */
        const val MAX_INTERVAL_NANOS = 2_500_000_000L

        /** 一段里少于这么多样本不算（加速度计停了）。 */
        const val MIN_SAMPLES = 10

        /** 留最近这么多条原始样本：60 Hz 时约 17 秒，别的页面要更快时也够两次定位之间用。 */
        private const val CAPACITY = 1024

        /** 两个方向角之差（度），落在 −180..180。 */
        fun bearingDifference(from: Double, to: Double): Double {
            var d = (to - from) % 360.0
            if (d > 180.0) d -= 360.0
            if (d < -180.0) d += 360.0
            return d
        }
    }
}
