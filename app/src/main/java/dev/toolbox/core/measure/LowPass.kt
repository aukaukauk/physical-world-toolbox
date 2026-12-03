package dev.toolbox.core.measure

import kotlin.math.exp

/**
 * 按时间常数的一阶低通（指数平滑），用于读数文字和退路算法里的去抖。
 * 按真实时间间隔算系数，所以采样率变了（模拟器、省电模式）平滑程度不变。
 *
 * @param timeConstantSeconds 时间常数 τ：阶跃输入后经过 τ 走完 63%。
 */
class LowPass(private val timeConstantSeconds: Float) {
    private var state: FloatArray? = null
    private var lastNanos = 0L

    /** 当前平滑后的值；还没有输入时为 null。返回的是内部数组的拷贝。 */
    val value: FloatArray? get() = state?.copyOf()

    /**
     * 输入一条读数，返回平滑后的值（拷贝）。
     * 第一条、时间倒退、或间隔超过 1 秒（例如回到前台）时直接采用新读数，不和旧值混合。
     * 含 NaN / 无穷大的读数不进入状态（否则之后一直是 NaN）：有旧值时返回旧值，没有时原样返回，由下游判为无读数。
     */
    fun update(values: FloatArray, timestampNanos: Long): FloatArray {
        val prev = state
        if (values.any { !it.isFinite() }) return prev?.copyOf() ?: values.copyOf()
        val dt = (timestampNanos - lastNanos) / 1e9f
        lastNanos = timestampNanos
        if (prev == null || prev.size != values.size || dt <= 0f || dt > 1f) {
            state = values.copyOf()
            return values.copyOf()
        }
        val a = alpha(dt, timeConstantSeconds)
        for (i in prev.indices) prev[i] += (values[i] - prev[i]) * a
        return prev.copyOf()
    }

    fun reset() {
        state = null
    }

    companion object {
        /** 间隔 [dtSeconds]、时间常数 [tauSeconds] 时新读数所占的权重。τ ≤ 0 表示不平滑。 */
        fun alpha(dtSeconds: Float, tauSeconds: Float): Float =
            if (tauSeconds <= 0f) 1f else (1f - exp(-dtSeconds / tauSeconds)).coerceIn(0f, 1f)
    }
}

/** 角度的低通：沿最短路径平滑，跨过 0° / 360° 不会被拉向 180°。 */
class AngleLowPass(private val timeConstantSeconds: Float) {
    private var state: Float? = null
    private var lastNanos = 0L

    val value: Float? get() = state

    /** 非有限的输入不进入状态：有旧值时返回旧值，没有时原样返回。 */
    fun update(degrees: Float, timestampNanos: Long): Float {
        val prev = state
        if (!degrees.isFinite()) return prev ?: degrees
        val dt = (timestampNanos - lastNanos) / 1e9f
        lastNanos = timestampNanos
        val next = if (prev == null || dt <= 0f || dt > 1f) {
            AngleMath.normalize(degrees)
        } else {
            AngleMath.lerp(prev, degrees, LowPass.alpha(dt, timeConstantSeconds))
        }
        state = next
        return next
    }

    fun reset() {
        state = null
    }
}
