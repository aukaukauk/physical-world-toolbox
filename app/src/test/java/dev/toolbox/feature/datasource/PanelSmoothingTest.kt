package dev.toolbox.feature.datasource

import android.hardware.Sensor
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 数据源页主读数区的平滑：哪些传感器平滑、用哪组参数、平滑几个分量。 */
class PanelSmoothingTest {

    private fun layoutOf(id: DataSourceId, type: Int) = SensorLayouts.of(id.key, type, SensorTypes[type], 10f)

    private fun reading(vararg v: Float, t: Long = 0L) = SensorReading(v, t, SensorAccuracy.HIGH, 60f)

    @Test
    fun `continuous sensors are smoothed with the parameters for their quantity`() {
        val accel = layoutOf(DataSourceId.ACCELEROMETER, Sensor.TYPE_ACCELEROMETER)
        assertEquals(Smoothing.ACCELERATION, smoothingFor(accel, Sensor.TYPE_ACCELEROMETER, ReportingMode.CONTINUOUS))
        assertEquals(3, panelComponents(accel))
        val gyro = layoutOf(DataSourceId.GYROSCOPE, Sensor.TYPE_GYROSCOPE)
        assertEquals(Smoothing.ANGULAR_SPEED, smoothingFor(gyro, Sensor.TYPE_GYROSCOPE, ReportingMode.CONTINUOUS))
        val baro = layoutOf(DataSourceId.PRESSURE, Sensor.TYPE_PRESSURE)
        assertEquals(Smoothing.PRESSURE, smoothingFor(baro, Sensor.TYPE_PRESSURE, ReportingMode.CONTINUOUS))
        assertEquals(1, panelComponents(baro))
    }

    @Test
    fun `light is smoothed even though it reports on change, discrete sensors are not`() {
        val light = layoutOf(DataSourceId.LIGHT, Sensor.TYPE_LIGHT)
        assertEquals(Smoothing.LUX, smoothingFor(light, Sensor.TYPE_LIGHT, ReportingMode.ON_CHANGE))
        val proximity = layoutOf(DataSourceId.PROXIMITY, Sensor.TYPE_PROXIMITY)
        assertNull(smoothingFor(proximity, Sensor.TYPE_PROXIMITY, ReportingMode.ON_CHANGE))
        val steps = layoutOf(DataSourceId.STEP_COUNTER, Sensor.TYPE_STEP_COUNTER)
        assertNull(smoothingFor(steps, Sensor.TYPE_STEP_COUNTER, ReportingMode.ON_CHANGE))
        // 没有主读数区的版式（厂商私有的原始数组）不平滑
        val vendor = SensorLayouts.of(SourceKey.Sensor(70_000, "V", "V", false), 70_000, null, 1f)
        assertNull(smoothingFor(vendor, 70_000, ReportingMode.CONTINUOUS))
    }

    @Test
    fun `the panel carries the raw reading and the smoothed components together`() {
        val smoother = panelSmoother(Smoothing.ACCELERATION, components = 3)()
        smoother.update(reading(0f, 0f, 9.8f, 1f), 0L)
        val s = smoother.update(reading(1f, 0f, 9.8f, 1f), 100_000_000L)!!
        // 原始读数原样带着（格子、实测采样率用它）
        assertEquals(listOf(1f, 0f, 9.8f, 1f), s.raw.values.toList())
        // 平滑后的只有前三个分量，刚到时还没跟上
        val now = s.at(100_000_000L)!!
        assertEquals(3, now.size)
        assertTrue(now[0] < 1f)
        assertEquals(1f, s.at(5_000_000_000L)!![0], 1e-3f)

        // 不平滑：只带原始读数，主读数区退回原始读数
        val plain = panelSmoother(null, components = 3)().update(reading(5f), 0L)!!
        assertNull(plain.at(0L))
        assertTrue(plain.isSettled(0L))
    }

    @Test
    fun `colour temperature starts over after a spell without a measurement`() {
        val layout = SensorLayouts.of(
            SourceKey.Sensor(70_000, "V", "V", false), 70_000, SensorTypes.of(70_000, SensorTypes.BACK_CCT), 1f,
        )
        assertEquals(Smoothing.LUX, smoothingFor(layout, 70_000, ReportingMode.CONTINUOUS))
        val smoother = panelSmoother(Smoothing.LUX, panelComponents(layout), panelHoldNanos(layout)) { panelInput(layout, it) }()
        smoother.update(reading(300f, 3000f, 1f), 0L)
        val lost = smoother.update(reading(300f, 4_294_967_296f, 1f), 100_000_000L)!!
        assertNull(lost.at(100_000_000L))
        assertTrue(lost.isSettled(100_000_000L))
        val back = smoother.update(reading(300f, 6000f, 1f), 200_000_000L)!!
        assertEquals(6000f, back.at(200_000_000L)!![1], 1f)
    }

    @Test
    fun `laser distance rides over a short run of bad readings`() {
        val layout = SensorLayouts.of(SourceKey.Sensor(70_000, "V", "V", false), 70_000, SensorTypes.of(70_000, SensorTypes.TOF), 1f)
        assertEquals(Smoothing.DISTANCE, smoothingFor(layout, 70_000, ReportingMode.CONTINUOUS))
        val smoother = panelSmoother(Smoothing.DISTANCE, panelComponents(layout), panelHoldNanos(layout)) { panelInput(layout, it) }()
        val good = reading(75f, 0f, 73.25f, 76.75f, 19.6f, 0.625f)
        val bad = reading(1346f, 0f, 1294.25f, 1397.75f, 0.002f, 17.28f)
        smoother.update(good, 0L)
        val held = smoother.update(bad, 300_000_000L)!!.at(300_000_000L)!!
        assertEquals(75f, panelValue(layout, held)!!, 0.01f)
        // 断久了就没有读数，也不拿假读数顶替
        assertNull(smoother.update(bad, 600_000_000L)!!.at(600_000_000L))
        assertNull(panelValue(layout, bad.values.toList()))
    }
}
