package dev.toolbox.core.measure

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.expm1
import kotlin.math.floor
import kotlin.math.ln1p

/**
 * 平滑后的量随时间怎么走（不可变）。
 *
 * ViewModel 每次刷新（≤ 60 Hz）给出一份，界面在之后的每个显示帧用 [at] 求值：两份之间输入不变，滤波器接下来会怎么走
 * 就怎么画。120 Hz 的屏幕上气泡、表盘、游标每帧都在动，不会 60 Hz 一顿一顿，也不另加过渡、不多一点滞后。
 */
interface Trajectory<out T> {
    /**
     * [nanos] 时刻的值。时间和帧时间同一个时钟（`System.nanoTime()` 的基准，Choreographer 的帧时间就是它）；
     * 早于这份状态的时刻按这份状态的时刻算。
     */
    fun at(nanos: Long): T

    /** 到 [nanos] 时已经停稳（离最后一条读数不到容差），之后不用再按帧求值。 */
    fun isSettled(nanos: Long): Boolean

    companion object {
        /** 不动的值：锁定的读数、预览。 */
        fun <T> constant(value: T): Trajectory<T> = ConstantTrajectory(value)
    }
}

private data class ConstantTrajectory<T>(private val value: T) : Trajectory<T> {
    override fun at(nanos: Long): T = value
    override fun isSettled(nanos: Long): Boolean = true
}

/** 轨迹上的每个值换算一下（重力向量 → 气泡位置、磁北 → 真北）。停没停稳跟着原轨迹。 */
fun <A, B> Trajectory<A>.map(transform: (A) -> B): Trajectory<B> = MappedTrajectory(this, transform)

private class MappedTrajectory<A, B>(
    private val source: Trajectory<A>,
    private val transform: (A) -> B,
) : Trajectory<B> {
    override fun at(nanos: Long): B = transform(source.at(nanos))
    override fun isSettled(nanos: Long): Boolean = source.isSettled(nanos)
}

/** 在哪种尺度上滤。 */
sealed interface FilterScale {
    /** 读数本身。 */
    data object Linear : FilterScale

    /**
     * ln(1 + x)：照度这种从 0 到十万、噪声大致和读数成比例的量。在这个尺度上「每秒变了多少」是相对变化，
     * 同一组参数在暗处和阳光下都合适。负数按 0 算。
     */
    data object Log : FilterScale

    /** 周期量（角度）：沿最短路径滤，359° 到 1° 是转 2°，不会绕一大圈；输出归一化到 [0, period)。 */
    data class Circular(val period: Float) : FilterScale {
        init {
            require(period > 0f) { "周期必须为正" }
        }
    }
}

/**
 * One Euro 滤波器（Casiez、Roussel、Vogel，CHI 2012）的参数。
 *
 * 一阶低通，截止频率随变化速度升高：fc = [minCutoffHz] + [beta] × |平滑后的变化速度|。
 * 静止时 fc = [minCutoffHz]，滤得狠，数字不跳；动得快时 fc 升高，滞后变小，跟手。
 *
 * 调法（论文的办法）：先令 beta = 0，把 [minCutoffHz] 调到静止时不抖、放下手机后停稳得也不慢；再加大 [beta]，
 * 直到正常速度转动时看不出滞后。静止时噪声 σ 本身会让估计的速度在 2π × [dCutoffHz] × σ / 秒上下（1 Hz 时约 6σ），
 * 所以 beta × 6σ 要远小于 [minCutoffHz]，不然噪声自己就把截止频率抬起来了。各种读数的取值见 [Smoothing]。
 *
 * @property minCutoffHz 静止时的截止频率（Hz）。时间常数是 1 / (2π fc)：1 Hz 约 0.16 s，0.5 Hz 约 0.32 s。
 * @property beta 速度每多一个单位（滤波尺度上的单位 / 秒），截止频率多多少 Hz。
 * @property dCutoffHz 估计变化速度时的低通截止频率（Hz）。论文和参考实现都用 1 Hz。
 * @property scale 在哪种尺度上滤（线性、对数、周期）。速度和 [settleTolerance] 都按这个尺度算。
 * @property settleTolerance 输出离最后一条读数不到这么多（滤波尺度上的单位）就算停稳，不再按帧补算。
 *   取比显示的最后一位小一两个数量级的值。
 */
data class OneEuroParams(
    val minCutoffHz: Float,
    val beta: Float,
    val dCutoffHz: Float = 1f,
    val scale: FilterScale = FilterScale.Linear,
    val settleTolerance: Float,
) {
    init {
        require(minCutoffHz > 0f) { "最低截止频率必须为正" }
        require(beta >= 0f) { "beta 不能为负" }
        require(dCutoffHz > 0f) { "速度的截止频率必须为正" }
        require(settleTolerance > 0f) { "停稳的容差必须为正" }
    }
}

