package dev.toolbox.feature.datasource

import android.hardware.Sensor
import dev.toolbox.core.measure.OneEuroParams
import dev.toolbox.core.measure.OneEuroVectorFilter
import dev.toolbox.core.measure.OneEuroVectorState
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.Smoother

/*
 * 数据源页主读数区（大数字、右边的三轴数值、参照刻度条）的平滑。曲线和下面逐格列出的原始数据不平滑。
 */

/**
 * 这种传感器的主读数用哪组 One Euro 参数（见 [Smoothing]）；null 表示不平滑。
 *
 * 不平滑的：没有主读数区的版式；「变了才报」、一次性、特殊上报的传感器（接近、计步、铰链角度……读数是离散的，
 * 平滑了反而会出现中间值）。光线传感器例外：它「变了才报」，但照度是连续的量，和测光表一样平滑。
 */
internal fun smoothingFor(layout: SensorLayout, type: Int, reportingMode: ReportingMode?): OneEuroParams? {
    if (layout.panel == PanelKind.NONE) return null
    if (type == Sensor.TYPE_LIGHT) return Smoothing.LUX
    if (reportingMode != ReportingMode.CONTINUOUS) return null
    return when (type) {
        Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_GRAVITY,
        Sensor.TYPE_ACCELEROMETER_UNCALIBRATED, TYPE_ACCELEROMETER_LIMITED_AXES,
        TYPE_ACCELEROMETER_LIMITED_AXES_UNCALIBRATED,
        -> Smoothing.ACCELERATION
        Sensor.TYPE_GYROSCOPE, Sensor.TYPE_GYROSCOPE_UNCALIBRATED, TYPE_GYROSCOPE_LIMITED_AXES,
        TYPE_GYROSCOPE_LIMITED_AXES_UNCALIBRATED,
        -> Smoothing.ANGULAR_SPEED
        Sensor.TYPE_MAGNETIC_FIELD, Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED -> Smoothing.MAGNETIC_FIELD
        Sensor.TYPE_PRESSURE -> Smoothing.PRESSURE
        Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR,
        -> Smoothing.ROTATION
        else -> Smoothing.GENERIC
    }
}

// API 33 才有常量名，数值是固定的；minSdk 29 上直接写数字
private const val TYPE_ACCELEROMETER_LIMITED_AXES = 38
private const val TYPE_GYROSCOPE_LIMITED_AXES = 39
private const val TYPE_ACCELEROMETER_LIMITED_AXES_UNCALIBRATED = 40
private const val TYPE_GYROSCOPE_LIMITED_AXES_UNCALIBRATED = 41

/** 主读数区用到前几个分量：合成值要三个、四元数的 w 要第四个、单值一个，再加右边列出的几轴。 */
internal fun panelComponents(layout: SensorLayout): Int {
    val panel = when (layout.panel) {
        PanelKind.MAGNITUDE -> 3
        PanelKind.QUATERNION_W -> 4
        PanelKind.SCALAR -> 1
        PanelKind.NONE -> 0
    }
    return maxOf(panel, layout.axisLabels.size)
}

/**
 * 一条原始读数和主读数区平滑后的分量（不可变）。原始读数给格子和硬件信息（实测采样率、精度），平滑后的分量给大数字；
 * 两者从同一次发出里来，页面状态每次只拼一次。[smoothed] 为 null：这种传感器不平滑。
 */
internal class PanelSmoothed(val raw: SensorReading, private val smoothed: OneEuroVectorState?) : Trajectory<List<Float>?> {
    override fun at(nanos: Long): List<Float>? = smoothed?.at(nanos)?.toList()

    override fun isSettled(nanos: Long): Boolean = smoothed?.isSettled(nanos) ?: true
}

/** 主读数区的平滑器：[params] 为 null 时只带着原始读数走。每次收集新建一个。 */
internal fun panelSmoother(params: OneEuroParams?, components: Int): () -> Smoother<SensorReading, PanelSmoothed> = {
    val filter = params?.takeIf { components > 0 }?.let { OneEuroVectorFilter(it, components) }
    Smoother { reading, nanos -> PanelSmoothed(reading, filter?.update(reading.values, nanos)) }
}
