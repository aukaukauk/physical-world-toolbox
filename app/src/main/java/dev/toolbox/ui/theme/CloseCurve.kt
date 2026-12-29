package dev.toolbox.ui.theme

import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.ui.geometry.Rect
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

/*
 * 页面收回卡片的曲线。
 *
 * 人看大小看的是比例：从整屏缩掉 100 像素几乎看不出来，快到卡片时再缩 100 像素就是一大截。边框按像素走弹簧的话，
 * 看着就是开头磨蹭、后面突然加速。这里让弹簧走的是比例：每一小段缩掉几成，一开始就快，之后一直在减速，到卡片正好停住。
 * 不回弹；起步带一点速度，手一松页面就动。
 *
 * 内容的交接（盖底色、露出卡片上的字、下面那页变亮）都按同一条曲线走到哪儿来定，不另外计时，框停住时正好换完。
 */

/** 临界阻尼的弹簧，从 0 走到 1。 */
internal object CloseCurve {
    /** 越大越快。周期 0.35 秒。 */
    private const val OMEGA = 2.0 * PI / 0.35

    /** 起步的速度，相对 [OMEGA]。 */
    private const val KICK = 0.25

    /** 从静止开始时的起步速度（每秒走几成）。 */
    const val REST_VELOCITY = KICK * OMEGA

    /** 内容的交接按这么长算，这时框已经走完 99%。 */
    const val DURATION_MILLIS = 350

    /** 过了 [seconds] 还剩几成。[velocity] 是起步的速度，被打断时可以是负的（还在往外走）。 */
    fun remaining(seconds: Double, velocity: Double = REST_VELOCITY): Double =
        (1.0 + (OMEGA - velocity) * seconds) * exp(-OMEGA * seconds)

    /** [remaining] 的变化速度。 */
    fun remainingVelocity(seconds: Double, velocity: Double = REST_VELOCITY): Double =
        (-velocity - OMEGA * (OMEGA - velocity) * seconds) * exp(-OMEGA * seconds)

    /** 走到 [from] 时开始、走到 [to] 时结束的过渡，配 [DURATION_MILLIS] 的补间用。 */
    fun window(from: Float, to: Float) = Easing { fraction ->
        val done = 1.0 - remaining(fraction * DURATION_MILLIS / 1000.0)
        ((done - from) / (to - from)).toFloat().coerceIn(0f, 1f)
    }
}

/**
 * 矩形按比例缩小：宽和高各自每一段缩掉同样的几成，位置跟着宽高走，看着是朝卡片那一点缩过去，不是先挪再缩。
 * 从静止开始时带一点起步的速度；中途被打断时接着现在的速度走。
 */
internal object ZoomSpring : FiniteAnimationSpec<Rect> {
    override fun <V : AnimationVector> vectorize(converter: TwoWayConverter<Rect, V>): VectorizedFiniteAnimationSpec<V> {
        @Suppress("UNCHECKED_CAST") // Rect 的向量就是（左、上、右、下）四维
        return Vectorized as VectorizedFiniteAnimationSpec<V>
    }

    private object Vectorized : VectorizedFiniteAnimationSpec<AnimationVector4D> {
        override fun getValueFromNanos(
            playTimeNanos: Long,
            initialValue: AnimationVector4D,
            targetValue: AnimationVector4D,
            initialVelocity: AnimationVector4D,
        ): AnimationVector4D {
            val t = playTimeNanos / 1e9
            val x = Side(initialValue.v1, initialValue.v3, targetValue.v1, targetValue.v3, initialVelocity.v1, initialVelocity.v3)
            val y = Side(initialValue.v2, initialValue.v4, targetValue.v2, targetValue.v4, initialVelocity.v2, initialVelocity.v4)
            return AnimationVector4D(x.start(t), y.start(t), x.end(t), y.end(t))
        }

        override fun getVelocityFromNanos(
            playTimeNanos: Long,
            initialValue: AnimationVector4D,
            targetValue: AnimationVector4D,
            initialVelocity: AnimationVector4D,
        ): AnimationVector4D {
            val t = playTimeNanos / 1e9
            val x = Side(initialValue.v1, initialValue.v3, targetValue.v1, targetValue.v3, initialVelocity.v1, initialVelocity.v3)
            val y = Side(initialValue.v2, initialValue.v4, targetValue.v2, targetValue.v4, initialVelocity.v2, initialVelocity.v4)
            return AnimationVector4D(x.startVelocity(t), y.startVelocity(t), x.endVelocity(t), y.endVelocity(t))
        }

        /** 四条边都差不到 [SETTLED_PX] 就算到了。 */
        override fun getDurationNanos(
            initialValue: AnimationVector4D,
            targetValue: AnimationVector4D,
            initialVelocity: AnimationVector4D,
        ): Long {
            val x = Side(initialValue.v1, initialValue.v3, targetValue.v1, targetValue.v3, initialVelocity.v1, initialVelocity.v3)
            val y = Side(initialValue.v2, initialValue.v4, targetValue.v2, targetValue.v4, initialVelocity.v2, initialVelocity.v4)
            var nanos = 0L
            while (nanos < MAX_NANOS) {
                val t = nanos / 1e9
                if (x.distance(t) < SETTLED_PX && y.distance(t) < SETTLED_PX) break
                nanos += STEP_NANOS
            }
            return nanos
        }
    }

    /** 一个方向上的两条边，从 [a0]–[b0] 到 [a1]–[b1]。 */
    private class Side(
        private val a0: Float,
        private val b0: Float,
        private val a1: Float,
        private val b1: Float,
        va: Float,
        vb: Float,
    ) {
        private val from = (b0 - a0).toDouble()
        private val to = (b1 - a1).toDouble()

        /** 大小几乎不变（通栏的卡片）时没有比例可走，位置按弹簧直接走过去。 */
        private val scales = from >= 1.0 && to >= 1.0 && abs(from - to) >= 1.0
        private val logRatio = if (scales) ln(from / to) else 0.0
        private val velocity: Double = when {
            va == 0f && vb == 0f -> CloseCurve.REST_VELOCITY
            scales -> -(vb - va) / (from * logRatio)
            abs(a1 - a0) >= 1f -> (va / (a1 - a0)).toDouble()
            else -> 0.0
        }

        private fun size(t: Double) = to * (from / to).pow(CloseCurve.remaining(t, velocity))

        /** 走完了几成：按大小算，两条边从头到尾同一个比例。 */
        private fun done(t: Double) = if (t <= 0.0) 0.0 else if (scales) (from - size(t)) / (from - to) else 1.0 - CloseCurve.remaining(t, velocity)

        private fun doneVelocity(t: Double): Double {
            val rate = CloseCurve.remainingVelocity(t, velocity)
            return if (scales) -size(t) * logRatio * rate / (from - to) else -rate
        }

        fun start(t: Double): Float = (a0 + (a1 - a0) * done(t)).toFloat()
        fun end(t: Double): Float = (b0 + (b1 - b0) * done(t)).toFloat()
        fun startVelocity(t: Double): Float = ((a1 - a0) * doneVelocity(t)).toFloat()
        fun endVelocity(t: Double): Float = ((b1 - b0) * doneVelocity(t)).toFloat()
        fun distance(t: Double): Double = abs(1.0 - done(t)) * maxOf(abs(a1 - a0), abs(b1 - b0))
    }

    private const val SETTLED_PX = 1.0
    private const val STEP_NANOS = 4_000_000L
    private const val MAX_NANOS = 1_000_000_000L
}