/**
 * One Euro 滤波器在某一时刻的状态（不可变），同时是一条 [Trajectory]：输入保持不变时，之后任意时刻的输出有解析解。
 *
 * **连续时间的写法**：读数按「零阶保持」看待，一条读数从到达起一直有效到下一条。两条读数之间输出按
 * dy/dt = −2π fc(t) (y − x) 走，变化速度的估计按 1 / (2π dCutoff) 的时间常数衰减，两者都有闭式解；来一条新读数时
 * 速度估计跳 2π dCutoff × Δx（离散写法里「差分再低通」在采样很密时的极限），输出本身连续、不跳。这样：
 *
 * - 结果和采样率无关：60 Hz、200 Hz、「变了才报」的几 Hz 都是同一条曲线，换了传感器不用重调参数；
 * - 读数停下来（「变了才报」的光线传感器）时输出照样按时间走到最后一条读数，不会停在半路；
 * - 界面可以在任意显示帧上求值（[at]），两条读数之间也是平滑的。
 *
 * 时间戳用读数到达时的单调时钟（和帧时间同一个基准），不用传感器的事件时间：两者基准不一定一样。
 */
class OneEuroState private constructor(
    val params: OneEuroParams,
    /** 滤波尺度上的输出（周期量是展开后的连续值）。 */
    private val y: Double,
    /** 平滑后的变化速度（滤波尺度上的单位 / 秒），带符号。 */
    private val dx: Double,
    /** 最后一条读数（滤波尺度；周期量展开到和 [y] 连续）。 */
    private val held: Double,
    /** 这份状态的时刻（纳秒）。 */
    val timeNanos: Long,
) : Trajectory<Float> {

    /** 这份状态时刻的输出（读数单位）。 */
    val value: Float get() = toReading(y)

    /** 最后一条读数（读数单位）。 */
    val input: Float get() = toReading(held)

    /** 平滑后的变化速度（滤波尺度上的单位 / 秒）。 */
    val speed: Float get() = dx.toFloat()

    /** 这份状态时刻的截止频率（Hz）。 */
    val cutoffHz: Float get() = (params.minCutoffHz + params.beta * abs(dx)).toFloat()

    override fun at(nanos: Long): Float = toReading(outputAfter(secondsUntil(nanos)))

    override fun isSettled(nanos: Long): Boolean =
        abs(outputAfter(secondsUntil(nanos)) - held) <= params.settleTolerance

    /** 推进到 [nanos]（输入保持不变）。早于这份状态的时刻原样返回，时间不倒退。 */
    fun advancedTo(nanos: Long): OneEuroState {
        val s = secondsUntil(nanos)
        if (s <= 0.0) return this
        return OneEuroState(params, outputAfter(s), dx * exp(-derivativeRate * s), held, nanos)
    }

    /** [nanos] 时刻来了一条新读数 [x]（读数单位）。非有限值不进滤波器，只把时间推进过去。 */
    fun input(x: Float, nanos: Long): OneEuroState {
        val now = advancedTo(nanos)
        if (!x.isFinite()) return now
        val target = now.toFilter(x)
        val speed = now.dx + derivativeRate * (target - now.held)
        return recentered(params, now.y, speed, target, now.timeNanos)
    }

    private fun secondsUntil(nanos: Long): Double = (nanos - timeNanos).coerceAtLeast(0L) / 1e9

    /** 输入保持为 [held]、过了 [s] 秒后的输出（滤波尺度）。 */
    private fun outputAfter(s: Double): Double {
        if (s <= 0.0) return y
        // ∫ 2π fc dt：最低截止频率那部分随时间线性增长，速度那部分随速度估计按指数衰减
        val faded = -expm1(-derivativeRate * s)
        val exponent = 2 * PI * params.minCutoffHz * s + params.beta * abs(dx) * faded / params.dCutoffHz
        return held + (y - held) * exp(-exponent)
    }

    /** 速度估计的衰减率 2π dCutoff（1 / 秒）。 */
    private val derivativeRate: Double get() = 2 * PI * params.dCutoffHz

    private fun toFilter(x: Float): Double = when (val scale = params.scale) {
        FilterScale.Linear -> x.toDouble()
        FilterScale.Log -> ln1p(x.toDouble().coerceAtLeast(0.0))
        // 展开到离上一条读数最近的那一圈
        is FilterScale.Circular -> held + wrap(x - held, scale.period.toDouble())
    }

    private fun toReading(v: Double): Float = when (val scale = params.scale) {
        FilterScale.Linear -> v.toFloat()
        FilterScale.Log -> expm1(v).coerceAtLeast(0.0).toFloat()
        is FilterScale.Circular -> {
            val p = scale.period.toDouble()
            var r = v % p
            if (r < 0) r += p
            // -1e-12 % 360 + 360 换成 Float 是 360
            val f = r.toFloat()
            if (f >= scale.period) 0f else f
        }
    }

    companion object {
        /** 第一条读数：输出就是它，速度为 0。非有限值返回 null。 */
        fun start(params: OneEuroParams, x: Float, nanos: Long): OneEuroState? {
            if (!x.isFinite()) return null
            val v = when (val scale = params.scale) {
                FilterScale.Linear -> x.toDouble()
                FilterScale.Log -> ln1p(x.toDouble().coerceAtLeast(0.0))
                is FilterScale.Circular -> wrapPositive(x.toDouble(), scale.period.toDouble())
            }
            return OneEuroState(params, v, 0.0, v, nanos)
        }

        /** 周期量把读数挪回 [0, period) 附近，输出跟着挪同样的整圈：一直朝一个方向转也不会越积越大。 */
        private fun recentered(params: OneEuroParams, y: Double, dx: Double, held: Double, nanos: Long): OneEuroState {
            val scale = params.scale
            if (scale !is FilterScale.Circular) return OneEuroState(params, y, dx, held, nanos)
            val p = scale.period.toDouble()
            val shift = floor(held / p) * p
            return OneEuroState(params, y - shift, dx, held - shift, nanos)
        }

        /** 差值挪到 (−p/2, p/2]。 */
        private fun wrap(d: Double, p: Double): Double {
            var r = d % p
            if (r > p / 2) r -= p
            if (r <= -p / 2) r += p
            return r
        }

        private fun wrapPositive(v: Double, p: Double): Double {
            var r = v % p
            if (r < 0) r += p
            return if (r >= p) 0.0 else r
        }
    }
}

