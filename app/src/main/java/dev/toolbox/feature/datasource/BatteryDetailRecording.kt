package dev.toolbox.feature.datasource

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.battery.BatteryHealth
import dev.toolbox.core.source.battery.BatteryMath
import dev.toolbox.core.source.battery.BatteryPlugged
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatteryStatus

/**
 * 电池数据源页的录制：列定义、一条读数到一行的映射。纯逻辑，单元测试覆盖。
 *
 * 和「充电与电池」工具（`feature/battery/BatteryRecording.kt`）是同一个数据源：前六列的标识、名称、单位、编码和那边一样
 * （照着写的一份，不跨包引用），后面再加这一页多显示的原始量：电源、健康、循环次数。
 * 电流的正负号是数据源按充电状态归一化以后的（充电为正、放电为负）；功率跟着电流带正负号。拿不到的量是空格子。
 *
 * 录制每秒最多一行（[MIN_ROW_INTERVAL_NANOS]，和工具一样）；「导出 CSV」的最近 10 秒是每条读数一行（约每秒 4 行）。
 */
object BatteryDetailRecording {

    val COLUMNS: List<RecordColumn> = listOf(
        RecordColumn("voltage", "电池电压", "V"),
        RecordColumn("current", "电池电流（充电为正、放电为负）", "mA"),
        RecordColumn("power", "电池功率（充电为正、放电为负）", "W"),
        RecordColumn("temperature", "电池温度", "°C"),
        RecordColumn("level", "电量", "%"),
        RecordColumn("status", "充电状态（0 放电中 / 1 充电中 / 2 接着电源未充电 / 3 已充满）", null),
        RecordColumn("plugged", "电源（0 未接 / 1 交流充电器 / 2 USB / 3 无线 / 4 底座 / 5 其他）", null),
        RecordColumn("health", "电池健康（0 良好 / 1 过热 / 2 损坏 / 3 过压 / 4 故障 / 5 过冷）", null),
        RecordColumn("cycle_count", "充放电循环次数（Android 14 起）", "次"),
    )

    /** 电池数据每秒约 4 条（电流轮询），录的时候每秒最多留一行。 */
    const val MIN_ROW_INTERVAL_NANOS = 950_000_000L

    /** 把 [reading] 填进 [out]（长度等于 [COLUMNS]），没有的量填 NaN。 */
    fun fill(reading: BatteryReading, out: DoubleArray) {
        val s = reading.state
        out[0] = s.voltageVolts.orNaN()
        out[1] = reading.currentMilliAmps.orNaN()
        out[2] = signedPower(s.voltageVolts, reading.currentMilliAmps).orNaN()
        out[3] = s.temperatureCelsius.orNaN()
        out[4] = s.levelPercent.orNaN()
        out[5] = statusCode(s.status)
        out[6] = pluggedCode(s.plugged)
        out[7] = healthCode(s.health)
        out[8] = s.cycleCount.orNaN()
    }

    /** 带正负号的功率（W）：[BatteryMath.powerWatts] 是绝对值，正负号跟电流走。 */
    fun signedPower(volts: Float?, milliAmps: Float?): Float? {
        val w = BatteryMath.powerWatts(volts, milliAmps) ?: return null
        return if (milliAmps != null && milliAmps < 0f && w > 0f) -w else w
    }

    fun statusCode(status: BatteryStatus?): Double = when (status) {
        BatteryStatus.DISCHARGING -> 0.0
        BatteryStatus.CHARGING -> 1.0
        BatteryStatus.NOT_CHARGING -> 2.0
        BatteryStatus.FULL -> 3.0
        BatteryStatus.UNKNOWN, null -> Double.NaN
    }

    fun pluggedCode(plugged: BatteryPlugged?): Double = when (plugged) {
        BatteryPlugged.NONE -> 0.0
        BatteryPlugged.AC -> 1.0
        BatteryPlugged.USB -> 2.0
        BatteryPlugged.WIRELESS -> 3.0
        BatteryPlugged.DOCK -> 4.0
        BatteryPlugged.OTHER -> 5.0
        null -> Double.NaN
    }

    fun healthCode(health: BatteryHealth?): Double = when (health) {
        BatteryHealth.GOOD -> 0.0
        BatteryHealth.OVERHEAT -> 1.0
        BatteryHealth.DEAD -> 2.0
        BatteryHealth.OVER_VOLTAGE -> 3.0
        BatteryHealth.FAILURE -> 4.0
        BatteryHealth.COLD -> 5.0
        BatteryHealth.UNKNOWN, null -> Double.NaN
    }
}
