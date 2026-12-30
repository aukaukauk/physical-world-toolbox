package dev.toolbox.core.source.wifi

import android.annotation.SuppressLint
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo

/** 当前连接的状态。 */
enum class WifiLink {
    /** Wi-Fi 关着。 */
    OFF,

    /** Wi-Fi 开着，但没有连上网络。 */
    DISCONNECTED,

    /** 连着一个 Wi-Fi 网络。 */
    CONNECTED,
}

/** 频段。6 GHz 上的 Wi-Fi 6 写成 Wi-Fi 6E。 */
enum class WifiBand { GHZ_2_4, GHZ_5, GHZ_6, GHZ_60 }

/** 代际（`WifiInfo.getWifiStandard`，Android 11 起）。 */
enum class WifiGeneration { LEGACY, WIFI_4, WIFI_5, WIFI_6, WIFI_6E, WIFI_7, WIGIG }

/** 加密方式（`WifiInfo.getCurrentSecurityType`，Android 12 起）。 */
enum class WifiSecurity {
    OPEN, WEP, WPA_PSK, WPA_EAP, WPA3_SAE, WPA3_EAP, WPA3_EAP_192, OWE, WAPI_PSK, WAPI_CERT, OSEN, PASSPOINT, DPP,
}

/**
 * 信道带宽（扫描结果 `ScanResult.channelWidth`）。
 *
 * @property label 「MHz」前面的数字，80+80 写成「80+80」。
 */
enum class WifiChannelWidth(val label: String) {
    MHZ_20("20"),
    MHZ_40("40"),
    MHZ_80("80"),
    MHZ_160("160"),
    MHZ_80_PLUS_80("80+80"),
    MHZ_320("320"),
}

/** 扫描结果里和带宽有关的两项：BSSID 和带宽编号。 */
data class ScanEntry(val bssid: String?, val channelWidth: Int)

/**
 * Wi-Fi 读数的换算和无效值处理。纯函数，单元测试覆盖。
 *
 * 系统给的编号（代际、加密方式、带宽）在这里换成本应用自己的枚举；认不出的、表示「不知道」的都返回 null，
 * 界面显示「—」，不显示 0 或 −127 这种占位值。
 */
object WifiMath {

    /** 有效的 RSSI 范围。系统用 −127（`WifiInfo.INVALID_RSSI`）表示没有，有的机型未连接时报 0。 */
    val RSSI_RANGE = -126..-1

    /** 系统隐藏 BSSID 时给的占位地址（没有位置权限时）。 */
    private const val HIDDEN_BSSID = "02:00:00:00:00:00"

    private val MAC = Regex("^[0-9a-fA-F]{2}(:[0-9a-fA-F]{2}){5}$")

    fun rssi(raw: Int): Int? = raw.takeIf { it in RSSI_RANGE }

    /** 频率（MHz）；0 或负数表示不知道。 */
    fun frequency(raw: Int): Int? = raw.takeIf { it > 0 }

    /** 协商速率（Mbps）；系统用 −1（`WifiInfo.LINK_SPEED_UNKNOWN`）表示不知道。 */
    fun linkSpeed(raw: Int): Int? = raw.takeIf { it > 0 }

    /** 频率所在的频段；不在任何 Wi-Fi 频段里返回 null。 */
    fun bandOf(mhz: Int): WifiBand? = when (mhz) {
        in 2401..2495 -> WifiBand.GHZ_2_4
        in 4900..5899 -> WifiBand.GHZ_5
        in 5925..7125 -> WifiBand.GHZ_6
        in 57000..71000 -> WifiBand.GHZ_60
        else -> null
    }

