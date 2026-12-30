package dev.toolbox.feature.compass

import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.measure.OneEuroFilter
import dev.toolbox.core.measure.OneEuroState
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorMath
import dev.toolbox.core.source.Smoother

/** 指南针的一条输入：几个传感器的读数合成一路，按到达顺序进 [CompassSmoother]。 */
internal sealed interface CompassInput {
    /** 旋转向量算出的磁北方向角（度）；手机竖直、算不出时为 null。 */
    class Heading(val degrees: Float?, val stamp: Long = 0) : CompassInput

    /** 加速度计（退路算法用）。 */
    class Gravity(val values: FloatArray, val stamp: Long = 0) : CompassInput

    /** 磁力计：磁场强度和精度都从这里来；退路算法也用它算方向角。 */
    class Field(val values: FloatArray, val accuracy: SensorAccuracy, val stamp: Long = 0) : CompassInput

    data object FieldLost : CompassInput
    data object DirectionLost : CompassInput
}

/** 平滑后的指南针读数在某一刻的值。 */
internal data class CompassValues(val heading: Float?, val fieldMicroTesla: Float?)

/**
 * 平滑后的指南针读数（不可变）：磁北方向角和磁场强度各一条轨迹，加上当前的精度。
 * 方向角按 360° 周期滤（[Smoothing.HEADING]），过北时沿短的方向转。
 *
 * @property upright 传感器有读数，但手机竖着，算不出方向角。还没收到读数时是 false，两者不能混：没读数时不该让人放平手机。
 */
internal class CompassSmoothed(
    val heading: OneEuroState?,
    val field: OneEuroState?,
    val accuracy: SensorAccuracy?,
    val upright: Boolean = false,
) : Trajectory<CompassValues> {
    override fun at(nanos: Long) = CompassValues(heading?.at(nanos), field?.at(nanos))

    override fun isSettled(nanos: Long): Boolean =
        heading?.isSettled(nanos) != false && field?.isSettled(nanos) != false
}

/**
 * 指南针的平滑器：每条读数都进滤波器。
 *
 * - 旋转向量（[fromVectors] 为 false）：方向角由上游算好，直接进 One Euro。
 * - 退路算法（[fromVectors] 为 true）：加速度计或磁力计每来一条，用两边最新的原始向量算一次方向角，再进 One Euro。
 *   不再先给两个向量各做一次低通：只滤最后的方向角，参数和旋转向量一样。
 * - 算不出方向角（手机竖直）时丢掉方向角的状态，回来时从新的方向开始，不从旧方向慢慢转过去。
 *
 * 不是线程安全的（[dev.toolbox.core.source.smoothPerFrame] 保证逐条调用）。
 */
internal class CompassSmoother(
    private val fromVectors: Boolean,
    private val fieldOnChange: Boolean = false,
    private val directionOnChange: Boolean = false,
) : Smoother<CompassInput, CompassSmoothed> {
    private val heading = OneEuroFilter(Smoothing.HEADING)
    private val field = OneEuroFilter(Smoothing.MAGNETIC_FIELD)
    private var gravity: FloatArray? = null
    private var magnetic: FloatArray? = null
    private var accuracy: SensorAccuracy? = null
    private var upright = false

    private var lastField = Long.MIN_VALUE
    private var lastDirection = Long.MIN_VALUE
    private var visible = false

    // 这里只比较来自物理传感器的时间戳。One Euro 使用的是另一只钟，不能相减。
    private fun fieldLost() {
        lastField = Long.MIN_VALUE
        field.reset()
        accuracy = null
        magnetic = null
        if (fromVectors) {
            heading.reset()
            upright = false
        }
    }

    private fun directionLost() {
        lastDirection = Long.MIN_VALUE
        gravity = null
        heading.reset()
        upright = false
    }

    private fun directionArrived(stamp: Long): Boolean {
        if (lastField != Long.MIN_VALUE) {
            if (!directionOnChange && lastField - stamp > COMPASS_MAX_SKEW) return false
            if (!fieldOnChange && stamp - lastField > COMPASS_MAX_SKEW) fieldLost()
        }
        lastDirection = stamp
        return true
    }

    override fun update(value: CompassInput, nanos: Long): CompassSmoothed? {
        when (value) {
            CompassInput.FieldLost -> fieldLost()
            CompassInput.DirectionLost -> directionLost()
            is CompassInput.Heading -> {
                if (!directionArrived(value.stamp)) return null
                feedHeading(value.degrees, nanos)
            }
            is CompassInput.Gravity -> {
                if (!directionArrived(value.stamp)) return null
                gravity = store(gravity, value.values)
                if (fromVectors) feedVectors(nanos)
            }
            is CompassInput.Field -> {
                if (lastDirection != Long.MIN_VALUE) {
                    if (!fieldOnChange && lastDirection - value.stamp > COMPASS_MAX_SKEW) return null
                    if (!directionOnChange && value.stamp - lastDirection > COMPASS_MAX_SKEW) directionLost()
                }
                lastField = value.stamp
                accuracy = value.accuracy
                field.update(SensorMath.magnitude(value.values), nanos)
                if (fromVectors) {
                    magnetic = store(magnetic, value.values)
                    feedVectors(nanos)
                }
            }
        }
        val h = heading.state
        val f = field.state
        // 之前有内容时，发一条显式空状态；返回 null 会让 smoothPerFrame 继续沿用上一帧。
        val ready = h != null || f != null || upright
        if (!ready && !visible) return null
        visible = ready
        return CompassSmoothed(h, f, accuracy, upright)
    }

    private fun store(previous: FloatArray?, input: FloatArray): FloatArray {
        val vector = previous ?: FloatArray(3)
        for (i in 0..2) vector[i] = input.getOrElse(i) { 0f }
        return vector
    }

    private fun feedHeading(degrees: Float?, nanos: Long) {
        upright = degrees == null || !degrees.isFinite()
        if (degrees == null || upright) heading.reset() else heading.update(degrees, nanos)
    }

    /** 两个传感器都有读数以后才算。 */
    private fun feedVectors(nanos: Long) {
        val g = gravity ?: return
        val m = magnetic ?: return
        feedHeading(HeadingMath.fromAccelerometerAndMagnetometer(g, m), nanos)
    }
}

/** 请求最慢每秒一次，连续源允许错开最多三个采样间隔。 */
internal const val COMPASS_MAX_SKEW = 3_000_000_000L
