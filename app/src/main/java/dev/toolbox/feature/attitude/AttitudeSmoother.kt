package dev.toolbox.feature.attitude

import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.measure.OneEuroFilter
import dev.toolbox.core.measure.OneEuroState
import dev.toolbox.core.measure.OneEuroVectorFilter
import dev.toolbox.core.measure.OneEuroVectorState
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.Smoother

/**
 * 平滑后的姿态（不可变）：「向上」向量一条轨迹、航向一条轨迹。在任意显示帧上求出俯仰、横滚、航向。
 * 向上向量还没有有效读数时不会构造。
 */
internal class AttitudeSmoothed(
    private val up: OneEuroVectorState,
    private val heading: OneEuroState?,
) : Trajectory<Attitude?> {
    override fun at(nanos: Long): Attitude? = AttitudeMath.fromUp(up.at(nanos), heading?.at(nanos))

    override fun isSettled(nanos: Long): Boolean = up.isSettled(nanos) && heading?.isSettled(nanos) != false
}

/**
 * 姿态仪的平滑器：每条旋转向量读数都进滤波器。
 *
 * - 「向上」向量（手机坐标）三个分量各自过 One Euro（[Smoothing.ROTATION]，和旋转向量同一量纲），俯仰、横滚从平滑后的
 *   向量算：横滚过 ±180°（屏幕朝下）时不会绕一大圈。
 * - 航向按 360° 周期滤（[Smoothing.HEADING]，和指南针一样）；手机竖直、算不出时丢掉状态，回来时从新的方向开始。
 *
 * 不是线程安全的（[dev.toolbox.core.source.smoothPerFrame] 保证逐条调用）。
 */
internal class AttitudeSmoother : Smoother<SensorReading, AttitudeSmoothed> {
    private val up = OneEuroVectorFilter(Smoothing.ROTATION, maxSize = 3)
    private val heading = OneEuroFilter(Smoothing.HEADING)

    override fun update(value: SensorReading, nanos: Long): AttitudeSmoothed? {
        val u = AttitudeMath.upVector(value.values)
        if (u != null) {
            up.update(u, nanos)
            val h = HeadingMath.fromRotationVector(value.values)
            if (h == null) heading.reset() else heading.update(h, nanos)
        }
        val s = up.state ?: return null
        return AttitudeSmoothed(s, heading.state)
    }
}
