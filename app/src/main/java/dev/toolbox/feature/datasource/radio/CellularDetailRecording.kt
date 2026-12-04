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
 * - 信号来自数据源的主读数那一路（`CellularReading.primary`）：5G NSA 时是 LTE 锚点，NR 的几列留空，
 *   「制式」一列写 2（5G NSA）。
 * - 小区身份（PCI / PSC / BSIC / CPID、信道号、频段、带宽）要精确位置权限，没有时这几列留空，录制照常。
 *   和页面一样取已注册的、和信号同一制式的小区；切换的瞬间两者不一致时不混用（留空）。
 * - 每条信号读数一行：调制解调器几秒才报一次（变了才报），读数不变时没有新行。
 */
object CellularDetailRecording {

    val COLUMNS: List<RecordColumn> = listOf(
        RecordColumn("state", "服务状态（0 飞行模式 / 1 没有 SIM 卡 / 2 无服务 / 3 在服务中）", null),
        RecordColumn(
            "mode",
            "制式（1 5G SA / 2 5G NSA（信号是 LTE 锚点的） / 3 LTE / 4 WCDMA / 5 TD-SCDMA / 6 GSM / 7 CDMA）",
            null,
        ),
        RecordColumn("lte_rsrp", "LTE RSRP（参考信号接收功率）", "dBm"),
        RecordColumn("lte_rsrq", "LTE RSRQ（参考信号接收质量）", "dB"),
        RecordColumn("lte_rssnr", "LTE RS-SINR（RSSNR）", "dB"),
        RecordColumn("nr_ss_rsrp", "NR SS-RSRP", "dBm"),
        RecordColumn("nr_ss_rsrq", "NR SS-RSRQ", "dB"),
        RecordColumn("nr_ss_sinr", "NR SS-SINR", "dB"),
        RecordColumn("wcdma_rscp", "WCDMA RSCP", "dBm"),
        RecordColumn("wcdma_ecno", "WCDMA Ec/No", "dB"),
        RecordColumn("tdscdma_rscp", "TD-SCDMA RSCP", "dBm"),
        RecordColumn("gsm_rssi", "GSM RSSI", "dBm"),
        RecordColumn("cdma_rssi", "CDMA RSSI", "dBm"),
        RecordColumn("slot", "卡槽（从 1 起）", null),
        RecordColumn("cell_pci", "服务小区标识（LTE / NR 的 PCI、WCDMA 的 PSC、GSM 的 BSIC、TD-SCDMA 的 CPID；需要精确位置权限）", null),
        RecordColumn("cell_channel", "服务小区信道号（LTE 的 EARFCN、NR 的 NR-ARFCN、WCDMA / TD-SCDMA 的 UARFCN、GSM 的 ARFCN；需要精确位置权限）", null),
        RecordColumn("cell_band", "服务小区频段号（LTE 的 B 后面、NR 的 n 后面的数字，报了几个时取第一个；需要精确位置权限）", null),
        RecordColumn("cell_bandwidth", "服务小区带宽（只有 LTE 报告；需要精确位置权限）", "MHz"),
    )

    fun stateCode(state: CellState?): Double = when (state) {
        CellState.AIRPLANE -> 0.0
        CellState.NO_SIM -> 1.0
        CellState.NO_SERVICE -> 2.0
        CellState.IN_SERVICE -> 3.0
        null -> Double.NaN
    }

    fun modeCode(mode: CellMode?): Double = when (mode) {
        CellMode.NR_SA -> 1.0
        CellMode.NR_NSA -> 2.0
        CellMode.LTE -> 3.0
        CellMode.WCDMA -> 4.0
        CellMode.TDSCDMA -> 5.0
        CellMode.GSM -> 6.0
        CellMode.CDMA -> 7.0
        null -> Double.NaN
    }

    /**
     * 把一条信号读数和最近一次小区信息填进 [out]（长度等于 [COLUMNS]）。
     *
     * @param cells 最近一次小区信息；没有精确位置权限、还没读到时为 null。
     */
    fun fill(reading: CellularReading, cells: CellInfoSnapshot?, out: DoubleArray) {
        out.fill(Double.NaN)
        out[0] = stateCode(reading.state)
        out[1] = modeCode(reading.mode)
        val signal = reading.primary
        when (signal?.rat) {
            CellRat.LTE -> {
                out[2] = signal.power.orNaN()
                out[3] = signal.quality.orNaN()
                out[4] = signal.sinr.orNaN()
            }
            CellRat.NR -> {
                out[5] = signal.power.orNaN()
                out[6] = signal.quality.orNaN()
                out[7] = signal.sinr.orNaN()
            }
            CellRat.WCDMA -> {
                out[8] = signal.power.orNaN()
                out[9] = signal.quality.orNaN()
            }
            CellRat.TDSCDMA -> out[10] = signal.power.orNaN()
            CellRat.GSM -> out[11] = signal.power.orNaN()
            CellRat.CDMA -> out[12] = signal.power.orNaN()
            null -> Unit
        }
        out[13] = reading.slotIndex?.let { it + 1 }.orNaN()
        // 没有信号（飞行模式、无服务）时不写小区身份：那是之前的小区
        val rat = signal?.rat ?: return
        val cell = cells?.let { CellularMath.servingCell(it.cells, rat) }?.takeIf { it.rat == rat }
        if (cell != null) {
            out[14] = cell.pci.orNaN()
            out[15] = cell.channel.orNaN()
            out[16] = bandNumber(cell.rat, cell.bands, cell.channel).orNaN()
            out[17] = cell.bandwidthKhz?.takeIf { cell.rat == CellRat.LTE }?.let { CellularMath.bandwidthMhz(it) }
                ?.toDoubleOrNull() ?: Double.NaN
        }
    }

    /** 频段号：系统报告的第一个；LTE 没报告时按 EARFCN 推（和页面上的频段一样）；其余制式不推。 */
    fun bandNumber(rat: CellRat, bands: List<Int>, channel: Int?): Int? {
        bands.firstOrNull { it > 0 }?.let { return it }
        if (rat != CellRat.LTE) return null
        return channel?.let(CellularMath::lteBandOf)
    }
}
