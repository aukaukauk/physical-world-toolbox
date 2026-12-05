package dev.toolbox.core.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VibrationSensitivityTest {

    @Test
    fun sensitiveToolsAreDerivedFromDeclaredSources() {
        val sensitive = ToolCatalog.all.filter(VibrationSensitivity::tool).map { it.id }.toSet()
        // 锁住推导结果：目录里加了数据源、改了声明时这里会提醒检查一遍
        assertEquals(
            setOf(
                // 麦克风
                ToolId.SOUND_LEVEL, ToolId.PITCH, ToolId.OSCILLOSCOPE, ToolId.SPECTRUM, ToolId.ACOUSTIC_STOPWATCH,
                ToolId.REVERB_RT60, ToolId.TIMEGRAPHER, ToolId.SONAR,
                ToolId.BOUNCING_BALL, ToolId.TAP_TEST, ToolId.ACOUSTIC_TACHOMETER, ToolId.MAINS_FREQUENCY, ToolId.DOPPLER,
                ToolId.PAIR_RANGING, ToolId.DTMF, ToolId.AUDIO_CHECK, ToolId.NOISE_RNG,
                // 加速度计、陀螺仪、旋转向量、计步
                ToolId.G_METER, ToolId.ATTITUDE, ToolId.VIBRATION_SPECTRUM, ToolId.PEDOMETER,
                ToolId.LEVEL, ToolId.HEIGHT_METER,
                ToolId.FREE_FALL, ToolId.FRICTION, ToolId.ELEVATOR, ToolId.JUMP_ROPE, ToolId.INDOOR_TRACK, ToolId.DICE,
                ToolId.SEXTANT, ToolId.VEHICLE_PERFORMANCE, ToolId.BLUETOOTH_HID,
                // 磁力计
                ToolId.COMPASS,
            ),
            sensitive,
        )
    }

    @Test
    fun recordingToolsThatAreNotSensitive() {
        for (id in listOf(
            ToolId.LIGHT_METER, ToolId.COLOR_TEMPERATURE, ToolId.ALTITUDE_PRESSURE, ToolId.SPEEDOMETER,
            ToolId.SKY_VIEW, ToolId.CELLULAR, ToolId.BATTERY,
        )) {
            assertFalse(id.name, VibrationSensitivity.tool(ToolCatalog[id]))
        }
    }

    @Test
    fun dataSources() {
        val sensitive = DataSourceId.entries.filter(VibrationSensitivity::source).toSet()
        assertEquals(
            setOf(
                DataSourceId.ACCELEROMETER, DataSourceId.LINEAR_ACCELERATION, DataSourceId.GRAVITY,
                DataSourceId.GYROSCOPE, DataSourceId.ROTATION_VECTOR, DataSourceId.MAGNETIC_FIELD,
                DataSourceId.MICROPHONE, DataSourceId.STEP_COUNTER, DataSourceId.VENDOR_SENSORS,
            ),
            sensitive,
        )
    }

    @Test
    fun sensorTypesDefaultToSensitive() {
        // 未校准加速度计、游戏旋转向量、方向角、厂商私有、不认识的编号
        for (type in listOf(35, 15, SensorTypes.TYPE_HEADING, SensorTypes.VENDOR_TYPE_BASE + 7, 999)) {
            assertTrue("type $type", VibrationSensitivity.sensorType(type))
        }
        // 光线、气压、距离、湿度、铰链角度
        for (type in listOf(5, 6, 8, 12, SensorTypes.TYPE_HINGE_ANGLE)) {
            assertFalse("type $type", VibrationSensitivity.sensorType(type))
        }
    }

    @Test
    fun sensorKeys() {
        assertTrue(VibrationSensitivity.source(SourceKey.Sensor(4, "gyro #2", "x", wakeUp = true)))
        assertFalse(VibrationSensitivity.source(SourceKey.Sensor(5, "light #2", "x", wakeUp = false)))
        assertTrue(VibrationSensitivity.source(SourceKey.Builtin(DataSourceId.MICROPHONE)))
    }
}
