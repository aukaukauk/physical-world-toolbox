package dev.toolbox.feature.datasource.radio

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.source.wifi.WifiGeneration
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.core.source.wifi.WifiSecurity
import dev.toolbox.feature.datasource.ChartSpan
import dev.toolbox.feature.datasource.InfoValue
import dev.toolbox.feature.datasource.LaterAction
import dev.toolbox.feature.datasource.ToolChip

/** Wi-Fi 曲线的纵轴（v2 稿 DataWifi：−95 到 −30 dBm）。读数超出时往外扩，见 [signalSpan]。 */
val WIFI_SPAN = ChartSpan(-95f, -30f)

/** 页面显示什么：读数，还是哪一种空状态。 */
enum class WifiStatus {
    /** 本机没有 Wi-Fi。 */
    ABSENT,

    /** Wi-Fi 关着。 */
    OFF,

    /** 开着但没连上。 */
    DISCONNECTED,

    /** 还没有第一条读数（刚进页面）：照常画版式，读数写「—」。 */
    WAITING,

    /** 连着，显示读数。 */
    CONNECTED,
}

/**
 * Wi-Fi 数据源页的状态。纯数据，预览可以直接构造。
 *
 * @property present 本机有没有 Wi-Fi。
 * @property reading 最近一条读数；还没有时为 null。
 */
data class WifiDetailUiState(
    val present: Boolean = true,
    val reading: WifiReading? = null,
    val tools: List<ToolChip> = emptyList(),
    val laterHint: LaterAction? = null,
) {
    val status: WifiStatus get() = wifiStatus(present, reading)

    /** 显示读数的版式（连着，或者刚进页面还在等）。 */
    val readable: Boolean get() = status == WifiStatus.CONNECTED || status == WifiStatus.WAITING
}

/** 页面状态。纯函数，单元测试覆盖。 */
fun wifiStatus(present: Boolean, reading: WifiReading?): WifiStatus = when {
    !present -> WifiStatus.ABSENT
    reading == null -> WifiStatus.WAITING
    reading.link == WifiLink.OFF -> WifiStatus.OFF
    reading.link == WifiLink.DISCONNECTED -> WifiStatus.DISCONNECTED
    else -> WifiStatus.CONNECTED
}

/**
 * 键值格，按设计稿的顺序：频率、信道、带宽、协商速率、代际、安全。拿不到的写「—」，不写 0。
 * 纯函数，单元测试覆盖。
 */
fun wifiFields(reading: WifiReading?): List<RadioField> {
    val r = reading?.takeIf { it.link == WifiLink.CONNECTED }
    return listOf(
        RadioField(
            R.string.datasource_wifi_frequency,
            r?.frequencyMhz?.let { InfoValue.Quantity(it.toString(), R.string.datasource_wifi_mhz) } ?: InfoValue.Missing,
        ),
        RadioField(R.string.datasource_wifi_channel, r?.channel?.let { InfoValue.Text(it.toString()) } ?: InfoValue.Missing),
        RadioField(
            R.string.datasource_wifi_width,
            r?.channelWidth?.let { InfoValue.Quantity(it.label, R.string.datasource_wifi_mhz) } ?: InfoValue.Missing,
        ),
        RadioField(
            R.string.datasource_wifi_link_speed,
            r?.linkSpeedMbps?.let { InfoValue.Quantity(it.toString(), R.string.datasource_wifi_mbps) } ?: InfoValue.Missing,
        ),
        RadioField(
            R.string.datasource_wifi_generation,
            r?.generation?.let { InfoValue.Res(generationLabel(it)) } ?: InfoValue.Missing,
        ),
        RadioField(
            R.string.datasource_wifi_security,
            r?.security?.let { InfoValue.Res(securityLabel(it)) } ?: InfoValue.Missing,
        ),
    )
}

/** 主读数（RSSI）的文字；没有时为 null（界面写「—」）。 */
fun wifiHero(reading: WifiReading?): String? =
    reading?.takeIf { it.link == WifiLink.CONNECTED }?.rssiDbm?.let(::signalNumber)

@StringRes
fun generationLabel(generation: WifiGeneration): Int = when (generation) {
    WifiGeneration.LEGACY -> R.string.datasource_wifi_gen_legacy
    WifiGeneration.WIFI_4 -> R.string.datasource_wifi_gen_4
    WifiGeneration.WIFI_5 -> R.string.datasource_wifi_gen_5
    WifiGeneration.WIFI_6 -> R.string.datasource_wifi_gen_6
    WifiGeneration.WIFI_6E -> R.string.datasource_wifi_gen_6e
    WifiGeneration.WIFI_7 -> R.string.datasource_wifi_gen_7
    WifiGeneration.WIGIG -> R.string.datasource_wifi_gen_wigig
}

@StringRes
fun securityLabel(security: WifiSecurity): Int = when (security) {
    WifiSecurity.OPEN -> R.string.datasource_wifi_sec_open
    WifiSecurity.WEP -> R.string.datasource_wifi_sec_wep
    WifiSecurity.WPA_PSK -> R.string.datasource_wifi_sec_wpa_psk
    WifiSecurity.WPA_EAP -> R.string.datasource_wifi_sec_wpa_eap
    WifiSecurity.WPA3_SAE -> R.string.datasource_wifi_sec_wpa3_sae
    WifiSecurity.WPA3_EAP -> R.string.datasource_wifi_sec_wpa3_eap
    WifiSecurity.WPA3_EAP_192 -> R.string.datasource_wifi_sec_wpa3_eap_192
    WifiSecurity.OWE -> R.string.datasource_wifi_sec_owe
    WifiSecurity.WAPI_PSK -> R.string.datasource_wifi_sec_wapi_psk
    WifiSecurity.WAPI_CERT -> R.string.datasource_wifi_sec_wapi_cert
    WifiSecurity.OSEN -> R.string.datasource_wifi_sec_osen
    WifiSecurity.PASSPOINT -> R.string.datasource_wifi_sec_passpoint
    WifiSecurity.DPP -> R.string.datasource_wifi_sec_dpp
}
