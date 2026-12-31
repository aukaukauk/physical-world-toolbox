package dev.toolbox.feature.cellsignal

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.cellular.CellMode
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.CellSignal
import dev.toolbox.core.source.cellular.CellState
import dev.toolbox.core.source.cellular.CellularReading
import dev.toolbox.core.source.cellular.SimCellsSnapshot
import dev.toolbox.core.tr

/**
 * 蜂窝信号录什么：数据卡每报一次信号（调制解调器变了才报，几秒一次）记一行，不按固定节拍补行。
 *
 * - 各制式的指标各占一列（LTE 的 RSRP / RSRQ / RSSNR，NR 的 SS-RSRP / SS-RSRQ / SS-SINR，WCDMA 的 RSCP / Ec/No，
 *   TD-SCDMA 的 RSCP，GSM、CDMA 的 RSSI）。一行只填当时主读数那一路制式的列，别的制式的列为空（NaN），
 *   不把一种制式的指标写进另一种制式的列。数据源已经把无效值换成了 null，这里一律写 NaN，不写 0。
 * - 5G NSA 时系统给的主读数是 LTE 锚点（[dev.toolbox.core.source.cellular.CellularMath.primary]），
 *   所以指标在 LTE 的列里，NR 的列为空；「制式」一列是 6（5G NSA），看得出来当时在 NSA。
 * - 「服务状态」「制式」两列用数字表示，编码表写在列名里（CSV 表头和详情页都看得到）。
 *   飞行模式、没有 SIM 卡、无服务时照常记行：状态一列写明，指标为空，「什么时候没信号」本身就是要看的。
 * - 「卡槽」是数据卡所在的卡槽（1 = SIM 1）。录制中用户切换了数据卡，数据源几秒内换到新卡，录制继续，这一列跟着变。
 * - 服务小区的 PCI 和信道号来自小区信息（要精确位置权限、定位开着，约 3 秒一次），取数据卡（和这一行同一个卡槽）
 *   里和主读数同一制式的服务小区；没有权限、还没收到、制式对不上、不在服务中、或那张卡的小区信息超过
 *   [CELL_INFO_STALE_NANOS] 没更新时为空。小区标识（ECI / NCI）不录：NR 的 NCI 有 11 位，CSV 只保留 9 位有效数字。
 */
internal object CellRecording {
    /** 数据源：蜂窝。 */
    val SOURCE_KEY: String = SourceKey.Builtin(DataSourceId.CELLULAR).encode()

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

    /** 顺序和上面的下标一致。 */
    val COLUMNS: List<RecordColumn> get() = listOf(
        RecordColumn("service", tr("服务状态（1 在服务中，0 无服务，−1 没有 SIM 卡，−2 飞行模式）", "Service state (1 in service, 0 no service, −1 no SIM card, −2 airplane mode)"), null),
        RecordColumn("mode", tr("制式（1 GSM，2 CDMA，3 WCDMA，4 TD-SCDMA，5 LTE，6 5G NSA，7 5G SA）", "Network type (1 GSM, 2 CDMA, 3 WCDMA, 4 TD-SCDMA, 5 LTE, 6 5G NSA, 7 5G SA)"), null),
        RecordColumn("slot", tr("数据卡卡槽（1 = SIM 1）", "Data SIM slot (1 = SIM 1)"), null),
        RecordColumn("lte_rsrp", "LTE RSRP", "dBm"),
        RecordColumn("lte_rsrq", "LTE RSRQ", "dB"),
        RecordColumn("lte_rssnr", tr("LTE RSSNR（SINR）", "LTE RSSNR (SINR)"), "dB"),
        RecordColumn("nr_ss_rsrp", "5G SS-RSRP", "dBm"),
        RecordColumn("nr_ss_rsrq", "5G SS-RSRQ", "dB"),
        RecordColumn("nr_ss_sinr", "5G SS-SINR", "dB"),
        RecordColumn("wcdma_rscp", "WCDMA RSCP", "dBm"),
        RecordColumn("wcdma_ecno", "WCDMA Ec/No", "dB"),
        RecordColumn("tdscdma_rscp", "TD-SCDMA RSCP", "dBm"),
        RecordColumn("gsm_rssi", "GSM RSSI", "dBm"),
        RecordColumn("cdma_rssi", "CDMA RSSI", "dBm"),
        RecordColumn("pci", tr("服务小区 PCI（WCDMA 为 PSC，TD-SCDMA 为 CPID，GSM 为 BSIC）", "Serving cell PCI (PSC on WCDMA, CPID on TD-SCDMA, BSIC on GSM)"), null),
        RecordColumn("channel", tr("服务小区信道号（EARFCN / NR-ARFCN / UARFCN / ARFCN）", "Serving cell channel number (EARFCN / NR-ARFCN / UARFCN / ARFCN)"), null),
    )

