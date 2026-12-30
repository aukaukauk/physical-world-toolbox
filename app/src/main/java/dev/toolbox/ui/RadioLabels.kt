package dev.toolbox.ui

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.source.cellular.CellMode
import dev.toolbox.core.source.wifi.WifiGeneration

/** Wi-Fi 代际的写法，工具页和数据源页共用。 */
@StringRes
fun wifiGenerationLabel(generation: WifiGeneration): Int = when (generation) {
    WifiGeneration.LEGACY -> R.string.ui_wifi_gen_legacy
    WifiGeneration.WIFI_4 -> R.string.ui_wifi_gen_4
    WifiGeneration.WIFI_5 -> R.string.ui_wifi_gen_5
    WifiGeneration.WIFI_6 -> R.string.ui_wifi_gen_6
    WifiGeneration.WIFI_6E -> R.string.ui_wifi_gen_6e
    WifiGeneration.WIFI_7 -> R.string.ui_wifi_gen_7
    WifiGeneration.WIGIG -> R.string.ui_wifi_gen_wigig
}

/** 蜂窝网络制式的写法，工具页和数据源页共用。 */
@StringRes
fun cellModeLabel(mode: CellMode): Int = when (mode) {
    CellMode.NR_SA -> R.string.ui_cell_nr_sa
    CellMode.NR_NSA -> R.string.ui_cell_nr_nsa
    CellMode.LTE -> R.string.ui_cell_lte
    CellMode.WCDMA -> R.string.ui_cell_wcdma
    CellMode.TDSCDMA -> R.string.ui_cell_tdscdma
    CellMode.GSM -> R.string.ui_cell_gsm
    CellMode.CDMA -> R.string.ui_cell_cdma
}
