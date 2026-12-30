package dev.toolbox.core.source

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.Pose
import dev.toolbox.core.measure.PoseFusion
import dev.toolbox.core.measure.SpringState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/** 算姿态、晃动时用的采样间隔：200 Hz，再快要另外的权限。转得快时两条读数之间的转速近似不变，累加才准。 */
internal const val MOTION_SENSOR_PERIOD_MICROS = 5_000

/** 加速度计或陀螺仪的一条读数。 */
class MotionSample(val reading: SensorReading, val fromGyroscope: Boolean)

/** 按时间交错着的加速度计和陀螺仪读数。没有加速度计时为 null；没有陀螺仪时只有加速度计的。 */
class MotionSource private constructor(private val accelerometer: SensorSource, private val gyroscope: SensorSource?) {
    val hasGyroscope: Boolean get() = gyroscope != null

    fun samples(periodMicros: Int = MOTION_SENSOR_PERIOD_MICROS): Flow<MotionSample> {
        val up = accelerometer.readings(periodMicros).map { MotionSample(it, fromGyroscope = false) }
        return if (gyroscope == null) up else merge(up, gyroscope.readings(periodMicros).map { MotionSample(it, fromGyroscope = true) })
    }

    companion object {
        fun of(sources: DataSources): MotionSource? =
            sources.sensor(DataSourceId.ACCELEROMETER)?.let { MotionSource(it, sources.sensor(DataSourceId.GYROSCOPE)) }
    }
}

/** 喂一条读数，时间用读数自带的。 */
fun PoseFusion.add(sample: MotionSample): Pose? = sample.reading.run {
    if (sample.fromGyroscope) gyroscope(x, y, z, timestampNanos) else accelerometer(x, y, z, timestampNanos)
}

/** [smoothPerFrame] 用的姿态平滑器，见 [PoseFusion]。 */
class PoseSmoother(hasGyroscope: Boolean) : Smoother<MotionSample, Pose> {
    private val fusion = PoseFusion(hasGyroscope)
    private val clock = ReadingClock()

    override fun update(value: MotionSample, nanos: Long): Pose? = fusion.add(value)
        ?.shifted(clock.offset(value.reading.timestampNanos, nanos))
}

/**
 * 把读数自带的时间换到帧时间的时钟上。
 *
 * 两个时钟的差是固定的，但不知道是多少；读数从传感器走到这里要一会儿，时长时短，直接拿到达时间当读数的时间，
 * 图形会跟着忽快忽慢。取见过的最短的那次当作差，读数之间的间隔就和传感器量的时候一样。
 */
internal class ReadingClock {
    private var offset: Long? = null

    /** 读数的时间加上它就是帧时间。 */
    fun offset(readingNanos: Long, arrivedNanos: Long): Long {
        val late = arrivedNanos - readingNanos
        val known = offset
        // 传感器换了时间起点：差一下变大很多，重新认
        return if (known == null || late < known || late - known > RESET_NANOS) late.also { offset = it } else known
    }

    private companion object {
        const val RESET_NANOS = 500_000_000L
    }
}

/** 前 [size] 个分量的弹簧平滑器（[SpringState]），[speed] 是角频率（rad/s）。每次收集新建一个。 */
fun springSmoother(speed: Double, size: Int): () -> Smoother<SensorReading, SpringState> = {
    val clock = ReadingClock()
    var state: SpringState? = null
    Smoother { value, nanos ->
        val at = value.timestampNanos + clock.offset(value.timestampNanos, nanos)
        (state?.input(value.values, at) ?: SpringState.start(value.values, size, speed, at)).also { state = it }
    }
}
