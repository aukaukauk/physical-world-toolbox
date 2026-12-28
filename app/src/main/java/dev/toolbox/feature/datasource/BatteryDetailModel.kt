package dev.toolbox.feature.datasource

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatteryState
import dev.toolbox.ui.components.ChartRange

/**
 * 电流图表的纵轴：总是包含 0（在上面是充电，在下面是放电），至少 100 mA 宽，电流几乎不变时不把几毫安的抖动放大成满屏锯齿。
 */
internal val BATTERY_RANGE = ChartRange.Auto(minSpan = 100f, includeZero = true)

/** 电流取整数毫安；电压、功率两位小数；温度一位小数。 */
internal val BATTERY_CURRENT_STYLE = NumberStyle(0)
internal val BATTERY_VOLTAGE_STYLE = NumberStyle(2)
internal val BATTERY_POWER_STYLE = NumberStyle(2)
internal val BATTERY_TEMPERATURE_STYLE = NumberStyle(1)

/**
 * 电池数据源页的状态。纯数据，预览可以直接构造。
 *
 * @property present 本机有没有电池。
 * @property reading 最近一条读数；还没有时为 null（页面刚展开、还没订阅上）。
 */
data class BatteryDetailUiState(
    val present: Boolean = true,
    val reading: BatteryReading? = null,
    val tools: List<ToolChip> = emptyList(),
) {
    /** 收到了读数，但本机不上报电流：读数区换成原因，不画图表。其余各项照常。 */
    val currentUnsupported: Boolean get() = reading != null && reading.currentMilliAmps == null
}

/** 资料卡里的一项：项目名和值。 */
data class BatteryField(@StringRes val label: Int, val value: InfoValue)

/**
 * 电池页资料卡的各项，按顺序：电压、功率、温度、电量、状态、循环次数、电源、健康、类型。
 * 系统没给的写「—」（循环次数在 Android 14 以下总是「—」）。还没有读数时全是「—」。纯函数，单元测试覆盖。
 */
fun batteryFields(reading: BatteryReading?): List<BatteryField> {
    val s = reading?.state ?: BatteryState.UNKNOWN
    fun number(value: Float?, style: NumberStyle, @StringRes unit: Int): InfoValue =
        value?.let { DetailFormat.value(it, style) }?.let { InfoValue.Quantity(it, unit) } ?: InfoValue.Missing
    return listOf(
        BatteryField(R.string.source_battery_voltage, number(s.voltageVolts, BATTERY_VOLTAGE_STYLE, R.string.source_battery_unit_volt)),
        BatteryField(R.string.source_battery_power, number(reading?.powerWatts, BATTERY_POWER_STYLE, R.string.source_battery_unit_watt)),
        BatteryField(R.string.source_battery_temperature, number(s.temperatureCelsius, BATTERY_TEMPERATURE_STYLE, R.string.unit_celsius)),
        BatteryField(
            R.string.source_battery_level,
            s.levelPercent?.let { InfoValue.Count(R.string.source_battery_level_value, it) } ?: InfoValue.Missing,
        ),
        BatteryField(R.string.source_battery_status, s.status?.let { InfoValue.Res(it.label) } ?: InfoValue.Missing),
        BatteryField(R.string.source_battery_cycle_count, s.cycleCount?.let { InfoValue.Text(it.toString()) } ?: InfoValue.Missing),
        BatteryField(R.string.source_battery_plugged, s.plugged?.let { InfoValue.Res(it.label) } ?: InfoValue.Missing),
        BatteryField(R.string.source_battery_health, s.health?.let { InfoValue.Res(it.label) } ?: InfoValue.Missing),
        BatteryField(R.string.source_battery_technology, s.technology?.let { InfoValue.Text(it) } ?: InfoValue.Missing),
    )
}

/** 主读数：整数毫安，负号用 U+2212。没有读数或不支持时为 null，页面写「—」。 */
fun batteryCurrentText(reading: BatteryReading?): String? =
    reading?.currentMilliAmps?.let { DetailFormat.value(it, BATTERY_CURRENT_STYLE) }
