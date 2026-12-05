package dev.toolbox.feature.mains

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.record.RecordColumn

/**
 * 电网频率表录什么：每秒一行（分析器每秒出一个结论时）。
 *
 * 没有读数的那一秒也写一行，频率和信噪比留空：看得出这一段没有读数，不然这一段在时间轴上就凭空消失了。
 * 标称频率录成一列（录制中不能切换，整条记录里是同一个值）。
 */
internal object MainsRecording {
    val SOURCE_KEY: String = SourceKey.Builtin(DataSourceId.MICROPHONE).encode()

    val COLUMNS = listOf(
        RecordColumn("mains_hz", "电网频率（最近 4–16 秒的平均）", "Hz"),
        RecordColumn("snr_db", "最强谱线高出底噪", "dB"),
        RecordColumn("lines", "用了几条谱线", null),
        RecordColumn("nominal_hz", "标称频率", "Hz"),
    )

    /** 一次结论 → 一行，写进 [out]（长度 = [COLUMNS] 的列数）。没有估计时前两列 NaN、谱线数写 0。 */
    fun fill(estimate: MainsEstimate?, nominalHz: Int, out: DoubleArray) {
        out[0] = estimate?.mainsHz ?: Double.NaN
        out[1] = estimate?.snrDb ?: Double.NaN
        out[2] = estimate?.multipliers?.size?.toDouble() ?: 0.0
        out[3] = nominalHz.toDouble()
    }
}
