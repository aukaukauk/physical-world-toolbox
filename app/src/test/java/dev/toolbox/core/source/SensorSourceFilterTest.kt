package dev.toolbox.core.source

import android.hardware.Sensor
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 传感器事件的非有限值过滤：只看这个传感器实际用到的分量。 */
class SensorSourceFilterTest {

    private val nan = Float.NaN

    private fun hasFiniteUsedAxes(id: DataSourceId, values: FloatArray) = hasFiniteValues(values, usedAxisCount(id, values.size))

    @Test
    fun usedAxes() {
        assertEquals(3, usedAxisCount(DataSourceId.ACCELEROMETER, 3))
        assertEquals(3, usedAxisCount(DataSourceId.MAGNETIC_FIELD, 6))
        assertEquals(4, usedAxisCount(DataSourceId.ROTATION_VECTOR, 5))
        assertEquals(3, usedAxisCount(DataSourceId.ROTATION_VECTOR, 3))
        assertEquals(1, usedAxisCount(DataSourceId.LIGHT, 3))
        assertEquals(1, usedAxisCount(DataSourceId.PRESSURE, 1))
    }

    @Test
    fun threeAxisSensors() {
        assertTrue(hasFiniteUsedAxes(DataSourceId.ACCELEROMETER, floatArrayOf(0f, 9.8f, 0f)))
        assertFalse(hasFiniteUsedAxes(DataSourceId.ACCELEROMETER, floatArrayOf(0f, nan, 0f)))
        assertFalse(hasFiniteUsedAxes(DataSourceId.GRAVITY, floatArrayOf(0f, 0f, Float.POSITIVE_INFINITY)))
        // 未校准磁力计等多出来的分量不看
        assertTrue(hasFiniteUsedAxes(DataSourceId.MAGNETIC_FIELD, floatArrayOf(20f, 30f, -40f, nan)))
    }

    @Test
    fun rotationVectorChecksW() {
        assertFalse(hasFiniteUsedAxes(DataSourceId.ROTATION_VECTOR, floatArrayOf(0f, 0f, 0f, nan, 0f)))
        // 第五个分量是精度估计，不参与计算
        assertTrue(hasFiniteUsedAxes(DataSourceId.ROTATION_VECTOR, floatArrayOf(0f, 0f, 0f, 1f, nan)))
    }

    @Test
    fun singleValueSensors() {
        assertTrue(hasFiniteUsedAxes(DataSourceId.LIGHT, floatArrayOf(27f)))
        assertFalse(hasFiniteUsedAxes(DataSourceId.LIGHT, floatArrayOf(nan)))
        // 有的驱动给光线传感器填三个值，只有第一个有意义
        assertTrue(hasFiniteUsedAxes(DataSourceId.LIGHT, floatArrayOf(27f, nan, nan)))
        assertFalse(hasFiniteUsedAxes(DataSourceId.PROXIMITY, floatArrayOf(Float.NEGATIVE_INFINITY)))
        assertFalse(hasFiniteUsedAxes(DataSourceId.LIGHT, floatArrayOf()))
    }

    @Test
    fun otherTypesCheckTheAxesWithKnownMeaning() {
        // 有 DataSourceId 的类型沿用上面的规则
        assertEquals(1, usedAxisCount(SensorTypes[Sensor.TYPE_LIGHT], 3))
        // 未校准陀螺仪：六个分量都有含义
        assertEquals(6, usedAxisCount(SensorTypes[Sensor.TYPE_GYROSCOPE_UNCALIBRATED], 6))
        // 心率只有一个
        assertEquals(1, usedAxisCount(SensorTypes[Sensor.TYPE_HEART_RATE], 16))
        // 厂商私有：不知道哪些有意义，整个数组都查
        assertEquals(16, usedAxisCount(null, 16))
        assertFalse(hasFiniteValues(floatArrayOf(1f, 2f, nan), usedAxisCount(null, 3)))
        assertTrue(hasFiniteValues(floatArrayOf(1f, 2f, 0f), usedAxisCount(null, 3)))
        assertFalse(hasFiniteValues(floatArrayOf(), 0))
    }
}
