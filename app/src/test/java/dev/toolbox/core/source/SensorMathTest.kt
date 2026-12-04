package dev.toolbox.core.source

import android.hardware.Sensor
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.SensorTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorMathTest {

    @Test
    fun `magnitude of a 3-4-12 vector is 13`() {
        assertEquals(13f, SensorMath.magnitude(floatArrayOf(3f, 4f, 12f)), 1e-5f)
    }

    @Test
    fun `magnitude ignores extra components`() {
        // 旋转向量有 4 到 5 个分量，合成值只看前三个
        assertEquals(5f, SensorMath.magnitude(floatArrayOf(3f, 4f, 0f, 0.7f, -1f)), 1e-5f)
    }

    @Test
    fun `primary value is magnitude for vectors and first value for scalars`() {
        assertEquals(13f, SensorMath.primaryValue(DataSourceId.MAGNETIC_FIELD, floatArrayOf(3f, 4f, 12f))!!, 1e-5f)
        assertEquals(318f, SensorMath.primaryValue(DataSourceId.LIGHT, floatArrayOf(318f))!!, 0f)
        assertNull(SensorMath.primaryValue(DataSourceId.MICROPHONE, floatArrayOf(1f)))
        assertNull(SensorMath.primaryValue(DataSourceId.LIGHT, floatArrayOf()))
    }

    @Test
    fun `inventory lists only present data-layer sources in order`() {
        val inventory = HardwareInventory(setOf(Hardware.LIGHT, Hardware.ACCELEROMETER, Hardware.MICROPHONE))
        assertEquals(
            listOf(DataSourceId.ACCELEROMETER, DataSourceId.LIGHT, DataSourceId.MICROPHONE),
            inventory.dataLayer,
        )
        assertTrue(inventory.has(DataSourceId.LIGHT))
        assertFalse(inventory.has(DataSourceId.PRESSURE))
    }

    @Test
    fun `every sensor data source maps to a sensor type`() {
        DataSources.SENSOR_SOURCES.forEach {
            assertTrue("$it", it.hardware in SENSOR_HARDWARE)
            // 类型说明表里的编号和硬件检测用的编号一致
            assertEquals("$it", SENSOR_HARDWARE.getValue(it.hardware), SensorTypes.typeOf(it))
        }
        assertEquals(9, DataSources.SENSOR_SOURCES.size)
    }

    @Test
    fun `primary value from type info agrees with data source ids`() {
        val accel = SensorTypes[Sensor.TYPE_ACCELEROMETER]
        assertEquals(13f, SensorMath.primaryValue(accel, floatArrayOf(3f, 4f, 12f))!!, 1e-5f)
        val uncal = SensorTypes[Sensor.TYPE_GYROSCOPE_UNCALIBRATED]
        assertEquals(5f, SensorMath.primaryValue(uncal, floatArrayOf(3f, 4f, 0f, 9f, 9f, 9f))!!, 1e-5f)
        val humidity = SensorTypes[Sensor.TYPE_RELATIVE_HUMIDITY]
        assertEquals(41f, SensorMath.primaryValue(humidity, floatArrayOf(41f))!!, 0f)
        // 四元数、厂商私有：没有主读数
        assertNull(SensorMath.primaryValue(SensorTypes[Sensor.TYPE_GAME_ROTATION_VECTOR], floatArrayOf(0f, 0f, 0f, 1f)))
        assertNull(SensorMath.primaryValue(null, floatArrayOf(1f, 2f)))
        assertNull(SensorMath.primaryValue(accel, floatArrayOf()))
    }

    @Test
    fun `home sources follow the new design order and keep pending rows`() {
        val inventory = HardwareInventory(
            setOf(Hardware.ACCELEROMETER, Hardware.LIGHT, Hardware.MICROPHONE, Hardware.WIFI, Hardware.VENDOR_SENSORS),
        )
        assertEquals(
            listOf(
                DataSourceId.ACCELEROMETER, DataSourceId.LIGHT, DataSourceId.MICROPHONE,
                DataSourceId.WIFI, DataSourceId.VENDOR_SENSORS,
            ),
            inventory.homeSources,
        )
        assertFalse(DataSourceId.WIFI.pending)
        assertFalse(DataSourceId.LIGHT.pending)
    }
}
