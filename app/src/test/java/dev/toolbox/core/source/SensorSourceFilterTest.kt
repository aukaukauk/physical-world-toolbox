package dev.toolbox.core.source

import dev.toolbox.core.catalog.DataSourceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 传感器事件的非有限值过滤：只看这个传感器实际用到的分量。 */
class SensorSourceFilterTest {

    private val nan = Float.NaN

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
}
