package dev.toolbox.feature.datasource

import dev.toolbox.R
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.RollingHistory
import dev.toolbox.core.source.battery.BatteryHealth
import dev.toolbox.core.source.battery.BatteryPlugged
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatteryState
import dev.toolbox.core.source.battery.BatteryStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryDetailModelTest {

    private val state = BatteryState(
        levelPercent = 76,
        status = BatteryStatus.DISCHARGING,
        plugged = BatteryPlugged.NONE,
        health = BatteryHealth.GOOD,
        voltageVolts = 4.12f,
        temperatureCelsius = 31.4f,
        technology = "Li-poly",
        cycleCount = 214,
    )

    private val labels = listOf(
        R.string.source_battery_voltage,
        R.string.source_battery_power,
        R.string.source_battery_temperature,
        R.string.source_battery_level,
        R.string.source_battery_status,
        R.string.source_battery_cycle_count,
        R.string.source_battery_plugged,
        R.string.source_battery_health,
        R.string.source_battery_technology,
    )

    @Test
    fun `fields follow the design order and units`() {
        val fields = batteryFields(BatteryReading(-412f, state, 0L))
        assertEquals(labels, fields.map { it.label })
        assertEquals(
            listOf(
                InfoValue.Quantity("4.12", R.string.source_battery_unit_volt),
                InfoValue.Quantity("1.70", R.string.source_battery_unit_watt),
                InfoValue.Quantity("31.4", R.string.unit_celsius),
                InfoValue.Count(R.string.source_battery_level_value, 76),
                InfoValue.Res(R.string.source_battery_status_discharging),
                InfoValue.Text("214"),
                InfoValue.Res(R.string.source_battery_plugged_none),
                InfoValue.Res(R.string.source_battery_health_good),
                InfoValue.Text("Li-poly"),
            ),
            fields.map { it.value },
        )
    }

    @Test
    fun `missing values are dashes, including cycle count before Android 14`() {
        assertTrue(batteryFields(null).all { it.value == InfoValue.Missing })
        assertEquals(labels, batteryFields(null).map { it.label })
        val old = batteryFields(BatteryReading(-412f, state.copy(cycleCount = null), 0L))
        assertEquals(InfoValue.Missing, old.single { it.label == R.string.source_battery_cycle_count }.value)
        // 不上报电流：功率也没有，其余照常
        val noCurrent = batteryFields(BatteryReading(null, state, 0L))
        assertEquals(InfoValue.Missing, noCurrent.single { it.label == R.string.source_battery_power }.value)
        assertEquals(
            InfoValue.Quantity("4.12", R.string.source_battery_unit_volt),
            noCurrent.single { it.label == R.string.source_battery_voltage }.value,
        )
    }

    @Test
    fun `current is whole milliamps with a real minus sign`() {
        assertEquals("−412", batteryCurrentText(BatteryReading(-412.4f, state, 0L)))
        assertEquals("1830", batteryCurrentText(BatteryReading(1829.6f, state, 0L)))
        assertEquals("0", batteryCurrentText(BatteryReading(-0.3f, state, 0L)))
        assertNull(batteryCurrentText(BatteryReading(null, state, 0L)))
        assertNull(batteryCurrentText(null))
    }

    @Test
    fun `unsupported current is only known once a reading arrived`() {
        assertFalse(BatteryDetailUiState().currentUnsupported)
        assertFalse(BatteryDetailUiState(reading = BatteryReading(-412f, state, 0L)).currentUnsupported)
        assertTrue(BatteryDetailUiState(reading = BatteryReading(null, state, 0L)).currentUnsupported)
    }

    private fun snapshot(vararg values: Float): HistorySnapshot {
        val h = RollingHistory(1)
        values.forEachIndexed { i, v -> h.add(i * 250_000_000L, floatArrayOf(v)) }
        return h.snapshot()
    }

    @Test
    fun `chart span always includes zero and rounds to readable ends`() {
        assertEquals(ChartSpan(-600f, 0f), batterySpan(snapshot(-412f, -380f, -405f)))
        assertEquals(ChartSpan(0f, 2000f), batterySpan(snapshot(1830f, 1790f)))
        // 电流几乎为 0 时至少 100 mA 宽，以 0 为中心
        assertEquals(ChartSpan(-50f, 50f), batterySpan(snapshot(-2f, -1f)))
        assertNull(batterySpan(HistorySnapshot.empty(1)))
    }
}
