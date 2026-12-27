package dev.toolbox.feature.cellsignal

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.toolbox.R
import dev.toolbox.core.source.cellular.CellDisplayUnavailable
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize

/**
 * 状态栏图标背后的两排读数：系统给的图标类型、数据实际走的网络、5G 载波；聚合的载波、CQI、离服务基站的距离。
 *
 * 还没收到系统回调时各格写「—」。拿不到图标类型时，原因写在那一格下面，其余几格照常（它们不靠图标信息）。
 * 图标和实际网络对不上意味着什么写在说明卡里，页面上不下结论。
 */
@Composable
internal fun IconTiles(state: CellSignalUiState) {
    val missing = stringResource(R.string.value_missing)
    // 各格下面一行没有内容时留一行空白，卡片高度不跟着读数变
    val blank = "\u00A0"
    val report = state.icon
    ReadingCardRow {
        val icon = report?.icon?.let(::iconKindLabel)?.let { stringResource(it) } ?: missing
        ReadingCard(
            label = stringResource(R.string.cellsignal_icon_row_icon),
            value = icon,
            size = ReadingCardSize.Small,
            numeric = latin(icon),
            caption = report?.unavailable?.let { stringResource(unavailableText(it)) } ?: blank,
        )
        ReadingCard(
            label = stringResource(R.string.cellsignal_icon_row_network),
            value = report?.let { networkText(it) } ?: missing,
            size = ReadingCardSize.Small,
        )
        val nr = if (report != null && report.showsNrLink) nrLinkText(report) else missing
        ReadingCard(
            label = stringResource(R.string.cellsignal_icon_row_nr),
            value = nr,
            size = ReadingCardSize.Small,
            numeric = latin(nr),
        )
    }
    ReadingCardRow {
        val carriers = report?.carriers
        ReadingCard(
            label = stringResource(R.string.cellsignal_icon_row_carriers),
            value = carriers?.let { stringResource(R.string.cellsignal_icon_carriers_count, it.count) } ?: missing,
            size = ReadingCardSize.Small,
            caption = carriers?.takeIf { it.complete }?.let { stringResource(R.string.cellsignal_icon_carriers_total, mhzText(it.totalKhz)) }
                ?: blank,
        )
        ReadingCard(
            label = stringResource(R.string.cellsignal_icon_row_cqi),
            value = report?.cqi?.toString() ?: missing,
            size = ReadingCardSize.Small,
            caption = stringResource(R.string.cellsignal_icon_cqi_range),
        )
        TimingAdvanceTile(state)
    }
}

/** 读数里没有汉字：用数字字体；有汉字的（「没有」「Wi-Fi 通话」）按文字排。 */
private fun latin(value: String): Boolean = value.none { it.code >= CJK_START }

/** 这个码位往后是中日韩的部首、标点和汉字。 */
private const val CJK_START = 0x2E80

/** 「实际网络」：来源见 [CellIconReport.dataNetwork]。 */
@Composable
private fun networkText(report: CellIconReport): String? = when (val network = report.dataNetwork) {
    is DataNetwork.ByRat -> stringResource(ratLabel(network.rat))
    is DataNetwork.ByMode -> stringResource(modeLabel(network.mode))
    null -> null
}

/** 「5G 载波」：已经连上、测得到（有信号强度时写强度）、没有。 */
@Composable
private fun nrLinkText(report: CellIconReport): String = when (report.nrLink) {
    NrLink.SECONDARY_CELL -> stringResource(R.string.cellsignal_icon_nr_secondary)
    NrLink.MEASURED -> report.nrSignal?.power?.let { stringResource(R.string.cellsignal_dbm, signed(it)) }
        ?: stringResource(R.string.cellsignal_icon_nr_measured)
    NrLink.NONE -> stringResource(R.string.cellsignal_icon_nr_none)
}

// ── 文案对照 ──

@StringRes
internal fun iconKindLabel(kind: IconKind): Int? = when (kind) {
    IconKind.FIVE_G_PLUS -> R.string.cellsignal_icon_kind_5g_plus
    IconKind.FIVE_G -> R.string.cellsignal_icon_kind_5g
    IconKind.LTE_ADVANCED_PRO -> R.string.cellsignal_icon_kind_lte_advanced_pro
    IconKind.LTE_CA -> R.string.cellsignal_icon_kind_lte_ca
    IconKind.LTE -> R.string.cellsignal_icon_kind_lte
    IconKind.THREE_G -> R.string.cellsignal_icon_kind_3g
    IconKind.TWO_G -> R.string.cellsignal_icon_kind_2g
    IconKind.WIFI_CALLING -> R.string.cellsignal_icon_kind_wifi_calling
    IconKind.UNKNOWN -> null
}

/** 拿不到图标类型的原因，写在「图标类型」那一格下面。 */
@StringRes
internal fun unavailableText(reason: CellDisplayUnavailable): Int = when (reason) {
    CellDisplayUnavailable.OS_TOO_OLD -> R.string.cellsignal_icon_unavailable_os
    CellDisplayUnavailable.NEEDS_PHONE_PERMISSION -> R.string.cellsignal_icon_unavailable_permission
    CellDisplayUnavailable.FAILED -> R.string.cellsignal_icon_unavailable_failed
}
