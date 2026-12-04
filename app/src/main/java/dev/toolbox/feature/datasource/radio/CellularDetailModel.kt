package dev.toolbox.feature.datasource.radio

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.source.cellular.CellInfoSnapshot
import dev.toolbox.core.source.cellular.CellMode
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.CellState
import dev.toolbox.core.source.cellular.CellularMath
import dev.toolbox.core.source.cellular.CellularReading
import dev.toolbox.feature.datasource.ChartSpan
import dev.toolbox.feature.datasource.InfoValue
import dev.toolbox.feature.datasource.LaterAction
import dev.toolbox.feature.datasource.ToolChip

/** 蜂窝曲线的纵轴（v2 稿 DataCell：−125 到 −70 dBm）。读数超出时往外扩，见 [signalSpan]。 */
val CELL_SPAN = ChartSpan(-125f, -70f)

/** 页面显示什么：读数，还是哪一种空状态。 */
enum class CellularStatus {
    /** 本机没有蜂窝网络。 */
    ABSENT,
    AIRPLANE,
    NO_SIM,
    NO_SERVICE,

    /** 在服务中，或者还不知道（刚进页面）：照常画版式，没有的写「—」。 */
    LIVE,
}

/**
 * 蜂窝小区数据源页的状态。纯数据，预览可以直接构造。
 *
 * @property reading 最近一条信号读数（不需要权限）；还没有时为 null。
 * @property cells 最近一次小区信息（要精确位置权限）；没有权限或还没读到时为 null。
 */
data class CellularDetailUiState(
    val present: Boolean = true,
    val reading: CellularReading? = null,
    val cells: CellInfoSnapshot? = null,
    val tools: List<ToolChip> = emptyList(),
    val laterHint: LaterAction? = null,
) {
    val status: CellularStatus get() = cellularStatus(present, reading?.state)
}

/** 页面状态。纯函数，单元测试覆盖。 */
fun cellularStatus(present: Boolean, state: CellState?): CellularStatus = when {
    !present -> CellularStatus.ABSENT
    state == CellState.AIRPLANE -> CellularStatus.AIRPLANE
    state == CellState.NO_SIM -> CellularStatus.NO_SIM
    state == CellState.NO_SERVICE -> CellularStatus.NO_SERVICE
    else -> CellularStatus.LIVE
}

/** 主读数的名称：LTE / NR 是 RSRP，WCDMA / TD-SCDMA 是 RSCP，GSM / CDMA 是 RSSI；还不知道时按设计稿写 RSRP。 */
@StringRes
fun powerLabel(rat: CellRat?): Int = when (rat) {
    CellRat.WCDMA, CellRat.TDSCDMA -> R.string.datasource_cell_rscp
    CellRat.GSM, CellRat.CDMA -> R.string.datasource_cell_rssi
    CellRat.LTE, CellRat.NR, null -> R.string.datasource_cell_rsrp
}

/** 主读数的文字；不在服务中、无效时为 null（界面写「—」）。 */
fun cellularHero(reading: CellularReading?): String? = reading?.primary?.power?.let(::signalNumber)

@StringRes
fun modeLabel(mode: CellMode): Int = when (mode) {
    CellMode.NR_SA -> R.string.datasource_cell_mode_nr_sa
    CellMode.NR_NSA -> R.string.datasource_cell_mode_nr_nsa
    CellMode.LTE -> R.string.datasource_cell_mode_lte
    CellMode.WCDMA -> R.string.datasource_cell_mode_wcdma
    CellMode.TDSCDMA -> R.string.datasource_cell_mode_tdscdma
    CellMode.GSM -> R.string.datasource_cell_mode_gsm
    CellMode.CDMA -> R.string.datasource_cell_mode_cdma
}

/** 小区标识那一项叫什么：LTE / NR 的 PCI，WCDMA 的 PSC，GSM 的 BSIC，TD-SCDMA 的 CPID。 */
@StringRes
fun cellIdLabel(rat: CellRat?): Int = when (rat) {
    CellRat.WCDMA -> R.string.datasource_cell_psc
    CellRat.GSM -> R.string.datasource_cell_bsic
    CellRat.TDSCDMA -> R.string.datasource_cell_cpid
    CellRat.LTE, CellRat.NR, CellRat.CDMA, null -> R.string.datasource_cell_pci
}

