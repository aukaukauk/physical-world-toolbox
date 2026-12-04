package dev.toolbox.feature.datasource

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatteryState

/** 电流的纵轴至少这么宽（mA）：电流几乎不变时不把几毫安的抖动放大成满屏锯齿。 */
const val BATTERY_MIN_SPAN_MILLIAMPS = 100f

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
    val laterHint: LaterAction? = null,
) {
    /** 收到了读数，但本机不上报电流：读数区换成原因，不画曲线。其余各项照常。 */
    val currentUnsupported: Boolean get() = reading != null && reading.currentMilliAmps == null
}

/** 键值格里的一项：项目名和值。 */
data class BatteryField(@StringRes val label: Int, val value: InfoValue)

/**
 * 电池页的键值格，按稿子的顺序：电压、功率、温度、电量、状态、循环次数、电源、健康、类型。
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

/**
 * 电流曲线的纵轴：按最近 10 秒的数据自动取整（[AxisPolicy.Nice]），总是包含 0（看得出是充电还是放电），
 * 至少 [BATTERY_MIN_SPAN_MILLIAMPS] 宽。放电 −412 mA 时是 −600 到 0。没有数据时为 null。纯函数，单元测试覆盖。
 */
fun batterySpan(snapshot: HistorySnapshot): ChartSpan? {
    val (lo, hi) = snapshot.extent(0..0, withMagnitude = false) ?: return null
    return resolveSpan(AxisPolicy.Nice(BATTERY_MIN_SPAN_MILLIAMPS), lo, hi, references = BATTERY_REFERENCE_LINES)
}

/** 曲线上画一条 0 的参考线：线在上面是充电，在下面是放电。 */
val BATTERY_REFERENCE_LINES: List<Float> = listOf(0f)
