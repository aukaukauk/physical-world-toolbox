package dev.toolbox.feature.datasource.radio

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.cellular.CellInfoSnapshot
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.CellularMath
import dev.toolbox.core.source.cellular.CellularReading
import dev.toolbox.core.tr
import dev.toolbox.feature.cellsignal.CellRecording
import dev.toolbox.feature.datasource.orNaN

/**
 * 蜂窝小区数据源页的录制。纯逻辑，单元测试覆盖。
 *
 * 一条记录的列在开始时就定了，录制中制式可能切换（LTE ↔ NR、掉到 WCDMA / GSM）。所以页面会显示的各制式指标
 * **各占一列**，当前制式没有的格子留空；另有一列写当时的制式（编码在列名里）、一列写服务状态。
 *
 * 前 16 列和蜂窝信号工具（`feature/cellsignal/CellRecording.kt`）的列一样：同样的 key、名称、单位、
 * 顺序和编码，两边录下来的 CSV 可以用同一套脚本处理（各写一份，不跨包引用；单元测试逐项核对编码）。
 * 后面多两列这一页才显示的量：频段号、带宽。
 *
 * - 信号来自数据源的主读数那一路（`CellularReading.primary`）：5G NSA 时是 LTE 锚点，NR 的几列留空，
 *   「制式」一列写 6（5G NSA）。
 * - 不在服务中（飞行模式、没有 SIM 卡、无服务）时照常记行：只有「服务状态」「卡槽」两列可能有值。
 * - 小区身份（PCI / PSC / BSIC / CPID、信道号、频段、带宽）要精确位置权限，没有时这几列留空，录制照常。
 *   和页面一样取已注册的、和信号同一制式的小区；切换的瞬间两者不一致时不混用（留空）。
 * - 每条信号读数一行：调制解调器几秒才报一次（变了才报），读数不变时没有新行；开始录制时先记一行当时的读数。
 */
object CellularDetailRecording {

    const val BAND = 16
    const val BANDWIDTH = 17

    /** 前面和工具页的一样，多最后两列。 */
    val COLUMNS: List<RecordColumn> get() = CellRecording.COLUMNS + listOf(
        RecordColumn("band", tr("服务小区频段号（LTE 的 B、NR 的 n 后面的数字，报了几个时取第一个）", "Serving cell band number (the digits after B in LTE or n in NR; the first if several are reported)"), null),
        RecordColumn("bandwidth", tr("服务小区带宽（只有 LTE 报告）", "Serving cell bandwidth (reported on LTE only)"), "MHz"),
    )

    /**
     * 把一条信号读数和最近一次小区信息填进 [out]（长度等于 [COLUMNS]）。
     *
     * @param cells 最近一次小区信息；没有精确位置权限、还没读到时为 null。
     */
    fun fill(reading: CellularReading, cells: CellInfoSnapshot?, out: DoubleArray) {
        val rat = CellRecording.fillSignal(reading, out)?.rat ?: return
        // 太久没更新的不当成现在的
        val fresh = cells?.takeIf { reading.timestampNanos - it.timestampNanos <= CellRecording.CELL_INFO_STALE_NANOS }
        val cell = fresh?.let { CellularMath.servingCell(it.cells, rat) }?.takeIf { it.rat == rat } ?: return
        out[CellRecording.PCI] = cell.pci.orNaN()
        out[CellRecording.CHANNEL] = cell.channel.orNaN()
        out[BAND] = bandNumber(cell.rat, cell.bands, cell.channel).orNaN()
        out[BANDWIDTH] = cell.bandwidthKhz?.takeIf { cell.rat == CellRat.LTE }?.let { CellularMath.bandwidthMhz(it) }
            ?.toDoubleOrNull() ?: Double.NaN
    }

    /** 频段号：系统报告的第一个；LTE 没报告时按 EARFCN 推（和页面上的频段一样）；其余制式不推。 */
    fun bandNumber(rat: CellRat, bands: List<Int>, channel: Int?): Int? {
        bands.firstOrNull { it > 0 }?.let { return it }
        if (rat != CellRat.LTE) return null
        return channel?.let(CellularMath::lteBandOf)
    }
}