    /**
     * 频率 → 信道号（IEEE 802.11 的信道编号规则）。
     *
     * - 2.4 GHz：2412 + 5 × (n − 1)，2484 是 14 号；
     * - 5 GHz：5000 + 5n（含 4.9 GHz 的 4000 + 5n）；
     * - 6 GHz：5950 + 5n，5935 是 2 号；
     * - 60 GHz：58320 + 2160 × (n − 1)。
     *
     * 不在这些格点上的频率返回 null。
     */
    fun channelOf(mhz: Int): Int? = when {
        mhz == 2484 -> 14
        mhz in 2412..2472 -> onGrid(mhz - 2407, 5)
        mhz in 4910..4980 -> onGrid(mhz - 4000, 5)
        mhz in 5150..5895 -> onGrid(mhz - 5000, 5)
        mhz == 5935 -> 2
        mhz in 5955..7115 -> onGrid(mhz - 5950, 5)
        mhz in 58320..69120 -> onGrid(mhz - 58320, 2160)?.plus(1)
        else -> null
    }

    private fun onGrid(offset: Int, step: Int): Int? = if (offset % step == 0) offset / step else null

    /**
     * 代际。`WifiInfo.WIFI_STANDARD_*`：未知 0、旧标准（a/b/g）1、11n 4、11ac 5、11ax 6、11ad 7、11be 8。
     * 6 GHz 上的 11ax 是 Wi-Fi 6E。
     */
    @SuppressLint("InlinedApi") // 编号来自系统，只有支持它的版本才会给出
    fun generationOf(standard: Int, frequencyMhz: Int?): WifiGeneration? = when (standard) {
        ScanResult.WIFI_STANDARD_LEGACY -> WifiGeneration.LEGACY
        ScanResult.WIFI_STANDARD_11N -> WifiGeneration.WIFI_4
        ScanResult.WIFI_STANDARD_11AC -> WifiGeneration.WIFI_5
        ScanResult.WIFI_STANDARD_11AX ->
            if (frequencyMhz?.let(::bandOf) == WifiBand.GHZ_6) WifiGeneration.WIFI_6E else WifiGeneration.WIFI_6
        ScanResult.WIFI_STANDARD_11AD -> WifiGeneration.WIGIG
        ScanResult.WIFI_STANDARD_11BE -> WifiGeneration.WIFI_7
        else -> null
    }

    /** 加密方式（`WifiInfo.SECURITY_TYPE_*`）。−1（未知）和以后新加的编号返回 null。 */
    @SuppressLint("InlinedApi") // 同上
    fun securityOf(type: Int): WifiSecurity? = when (type) {
        WifiInfo.SECURITY_TYPE_OPEN -> WifiSecurity.OPEN
        WifiInfo.SECURITY_TYPE_WEP -> WifiSecurity.WEP
        WifiInfo.SECURITY_TYPE_PSK -> WifiSecurity.WPA_PSK
        WifiInfo.SECURITY_TYPE_EAP -> WifiSecurity.WPA_EAP
        WifiInfo.SECURITY_TYPE_SAE -> WifiSecurity.WPA3_SAE
        WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT -> WifiSecurity.WPA3_EAP_192
        WifiInfo.SECURITY_TYPE_OWE -> WifiSecurity.OWE
        WifiInfo.SECURITY_TYPE_WAPI_PSK -> WifiSecurity.WAPI_PSK
        WifiInfo.SECURITY_TYPE_WAPI_CERT -> WifiSecurity.WAPI_CERT
        WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE -> WifiSecurity.WPA3_EAP
        WifiInfo.SECURITY_TYPE_OSEN -> WifiSecurity.OSEN
        WifiInfo.SECURITY_TYPE_PASSPOINT_R1_R2, WifiInfo.SECURITY_TYPE_PASSPOINT_R3 -> WifiSecurity.PASSPOINT
        WifiInfo.SECURITY_TYPE_DPP -> WifiSecurity.DPP
        else -> null
    }

