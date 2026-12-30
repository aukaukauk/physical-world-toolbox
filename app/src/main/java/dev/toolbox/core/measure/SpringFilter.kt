package dev.toolbox.core.measure

import kotlin.math.abs
import kotlin.math.exp

/**
 * 像挂在弹簧上一样跟着读数走，不过头：来回晃的那部分被弹簧吃掉，留下的是持续的那部分。
 *
 * 和 [OneEuroFilter] 相反：那个动得越快放行得越多，适合要跟手的角度；加速度晃起来每一下都很快，
 * 用它等于没滤。这里快慢固定，[speed] 越小越稳、越慢。
 *
 * 不可变，也是一条 [Trajectory]：读数停在最后一条上，之后怎么走是算得出来的。
 */
class SpringState private constructor(
    private val speed: Double,
    private val target: DoubleArray,
    private val position: DoubleArray,
    private val velocity: DoubleArray,
    private val nanos: Long,
) : Trajectory<FloatArray> {

    override fun at(nanos: Long): FloatArray {
        val t = seconds(nanos)
        val left = exp(-speed * t)
        return FloatArray(target.size) { i -> positionAfter(i, t, left).toFloat() }
    }

    override fun isSettled(nanos: Long): Boolean {
        val t = seconds(nanos)
        val left = exp(-speed * t)
        return target.indices.all { i -> abs(positionAfter(i, t, left) - target[i]) < SETTLED && abs(velocityAfter(i, t, left)) < SETTLED * speed }
    }

    /** 来了一条新读数。分量个数变了、有非有限值时不吃。 */
    fun input(values: FloatArray, nanos: Long): SpringState {
        if (values.size < target.size || target.indices.any { !values[it].isFinite() }) return this
        val t = seconds(nanos)
        val left = exp(-speed * t)
        return SpringState(
            speed,
            DoubleArray(target.size) { values[it].toDouble() },
            DoubleArray(target.size) { positionAfter(it, t, left) },
            DoubleArray(target.size) { velocityAfter(it, t, left) },
            maxOf(nanos, this.nanos),
        )
    }

    private fun seconds(nanos: Long) = (nanos - this.nanos).coerceAtLeast(0L) / 1e9

    // 临界阻尼：差多少 (d + (v + ωd) t) e^(−ωt)
    private fun positionAfter(i: Int, t: Double, left: Double): Double {
        val d = position[i] - target[i]
        return target[i] + (d + (velocity[i] + speed * d) * t) * left
    }

    private fun velocityAfter(i: Int, t: Double, left: Double): Double {
        val d = position[i] - target[i]
        return (velocity[i] - speed * (velocity[i] + speed * d) * t) * left
    }

    companion object {
        private const val SETTLED = 1e-3

        /** 第一条读数：就停在它上面。前 [size] 个分量不全是有限值时为 null。 */
        fun start(values: FloatArray, size: Int, speed: Double, nanos: Long): SpringState? {
            if (values.size < size || (0 until size).any { !values[it].isFinite() }) return null
            val at = DoubleArray(size) { values[it].toDouble() }
            return SpringState(speed, at, at, DoubleArray(size), nanos)
        }
    }
}
