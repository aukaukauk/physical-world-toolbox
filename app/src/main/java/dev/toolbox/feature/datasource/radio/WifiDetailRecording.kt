package dev.toolbox.feature.datasource.radio

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.wifi.WifiChannelWidth
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.core.tr
import dev.toolbox.feature.datasource.orNaN

/**
 * Wi-Fi 数据源页的录制：当前连接的 RSSI、频率、信道、协商速率、带宽。每条读数（约 500 ms 一条）一行。
 * 纯逻辑，单元测试覆盖。
 *
 * 没连上、Wi-Fi 关着时录制照常继续：连接状态一列写当时的状态，其余各列留空（什么时候掉线本身就是要看的）。
 * 带宽只在已经有精确位置权限时才有（数据源不申请），没有时留空。网络名称、BSSID 不录。
 */
object WifiDetailRecording {

    /** 连接状态一列的编码，写进列名。 */
    const val LINK_OFF = 0.0
    const val LINK_DISCONNECTED = 1.0
    const val LINK_CONNECTED = 2.0

    val COLUMNS: List<RecordColumn> get() = listOf(
        RecordColumn("link", tr("Wi-Fi 连接状态（0 已关闭 / 1 未连接 / 2 已连接）", "Wi-Fi state (0 off / 1 not connected / 2 connected)"), null),
        RecordColumn("rssi", tr("当前连接的信号强度 RSSI", "RSSI of the current connection"), "dBm"),
        RecordColumn("frequency", tr("当前连接的频率", "Frequency of the current connection"), "MHz"),
        RecordColumn("channel", tr("当前连接的信道（由频率推出）", "Channel of the current connection (from the frequency)"), null),
        RecordColumn("link_speed", tr("协商速率", "Link speed"), "Mbps"),
        RecordColumn("channel_width", tr("信道带宽（80+80 记为 160；没有精确位置权限时留空）", "Channel width (80+80 recorded as 160; blank without precise location access)"), "MHz"),
    )

    /** 把 [reading] 填进 [out]（长度等于 [COLUMNS]）。没连上时只有连接状态。 */
    fun fill(reading: WifiReading, out: DoubleArray) {
        out[0] = when (reading.link) {
            WifiLink.OFF -> LINK_OFF
            WifiLink.DISCONNECTED -> LINK_DISCONNECTED
            WifiLink.CONNECTED -> LINK_CONNECTED
        }
        val r = reading.takeIf { it.link == WifiLink.CONNECTED }
        out[1] = r?.rssiDbm.orNaN()
        out[2] = r?.frequencyMhz.orNaN()
        out[3] = r?.channel.orNaN()
        out[4] = r?.linkSpeedMbps.orNaN()
        out[5] = r?.channelWidth?.let(::widthMhz).orNaN()
    }

    fun widthMhz(width: WifiChannelWidth): Int = when (width) {
        WifiChannelWidth.MHZ_20 -> 20
        WifiChannelWidth.MHZ_40 -> 40
        WifiChannelWidth.MHZ_80 -> 80
        WifiChannelWidth.MHZ_160, WifiChannelWidth.MHZ_80_PLUS_80 -> 160
        WifiChannelWidth.MHZ_320 -> 320
    }
}