/** 一个数的 One Euro 滤波器（可变的外壳，状态见 [OneEuroState]）。不是线程安全的。 */
class OneEuroFilter(val params: OneEuroParams) {

    /** 当前状态；还没有有效读数时为 null。 */
    var state: OneEuroState? = null
        private set

    /** 吃一条读数，[nanos] 是到达时间。非有限值不进滤波器（有状态时只推进时间）。 */
    fun update(x: Float, nanos: Long): OneEuroState? {
        val s = state
        state = if (s == null) OneEuroState.start(params, x, nanos) else s.input(x, nanos)
        return state
    }

    fun reset() {
        state = null
    }
}

/** 几个分量各自滤（同一组参数、同一个时刻）。不可变，也是一条 [Trajectory]。 */
class OneEuroVectorState internal constructor(val components: List<OneEuroState>) : Trajectory<FloatArray> {

    val size: Int get() = components.size

    /** 这份状态时刻的输出。 */
    val value: FloatArray get() = FloatArray(size) { components[it].value }

    override fun at(nanos: Long): FloatArray = FloatArray(size) { components[it].at(nanos) }

    override fun isSettled(nanos: Long): Boolean = components.all { it.isSettled(nanos) }

    fun advancedTo(nanos: Long): OneEuroVectorState = OneEuroVectorState(components.map { it.advancedTo(nanos) })
}

/**
 * 多分量的 One Euro 滤波器：重力向量、数据源页主读数区的几个分量。每个分量一个，参数相同。不是线程安全的。
 *
 * @param maxSize 最多滤前几个分量。
 */
class OneEuroVectorFilter(val params: OneEuroParams, private val maxSize: Int = Int.MAX_VALUE) {

    var state: OneEuroVectorState? = null
        private set

    /**
     * 吃一条读数的前 min(values.size, [maxSize]) 个分量。其中有非有限值时整条不进滤波器（只推进时间）；
     * 分量个数变了从头开始。
     */
    fun update(values: FloatArray, nanos: Long): OneEuroVectorState? {
        val n = minOf(values.size, maxSize)
        val s = state
        if (n == 0) return s
        for (i in 0 until n) {
            if (!values[i].isFinite()) return s?.advancedTo(nanos)?.also { state = it }
        }
        state = if (s == null || s.size != n) {
            OneEuroVectorState(List(n) { OneEuroState.start(params, values[it], nanos)!! })
        } else {
            OneEuroVectorState(List(n) { s.components[it].input(values[it], nanos) })
        }
        return state
    }

    fun reset() {
        state = null
    }
}