/** 信道号那一项叫什么：LTE 的 EARFCN，NR 的 NR-ARFCN，WCDMA / TD-SCDMA 的 UARFCN，GSM 的 ARFCN。 */
@StringRes
fun channelLabel(rat: CellRat?): Int = when (rat) {
    CellRat.NR -> R.string.datasource_cell_nrarfcn
    CellRat.WCDMA, CellRat.TDSCDMA -> R.string.datasource_cell_uarfcn
    CellRat.GSM -> R.string.datasource_cell_arfcn
    CellRat.LTE, CellRat.CDMA, null -> R.string.datasource_cell_earfcn
}

/**
 * 键值格。纯函数，单元测试覆盖。
 *
 * LTE / NR（和还不知道制式时）按设计稿：制式、RSRQ、SINR、频段、PCI、EARFCN、带宽、邻区、卡槽；
 * NR 的信道号写 NR-ARFCN，系统不报告 NR 的小区带宽，SA 时不列带宽。
 * 其余制式只列它有的：WCDMA 是 Ec/No、PSC、UARFCN；GSM 是 BSIC、ARFCN；TD-SCDMA 是 CPID、UARFCN；CDMA 只有制式。
 * 邻区、卡槽各制式都有。
 *
 * 小区身份（频段、PCI、信道号、带宽、邻区）来自 [cells]，没有精确位置权限时为 null，这几项写「—」。
 * 小区身份取已注册的、和主读数同一制式的小区（NSA 时是 LTE 锚点），见 [CellularMath.servingCell]。
 */
fun cellularFields(reading: CellularReading?, cells: CellInfoSnapshot?): List<RadioField> {
    val primary = reading?.primary
    val rat = primary?.rat
    val serving = cells?.let { CellularMath.servingCell(it.cells, rat) }
    // 小区身份的制式和信号的制式不一致（切换的瞬间）时不拿来混用
    val cell = serving?.takeIf { rat == null || it.rat == rat }
    val lteLike = rat == null || rat == CellRat.LTE || rat == CellRat.NR
    fun db(v: Int?): InfoValue = v?.let { InfoValue.Quantity(signalNumber(it), R.string.datasource_cell_db) } ?: InfoValue.Missing
    fun text(v: Any?): InfoValue = v?.let { InfoValue.Text(it.toString()) } ?: InfoValue.Missing
    return buildList {
        add(RadioField(R.string.datasource_cell_mode, reading?.mode?.let { InfoValue.Res(modeLabel(it)) } ?: InfoValue.Missing))
        when {
            lteLike -> {
                add(RadioField(R.string.datasource_cell_rsrq, db(primary?.quality)))
                add(RadioField(R.string.datasource_cell_sinr, db(primary?.sinr)))
            }
            rat == CellRat.WCDMA -> add(RadioField(R.string.datasource_cell_ecno, db(primary.quality)))
        }
        if (lteLike) add(RadioField(R.string.datasource_cell_band, text(cell?.let(CellularMath::bandLabel))))
        if (rat != CellRat.CDMA) {
            add(RadioField(cellIdLabel(rat), text(cell?.pci)))
            add(RadioField(channelLabel(rat), text(cell?.channel)))
        }
        if (rat == null || rat == CellRat.LTE) {
            add(
                RadioField(
                    R.string.datasource_cell_bandwidth,
                    CellularMath.bandwidthMhz(cell?.bandwidthKhz)
                        ?.let { InfoValue.Quantity(it, R.string.datasource_cell_mhz) }
                        ?: InfoValue.Missing,
                ),
            )
        }
        add(
            RadioField(
                R.string.datasource_cell_neighbors,
                cells?.let { InfoValue.Count(R.string.datasource_cell_neighbor_count, CellularMath.neighborCount(it.cells)) }
                    ?: InfoValue.Missing,
            ),
        )
        add(
            RadioField(
                R.string.datasource_cell_slot,
                reading?.slotIndex?.let { InfoValue.Count(R.string.datasource_cell_slot_value, it + 1) } ?: InfoValue.Missing,
            ),
        )
    }
}
