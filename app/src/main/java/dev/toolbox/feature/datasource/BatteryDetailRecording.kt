package dev.toolbox.feature.datasource

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.battery.BatteryHealth
import dev.toolbox.core.source.battery.BatteryPlugged
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.tr
import dev.toolbox.feature.battery.BatteryRecording

/**
 * 电池数据源页的录制：列定义、一条读数到一行的映射。纯逻辑，单元测试覆盖。
 *
 * 和「充电与电池」工具是同一个数据源：前六列就是 [BatteryRecording] 的，后面再加这一页多显示的原始量：电源、健康、循环次数。
 * 电流的正负号是数据源按充电状态归一化以后的（充电为正、放电为负）；功率跟着电流带正负号。拿不到的量是空格子。
 *
 * 录制每秒最多一行（[MIN_ROW_INTERVAL_NANOS]，和工具一样）；「导出 CSV」的最近 10 秒是每条读数一行（约每秒 4 行）。
 */
object BatteryDetailRecording {

    val COLUMNS: List<RecordColumn> get() = BatteryRecording.COLUMNS + listOf(
        RecordColumn("plugged", tr("电源（0 未接 / 1 交流充电器 / 2 USB / 3 无线 / 4 底座 / 5 其他）", "Power source (0 none / 1 AC / 2 USB / 3 wireless / 4 dock / 5 other)"), null),
        RecordColumn("health", tr("电池健康（0 良好 / 1 过热 / 2 损坏 / 3 过压 / 4 故障 / 5 过冷）", "Battery health (0 good / 1 overheated / 2 dead / 3 over-voltage / 4 failure / 5 cold)"), null),
        RecordColumn("cycle_count", tr("充放电循环次数（Android 14 起）", "Charge cycle count (Android 14 or later)"), tr("次", "cycles")),
    )

    /** 每秒最多留一行，和工具一样。 */
    const val MIN_ROW_INTERVAL_NANOS = BatteryRecording.MIN_ROW_INTERVAL_NANOS

    /** 把 [reading] 填进 [out]（长度等于 [COLUMNS]），没有的量填 NaN。 */
    fun fill(reading: BatteryReading, out: DoubleArray) {
        BatteryRecording.fill(reading, out)
        val s = reading.state
        out[6] = pluggedCode(s.plugged)
        out[7] = healthCode(s.health)
        out[8] = s.cycleCount.orNaN()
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
