package dev.toolbox.feature.battery

import dev.toolbox.core.record.RowThrottle
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatteryState
import dev.toolbox.core.source.battery.BatteryStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryRecordingTest {
    @Test
    fun `queued samples and a rapid restart never consume the first in-session slot`() {
        val throttle = RowThrottle(BatteryRecording.MIN_ROW_INTERVAL_NANOS)
        val t = 30_000_000_000L
        assertFalse(throttle.tryPass(t - 1, t))
        assertTrue(throttle.tryPass(t + 20, t))
        assertFalse(throttle.tryPass(t + 21, t))
        val restart = t + 150_000_000L
        assertFalse(throttle.tryPass(restart - 1, restart))
        assertTrue(throttle.tryPass(restart, restart))
        assertFalse(throttle.tryPass(restart + 949_999_999L, restart))
        assertTrue(throttle.tryPass(restart + 950_000_000L, restart))
    }


    @Test fun columnKeysAreValidAndUnique() {
        val keys = BatteryRecording.COLUMNS.map { it.key }
        assertEquals(keys.size, keys.distinct().size)
        assertTrue(keys.all { Regex("[a-z0-9_]+").matches(it) })
        // 电流、功率的列名写明正负号的含义；状态码写明每个数是什么
        assertTrue(BatteryRecording.COLUMNS[1].label.contains("充电为正"))
        assertTrue(BatteryRecording.COLUMNS[2].label.contains("充电为正"))
        val status = BatteryRecording.COLUMNS[5].label
        listOf("0 放电中", "1 充电中", "2 接着电源未充电", "3 已充满").forEach { assertTrue(it, status.contains(it)) }
    }

    @Test fun fullReadingFillsEveryColumnWithSignedPower() {
        val reading = BatteryReading(
            currentMilliAmps = -500f,
            state = BatteryState(levelPercent = 76, status = BatteryStatus.DISCHARGING, voltageVolts = 4.0f, temperatureCelsius = 31.5f),
            timestampNanos = 1L,
        )
        val row = DoubleArray(BatteryRecording.COLUMNS.size)
        BatteryRecording.fill(reading, row)
        assertEquals(4.0, row[0], 1e-6)
        assertEquals(-500.0, row[1], 1e-6)
        assertEquals(-2.0, row[2], 1e-6) // 放电：功率也是负的
        assertEquals(31.5, row[3], 1e-6)
        assertEquals(76.0, row[4], 0.0)
        assertEquals(BatteryRecording.STATUS_DISCHARGING, row[5], 0.0)

        val charging = reading.copy(currentMilliAmps = 1500f, state = reading.state.copy(status = BatteryStatus.CHARGING))
        BatteryRecording.fill(charging, row)
        assertEquals(6.0, row[2], 1e-6)
        assertEquals(BatteryRecording.STATUS_CHARGING, row[5], 0.0)
    }

    @Test fun missingQuantitiesAreNaNNotZeroOrStale() {
        val row = DoubleArray(BatteryRecording.COLUMNS.size) { 42.0 } // 上一行留下的值不能沿用
        BatteryRecording.fill(BatteryReading(null, BatteryState.UNKNOWN, 1L), row)
        assertTrue(row.all { it.isNaN() })

        // 有电压没电流：功率也没有
        BatteryRecording.fill(BatteryReading(null, BatteryState(voltageVolts = 4.1f), 1L), row)
        assertEquals(4.1, row[0], 1e-6)
        assertTrue(row[1].isNaN())
        assertTrue(row[2].isNaN())
    }

    @Test fun statusCodes() {
        assertEquals(2.0, BatteryRecording.statusCode(BatteryStatus.NOT_CHARGING), 0.0)
        assertEquals(3.0, BatteryRecording.statusCode(BatteryStatus.FULL), 0.0)
        assertTrue(BatteryRecording.statusCode(BatteryStatus.UNKNOWN).isNaN())
        assertTrue(BatteryRecording.statusCode(null).isNaN())
    }

    @Test fun throttleKeepsAtMostOneRowPerSecondOfFourHertzReadings() {
        val t = RowThrottle(BatteryRecording.MIN_ROW_INTERVAL_NANOS)
        // 每 250 ms 一条、带一点抖动，录 10 秒
        val passed = (0 until 40).count { i -> t.tryPass(i * 250_000_000L + (i % 3) * 3_000_000L) }
        assertTrue("passed=$passed", passed in 9..10)

        t.reset()
        assertTrue(t.tryPass(5L)) // 新的一次录制：第一条一定放行
        assertFalse(t.tryPass(5L + 900_000_000L))
        assertTrue(t.tryPass(5L + 1_000_000_000L))
    }
}
