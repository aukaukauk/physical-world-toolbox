package dev.toolbox.feature.datasource

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.battery.BatteryHealth
import dev.toolbox.core.source.battery.BatteryPlugged
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatteryState
import dev.toolbox.core.source.battery.BatteryStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryDetailRecordingTest {

    private val out = DoubleArray(BatteryDetailRecording.COLUMNS.size)

    @Test
    fun `first six columns match the battery tool`() {
        // 和「充电与电池」工具（feature/battery/BatteryRecording）同一个数据源：标识、名称、单位一样
        val tool = listOf(
            RecordColumn("voltage", "电池电压", "V"),
            RecordColumn("current", "电池电流（充电为正、放电为负）", "mA"),
            RecordColumn("power", "电池功率（充电为正、放电为负）", "W"),
            RecordColumn("temperature", "电池温度", "°C"),
            RecordColumn("level", "电量", "%"),
            RecordColumn("status", "充电状态（0 放电中 / 1 充电中 / 2 接着电源未充电 / 3 已充满）", null),
        )
        assertEquals(tool, BatteryDetailRecording.COLUMNS.take(6))
        val keys = BatteryDetailRecording.COLUMNS.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun `a discharging reading fills every column`() {
        val state = BatteryState(
            levelPercent = 76,
            status = BatteryStatus.DISCHARGING,
            plugged = BatteryPlugged.NONE,
            health = BatteryHealth.GOOD,
            voltageVolts = 4.0f,
            temperatureCelsius = 31.5f,
            cycleCount = 214,
        )
        BatteryDetailRecording.fill(BatteryReading(-500f, state, 0L), out)
        assertEquals(4.0, out[0], 1e-6)
        assertEquals(-500.0, out[1], 1e-6)
        assertEquals(-2.0, out[2], 1e-6) // 功率跟着电流带负号
        assertEquals(31.5, out[3], 1e-6)
        assertEquals(76.0, out[4], 0.0)
        assertEquals(0.0, out[5], 0.0)
        assertEquals(0.0, out[6], 0.0)
        assertEquals(0.0, out[7], 0.0)
        assertEquals(214.0, out[8], 0.0)
    }

    @Test
    fun `missing values are nan, not zero`() {
        BatteryDetailRecording.fill(BatteryReading(null, BatteryState.UNKNOWN, 0L), out)
        assertTrue(out.all { it.isNaN() })
        BatteryDetailRecording.fill(
            BatteryReading(
                1200f,
                BatteryState(status = BatteryStatus.UNKNOWN, health = BatteryHealth.UNKNOWN, plugged = BatteryPlugged.AC),
                0L,
            ),
            out,
        )
        assertEquals(1200.0, out[1], 0.0)
        assertTrue(out[2].isNaN()) // 没有电压就没有功率
        assertTrue(out[5].isNaN())
        assertEquals(1.0, out[6], 0.0)
        assertTrue(out[7].isNaN())
    }

    @Test
    fun `codes cover every enum value`() {
        assertEquals(
            listOf(0.0, 1.0, 2.0, 3.0, 4.0, 5.0),
            BatteryPlugged.entries.map(BatteryDetailRecording::pluggedCode),
        )
        assertEquals(6, BatteryHealth.entries.map(BatteryDetailRecording::healthCode).count { !it.isNaN() })
    }
}
