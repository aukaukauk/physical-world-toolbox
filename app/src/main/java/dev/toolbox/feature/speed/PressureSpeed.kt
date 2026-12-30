package dev.toolbox.feature.speed

import dev.toolbox.core.source.SensorReading
import dev.toolbox.feature.altitude.BaroMath
import dev.toolbox.feature.altitude.VerticalSpeedEstimator

/**
 * 速度表和后台录制共用。一个协程更新，定位和定时补空行的协程读取同一份时刻和值。
 * 斜率是派生量，即便气压计只在变化时上报，也不能把上次爬升的速度无限沿用下去。
 */
internal class PressureSpeed {
    private class Sample(val at: Long, val speed: Double)

    private val estimator = VerticalSpeedEstimator()

    @Volatile
    private var sample: Sample? = null

    fun update(reading: SensorReading): Double? {
        val time = reading.timestampNanos
        val altitude = BaroMath.altitude(reading.x.toDouble()) ?: return at(time)
        val value = estimator.update(time, altitude)
        sample = value?.let { Sample(time, it) }
        return value
    }

    fun at(nanos: Long): Double? {
        val s = sample ?: return null
        // 定位事件也会晚到，两个方向都只容许估计器自身能接受的间隔。
        val limit = VerticalSpeedEstimator.DEFAULT_MAX_GAP_NANOS
        return if (nanos - s.at in -limit..limit) s.speed else null
    }
}
