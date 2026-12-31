package dev.toolbox.feature.battery

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatteryStatus
import dev.toolbox.core.tr

/**
 * 充电与电池的录制：列定义、一条读数到一行的映射、每秒最多一行的节流。纯逻辑，单元测试覆盖。
 *
 * 电流的正负号和页面一样，是数据源按充电状态归一化以后的（充电为正、放电为负，见 `BatteryCurrent.normalize`）；
 * 功率跟着电流带正负号（[signedPower]）。拿不到的量（本机不报电流、系统没给温度……）是空格子。
 */
object BatteryRecording {

    /** 充电状态一列里的数。和 [BatteryStatus] 一一对应，未知是空格子。写进列名，打开 CSV 就看得懂。 */
    const val STATUS_DISCHARGING = 0.0
    const val STATUS_CHARGING = 1.0
    const val STATUS_NOT_CHARGING = 2.0
    const val STATUS_FULL = 3.0

    val COLUMNS: List<RecordColumn> get() = listOf(
        RecordColumn("voltage", tr("电池电压", "Battery voltage"), "V"),
        RecordColumn("current", tr("电池电流（充电为正、放电为负）", "Battery current (positive charging, negative discharging)"), "mA"),
        RecordColumn("power", tr("电池功率（充电为正、放电为负）", "Battery power (positive charging, negative discharging)"), "W"),
        RecordColumn("temperature", tr("电池温度", "Battery temperature"), "°C"),
        RecordColumn("level", tr("电量", "Battery level"), "%"),
        RecordColumn("status", tr("充电状态（0 放电中 / 1 充电中 / 2 接着电源未充电 / 3 已充满）", "Charging status (0 discharging / 1 charging / 2 plugged in, not charging / 3 full)"), null),
    )

    /** 电池数据每秒约 4 条（电流轮询），录的时候每秒最多留一行。 */
    const val MIN_ROW_INTERVAL_NANOS = 950_000_000L

    /** 把 [reading] 填进 [out]（前几格按 [COLUMNS] 的顺序，后面多出的不动），没有的量填 `NaN`。 */
    fun fill(reading: BatteryReading, out: DoubleArray) {
        val s = reading.state
        out[0] = s.voltageVolts.orNaN()
        out[1] = reading.currentMilliAmps.orNaN()
        out[2] = signedPower(s.voltageVolts, reading.currentMilliAmps).orNaN()
        out[3] = s.temperatureCelsius.orNaN()
        out[4] = s.levelPercent?.toDouble() ?: Double.NaN
        out[5] = statusCode(s.status)
    }

    fun statusCode(status: BatteryStatus?): Double = when (status) {
        BatteryStatus.DISCHARGING -> STATUS_DISCHARGING
        BatteryStatus.CHARGING -> STATUS_CHARGING
        BatteryStatus.NOT_CHARGING -> STATUS_NOT_CHARGING
        BatteryStatus.FULL -> STATUS_FULL
        BatteryStatus.UNKNOWN, null -> Double.NaN
    }

    private fun Float?.orNaN(): Double = this?.takeIf { it.isFinite() }?.toDouble() ?: Double.NaN
}