    /** 扫描结果的带宽编号（`ScanResult.CHANNEL_WIDTH_*`）。 */
    @SuppressLint("InlinedApi") // 320 MHz 是 Android 13 加的，同上
    fun channelWidthOf(code: Int): WifiChannelWidth? = when (code) {
        ScanResult.CHANNEL_WIDTH_20MHZ -> WifiChannelWidth.MHZ_20
        ScanResult.CHANNEL_WIDTH_40MHZ -> WifiChannelWidth.MHZ_40
        ScanResult.CHANNEL_WIDTH_80MHZ -> WifiChannelWidth.MHZ_80
        ScanResult.CHANNEL_WIDTH_160MHZ -> WifiChannelWidth.MHZ_160
        ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ -> WifiChannelWidth.MHZ_80_PLUS_80
        ScanResult.CHANNEL_WIDTH_320MHZ -> WifiChannelWidth.MHZ_320
        else -> null
    }

    /** 是不是真实的 BSSID：没有位置权限时系统给 02:00:00:00:00:00，未连接时可能是全 0 或 null。 */
    fun isRealBssid(bssid: String?): Boolean =
        bssid != null && MAC.matches(bssid) && !bssid.equals(HIDDEN_BSSID, ignoreCase = true) &&
            bssid != "00:00:00:00:00:00"

    /** 在扫描结果里找当前连接的接入点，取它的带宽。BSSID 不可用或找不到时为 null。 */
    fun channelWidthFor(bssid: String?, scans: List<ScanEntry>): WifiChannelWidth? {
        if (!isRealBssid(bssid)) return null
        val hit = scans.firstOrNull { it.bssid.equals(bssid, ignoreCase = true) } ?: return null
        return channelWidthOf(hit.channelWidth)
    }

    /**
     * 拼一条读数。没有连上时只有状态，其余全是 null（界面写「—」或空状态，不写 0）。
     *
     * @param standard 系统的代际编号；Android 10 拿不到时为 null。
     * @param securityType 系统的加密方式编号；Android 11 及以下拿不到时为 null。
     * @param ssid 已经整理过的网络名称（[ssidOf]）。
     * @param bssid 系统给的 BSSID；占位地址当作没有。
     */
    fun reading(
        enabled: Boolean,
        connected: Boolean,
        rawRssi: Int,
        rawFrequency: Int,
        rawLinkSpeed: Int,
        standard: Int?,
        securityType: Int?,
        width: WifiChannelWidth?,
        timestampNanos: Long,
        ssid: String? = null,
        bssid: String? = null,
    ): WifiReading {
        if (!enabled) return WifiReading(WifiLink.OFF, timestampNanos = timestampNanos)
        if (!connected) return WifiReading(WifiLink.DISCONNECTED, timestampNanos = timestampNanos)
        val frequency = frequency(rawFrequency)
        return WifiReading(
            link = WifiLink.CONNECTED,
            rssiDbm = rssi(rawRssi),
            frequencyMhz = frequency,
            linkSpeedMbps = linkSpeed(rawLinkSpeed),
            generation = standard?.let { generationOf(it, frequency) },
            security = securityType?.let(::securityOf),
            channelWidth = width,
            timestampNanos = timestampNanos,
            ssid = ssid,
            bssid = bssid?.takeIf(::isRealBssid)?.lowercase(),
        )
    }

    /** 系统给「没有权限 / 不知道」时的 SSID（`WifiManager.UNKNOWN_SSID`）。 */
    private const val UNKNOWN_SSID = "<unknown ssid>"

    /**
     * 连接信息、扫描结果里的 SSID → 网络名称：去掉两边的引号；`<unknown ssid>`、空的、全是 0 字节的（隐藏网络）为 null。
     * 不是 UTF-8 的 SSID 系统给的是不带引号的十六进制，原样保留。
     */
    fun ssidOf(raw: String?): String? {
        val s = raw?.trim() ?: return null
        if (s == UNKNOWN_SSID) return null
        val unquoted = if (s.length >= 2 && s.startsWith('"') && s.endsWith('"')) s.substring(1, s.length - 1) else s
        return unquoted.takeIf { name -> name.isNotEmpty() && name.any { it != '\u0000' } }
    }
}