    /** 小区信息多久没更新就不再当成现在的（数据源约 3 秒请求一次，留出两次失败的余量）。 */
    const val CELL_INFO_STALE_NANOS = 10_000_000_000L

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
     * 一条读数 → 一行（新数组，长度等于 [COLUMNS]）。[cells] 是这时手里最新的各卡小区信息（没有权限为 null）。
     * 不在服务中时只有「服务状态」「卡槽」两列可能有值。
     */
    fun row(reading: CellularReading, cells: SimCellsSnapshot?): DoubleArray {
        val out = DoubleArray(COLUMNS.size)
        val signal = fillSignal(reading, out) ?: return out
        servingCell(reading, signal.rat, cells)?.let { cell ->
            out[PCI] = cell.pci.nan()
            out[CHANNEL] = cell.channel.nan()
        }
        return out
    }

    /**
     * 小区以外的那些列，其余填 NaN；数据源详情页的录制也用。返回主信号，不在服务中时为 null：
     * 这时的制式、指标和小区身份都是之前的，不写。
     */
    fun fillSignal(reading: CellularReading, out: DoubleArray): CellSignal? {
        out.fill(Double.NaN)
        out[SERVICE] = serviceCode(reading.state)
        out[SLOT] = reading.slotIndex?.let { it + 1.0 } ?: Double.NaN
        val signal = reading.primary?.takeIf { reading.state == CellState.IN_SERVICE } ?: return null
        out[MODE] = modeCode(reading.mode)
        val p = signal.power.nan()
        val q = signal.quality.nan()
        val s = signal.sinr.nan()
        when (signal.rat) {
            CellRat.LTE -> {
                out[LTE_RSRP] = p
                out[LTE_RSRQ] = q
                out[LTE_RSSNR] = s
            }
            CellRat.NR -> {
                out[NR_SS_RSRP] = p
                out[NR_SS_RSRQ] = q
                out[NR_SS_SINR] = s
            }
            CellRat.WCDMA -> {
                out[WCDMA_RSCP] = p
                out[WCDMA_ECNO] = q
            }
            CellRat.TDSCDMA -> out[TDSCDMA_RSCP] = p
            CellRat.GSM -> out[GSM_RSSI] = p
            CellRat.CDMA -> out[CDMA_RSSI] = p
        }
        return signal
    }

    /**
     * 这一行的服务小区：和读数同一个卡槽（读数不知道卡槽时取标着数据卡的那张）、信息够新、
     * 和主读数同一制式的服务小区。换卡的几秒里两边的卡对不上时为 null，不拿另一张卡的小区充数。
     */
    private fun servingCell(reading: CellularReading, rat: CellRat, cells: SimCellsSnapshot?): CellRow? {
        val sims = cells?.sims ?: return null
        val sim = reading.slotIndex?.let { slot -> sims.firstOrNull { it.slotIndex == slot } }
            ?: sims.firstOrNull { it.isDataSim }.takeIf { reading.slotIndex == null }
            ?: return null
        val updated = sim.updatedNanos ?: return null
        if (reading.timestampNanos - updated > CELL_INFO_STALE_NANOS) return null
        return simSection(sim).rows.firstOrNull { it.role == CellRole.SERVING && it.rat == rat }
    }

    private fun Int?.nan(): Double = this?.toDouble() ?: Double.NaN
}
