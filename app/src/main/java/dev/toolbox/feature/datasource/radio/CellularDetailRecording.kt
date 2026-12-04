package dev.toolbox.feature.datasource.radio

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.cellular.CellInfoSnapshot
import dev.toolbox.core.source.cellular.CellMode
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.CellState
import dev.toolbox.core.source.cellular.CellularMath
import dev.toolbox.core.source.cellular.CellularReading
import dev.toolbox.feature.datasource.orNaN

/**
 * 蜂窝小区数据源页的录制。纯逻辑，单元测试覆盖。
 *
 * 一条记录的列在开始时就定了，录制中制式可能切换（LTE ↔ NR、掉到 WCDMA / GSM）。所以页面会显示的各制式指标
 * **各占一列**，当前制式没有的格子留空；另有一列写当时的制式（编码在列名里）、一列写服务状态。
 *
 * 前 16 列和蜂窝信号工具（`feature/cellsignal/CellSignalRecording.kt`）的列一样：同样的 key、名称、单位、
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

    const val SERVICE = 0
    const val MODE = 1
    const val SLOT = 2
    const val LTE_RSRP = 3
    const val LTE_RSRQ = 4
    const val LTE_RSSNR = 5
    const val NR_SS_RSRP = 6
    const val NR_SS_RSRQ = 7
    const val NR_SS_SINR = 8
    const val WCDMA_RSCP = 9
    const val WCDMA_ECNO = 10
    const val TDSCDMA_RSCP = 11
    const val GSM_RSSI = 12
    const val CDMA_RSSI = 13
    const val PCI = 14
    const val CHANNEL = 15
    const val BAND = 16
    const val BANDWIDTH = 17

    /** 顺序和上面的下标一致。 */
    val COLUMNS: List<RecordColumn> = listOf(
        RecordColumn("service", "服务状态（1 在服务中，0 无服务，−1 没有 SIM 卡，−2 飞行模式）", null),
        RecordColumn("mode", "制式（1 GSM，2 CDMA，3 WCDMA，4 TD-SCDMA，5 LTE，6 5G NSA，7 5G SA）", null),
        RecordColumn("slot", "数据卡卡槽（1 = SIM 1）", null),
        RecordColumn("lte_rsrp", "LTE RSRP", "dBm"),
        RecordColumn("lte_rsrq", "LTE RSRQ", "dB"),
        RecordColumn("lte_rssnr", "LTE RSSNR（SINR）", "dB"),
        RecordColumn("nr_ss_rsrp", "5G SS-RSRP", "dBm"),
        RecordColumn("nr_ss_rsrq", "5G SS-RSRQ", "dB"),
        RecordColumn("nr_ss_sinr", "5G SS-SINR", "dB"),
        RecordColumn("wcdma_rscp", "WCDMA RSCP", "dBm"),
        RecordColumn("wcdma_ecno", "WCDMA Ec/No", "dB"),
        RecordColumn("tdscdma_rscp", "TD-SCDMA RSCP", "dBm"),
        RecordColumn("gsm_rssi", "GSM RSSI", "dBm"),
        RecordColumn("cdma_rssi", "CDMA RSSI", "dBm"),
        RecordColumn("pci", "服务小区 PCI（WCDMA 为 PSC，TD-SCDMA 为 CPID，GSM 为 BSIC）", null),
        RecordColumn("channel", "服务小区信道号（EARFCN / NR-ARFCN / UARFCN / ARFCN）", null),
        RecordColumn("band", "服务小区频段号（LTE 的 B、NR 的 n 后面的数字，报了几个时取第一个）", null),
        RecordColumn("bandwidth", "服务小区带宽（只有 LTE 报告）", "MHz"),
    )

    /** 「服务状态」一列的编码；还不知道为 NaN。 */
    fun serviceCode(state: CellState?): Double = when (state) {
        CellState.IN_SERVICE -> 1.0
        CellState.NO_SERVICE -> 0.0
        CellState.NO_SIM -> -1.0
        CellState.AIRPLANE -> -2.0
        null -> Double.NaN
    }

    /** 「制式」一列的编码，大致按代际从低到高；没有制式为 NaN。 */
    fun modeCode(mode: CellMode?): Double = when (mode) {
        CellMode.GSM -> 1.0
        CellMode.CDMA -> 2.0
        CellMode.WCDMA -> 3.0
        CellMode.TDSCDMA -> 4.0
        CellMode.LTE -> 5.0
        CellMode.NR_NSA -> 6.0
        CellMode.NR_SA -> 7.0
        null -> Double.NaN
    }

    /**
     * 把一条信号读数和最近一次小区信息填进 [out]（长度等于 [COLUMNS]）。
     *
     * @param cells 最近一次小区信息；没有精确位置权限、还没读到时为 null。
     */
    fun fill(reading: CellularReading, cells: CellInfoSnapshot?, out: DoubleArray) {
        out.fill(Double.NaN)
        out[SERVICE] = serviceCode(reading.state)
        out[SLOT] = reading.slotIndex?.let { it + 1 }.orNaN()
        // 不在服务中时不写制式、指标和小区身份：那是之前的
        val signal = reading.primary?.takeIf { reading.state == CellState.IN_SERVICE } ?: return
        out[MODE] = modeCode(reading.mode)
        when (signal.rat) {
            CellRat.LTE -> {
                out[LTE_RSRP] = signal.power.orNaN()
                out[LTE_RSRQ] = signal.quality.orNaN()
                out[LTE_RSSNR] = signal.sinr.orNaN()
            }
            CellRat.NR -> {
                out[NR_SS_RSRP] = signal.power.orNaN()
                out[NR_SS_RSRQ] = signal.quality.orNaN()
                out[NR_SS_SINR] = signal.sinr.orNaN()
            }
            CellRat.WCDMA -> {
                out[WCDMA_RSCP] = signal.power.orNaN()
                out[WCDMA_ECNO] = signal.quality.orNaN()
            }
            CellRat.TDSCDMA -> out[TDSCDMA_RSCP] = signal.power.orNaN()
            CellRat.GSM -> out[GSM_RSSI] = signal.power.orNaN()
            CellRat.CDMA -> out[CDMA_RSSI] = signal.power.orNaN()
        }
        val rat = signal.rat
        val cell = cells?.let { CellularMath.servingCell(it.cells, rat) }?.takeIf { it.rat == rat } ?: return
        out[PCI] = cell.pci.orNaN()
        out[CHANNEL] = cell.channel.orNaN()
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
