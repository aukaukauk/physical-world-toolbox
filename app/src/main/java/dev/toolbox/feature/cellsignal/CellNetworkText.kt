package dev.toolbox.feature.cellsignal

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.toolbox.R

/** 「网络」一格写什么。 */
@Composable
internal fun networkText(network: DataNetwork): String = when (network) {
    is DataNetwork.ByRat -> stringResource(ratLabel(network.rat))
    is DataNetwork.ByMode -> stringResource(modeLabel(network.mode))
}

/** 状态栏图标的字样；认不出的为 null。 */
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
