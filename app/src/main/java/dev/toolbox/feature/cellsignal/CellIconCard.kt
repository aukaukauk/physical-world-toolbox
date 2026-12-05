package dev.toolbox.feature.cellsignal

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.source.cellular.CellDisplayUnavailable
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 「5G 图标背后」：系统给的图标类型和底层网络对照，最后一句结论。
 *
 * 还没收到系统回调时各行写「—」、不写结论。拿不到图标类型时，原因写在标题下面，其余几行照常（它们不靠图标信息）。
 * 结论句不设 liveRegion：5G 载波会随有没有数据在传而加上、撤掉，这句话跟着变是常态，不让读屏反复念。
 */
@Composable
internal fun CellIconCard(state: CellSignalUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val report = state.icon
    WhiteCard {
        CardHeader(stringResource(R.string.cellsignal_icon_title), null, stringResource(R.string.cellsignal_icon_caption))
        report?.unavailable?.let { reason ->
            Text(stringResource(unavailableText(reason)), style = typography.note, color = colors.inkSecondary)
        }
        val rows = buildList {
            add(R.string.cellsignal_icon_row_icon to (report?.icon?.let(::iconKindLabel)?.let { stringResource(it) } ?: missing))
            add(R.string.cellsignal_icon_row_network to (report?.let { networkText(it) } ?: missing))
            if (report != null && report.showsNrLink) add(R.string.cellsignal_icon_row_nr to nrLinkText(report))
            add(R.string.cellsignal_icon_row_carriers to (report?.carriers?.let { carriersText(it) } ?: missing))
            add(
                R.string.cellsignal_icon_row_cqi to
                    (report?.cqi?.let { stringResource(R.string.cellsignal_icon_cqi_value, it) } ?: missing),
            )
        }
        rows.forEachIndexed { i, (label, value) ->
            if (i > 0) IconSeparator()
            IconFieldRow(stringResource(label), value)
        }
        report?.verdict?.takeIf { report.icon != IconKind.UNKNOWN }?.let { verdict ->
            Text(stringResource(verdictText(verdict)), style = typography.note, color = colors.inkSecondary)
        }
    }
}

/** 「数据实际走」：拿得到图标类型时按系统给的制式；拿不到时按信号本身判断的制式。 */
@Composable
private fun networkText(report: CellIconReport): String? {
    val network = report.networkType
    return if (report.unavailable == null && network != null) {
        networkRat(network)?.let { stringResource(ratLabel(it)) }
    } else {
        report.mode?.let { stringResource(modeLabel(it)) }
    }
}

@Composable
private fun nrLinkText(report: CellIconReport): String = when (report.nrLink) {
    NrLink.SECONDARY_CELL -> stringResource(R.string.cellsignal_icon_nr_secondary)
    NrLink.MEASURED -> report.nrSignal?.power?.let {
        stringResource(R.string.cellsignal_icon_nr_measured_power, stringResource(R.string.cellsignal_label_ss_rsrp), signed(it))
    } ?: stringResource(R.string.cellsignal_icon_nr_measured)
    NrLink.NONE -> stringResource(R.string.cellsignal_icon_nr_none)
}

@Composable
private fun carriersText(carriers: CarrierSummary): String {
    val parts = carriers.bandwidthsKhz.joinToString(" + ") { mhzText(it) }
    return when {
        carriers.complete && carriers.count == 1 -> stringResource(R.string.cellsignal_icon_carriers_single, parts)
        carriers.complete -> stringResource(R.string.cellsignal_icon_carriers_full, carriers.count, mhzText(carriers.totalKhz), parts)
        carriers.bandwidthsKhz.isEmpty() -> stringResource(R.string.cellsignal_icon_carriers_no_bandwidth, carriers.count)
        else -> stringResource(R.string.cellsignal_icon_carriers_partial, carriers.count, parts)
    }
}

/** 一行：左边键、右边值（右对齐），读屏把一行当一项念。 */
@Composable
private fun IconFieldRow(label: String, value: String) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = typography.sectionLabel, color = colors.inkSecondary)
        Text(value, style = typography.numericLabel, color = colors.ink, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
    }
}

/** 行间的 2 dp 底色条。 */
@Composable
private fun IconSeparator() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(ToolboxTheme.colors.background),
    )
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

@StringRes
internal fun verdictText(verdict: IconVerdict): Int = when (verdict) {
    IconVerdict.SA -> R.string.cellsignal_icon_verdict_sa
    IconVerdict.NSA_WITH_NR -> R.string.cellsignal_icon_verdict_nsa_with_nr
    IconVerdict.NSA_WITHOUT_NR -> R.string.cellsignal_icon_verdict_nsa_without_nr
    IconVerdict.LTE_CA -> R.string.cellsignal_icon_verdict_lte_ca
    IconVerdict.LTE_ADVANCED_PRO -> R.string.cellsignal_icon_verdict_lte_advanced_pro
    IconVerdict.AS_SHOWN -> R.string.cellsignal_icon_verdict_as_shown
}

@StringRes
internal fun unavailableText(reason: CellDisplayUnavailable): Int = when (reason) {
    CellDisplayUnavailable.OS_TOO_OLD -> R.string.cellsignal_icon_unavailable_os
    CellDisplayUnavailable.NEEDS_PHONE_PERMISSION -> R.string.cellsignal_icon_unavailable_permission
    CellDisplayUnavailable.FAILED -> R.string.cellsignal_icon_unavailable_failed
}
