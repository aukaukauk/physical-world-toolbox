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
    class Heading(val degrees: Float?) : CompassInput

    /** 加速度计（退路算法用）。 */
    class Gravity(val values: FloatArray) : CompassInput

    /** 磁力计：磁场强度和精度都从这里来；退路算法也用它算方向角。 */
    class Field(val values: FloatArray, val accuracy: SensorAccuracy) : CompassInput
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

    /** 停在 [nanos] 那一刻的同一份，之后不再往最后一条读数走。 */
    fun frozenAt(nanos: Long) = CompassSmoothed(heading?.stoppedAt(nanos), field?.stoppedAt(nanos), accuracy, upright)

    private fun OneEuroState.stoppedAt(nanos: Long) = OneEuroState.start(params, at(nanos), nanos)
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
 *
 * @param before 传感器关掉之前的最后一份。重新打开时磁场和方向的头一条不会同时到，还没到的那样先写它的，免得空一下；
 *   到了就直接换成新的，不从旧的慢慢走过去。
 */
internal class CompassSmoother(
    private val fromVectors: Boolean,
    private val before: CompassSmoothed? = null,
) : Smoother<CompassInput, CompassSmoothed> {
    private val heading = OneEuroFilter(Smoothing.HEADING)
    private val field = OneEuroFilter(Smoothing.MAGNETIC_FIELD)
    private var gravity: FloatArray? = null
    private var magnetic: FloatArray? = null
    private var accuracy: SensorAccuracy? = null
    private var upright = false

    /** 方向已经算过一次，算不出来也算。 */
    private var headingKnown = false

    override fun update(value: CompassInput, nanos: Long): CompassSmoothed? {
        when (value) {
            is CompassInput.Heading -> feedHeading(value.degrees, nanos)
            is CompassInput.Gravity -> {
                gravity = value.values.copyOf(3)
                if (fromVectors) feedVectors(nanos)
            }
            is CompassInput.Field -> {
                magnetic = value.values.copyOf(3)
                accuracy = value.accuracy
                field.update(SensorMath.magnitude(value.values), nanos)
                if (fromVectors) feedVectors(nanos)
            }
        }
        val f = field.state ?: before?.field
        val acc = accuracy ?: before?.accuracy
        if (!headingKnown && before != null) return CompassSmoothed(before.heading, f, acc, before.upright)
        val h = heading.state
        if (h == null && f == null && !upright) return null
        return CompassSmoothed(h, f, acc, upright)
    }

    private fun feedHeading(degrees: Float?, nanos: Long) {
        headingKnown = true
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
