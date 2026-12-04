package dev.toolbox.core.source.wifi

import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiMathTest {

    // ── 无效值 ──

    @Test
    fun `invalid rssi, frequency and link speed become null`() {
        // −127 是系统的 INVALID_RSSI
        assertNull(WifiMath.rssi(-127))
        assertNull(WifiMath.rssi(0))
        assertEquals(-58, WifiMath.rssi(-58))
        assertEquals(-1, WifiMath.rssi(-1))
        assertEquals(-126, WifiMath.rssi(-126))

        assertNull(WifiMath.frequency(0))
        assertNull(WifiMath.frequency(-1))
        assertEquals(5180, WifiMath.frequency(5180))

        assertNull(WifiMath.linkSpeed(WifiInfo.LINK_SPEED_UNKNOWN))
        assertNull(WifiMath.linkSpeed(0))
        assertEquals(866, WifiMath.linkSpeed(866))
    }

    // ── 频率 → 信道 ──

    @Test
    fun `2_4 GHz channels`() {
        assertEquals(1, WifiMath.channelOf(2412))
        assertEquals(6, WifiMath.channelOf(2437))
        assertEquals(11, WifiMath.channelOf(2462))
        assertEquals(13, WifiMath.channelOf(2472))
        assertEquals(14, WifiMath.channelOf(2484))
        assertNull(WifiMath.channelOf(2413))
    }

    @Test
    fun `5 GHz channels`() {
        assertEquals(36, WifiMath.channelOf(5180))
        assertEquals(149, WifiMath.channelOf(5745))
        assertEquals(165, WifiMath.channelOf(5825))
        assertEquals(177, WifiMath.channelOf(5885))
        assertEquals(184, WifiMath.channelOf(4920))
        assertNull(WifiMath.channelOf(5182))
    }

    @Test
    fun `6 GHz and 60 GHz channels`() {
        assertEquals(1, WifiMath.channelOf(5955))
        assertEquals(2, WifiMath.channelOf(5935))
        assertEquals(37, WifiMath.channelOf(6135))
        assertEquals(233, WifiMath.channelOf(7115))
        assertEquals(1, WifiMath.channelOf(58_320))
        assertEquals(2, WifiMath.channelOf(60_480))
        assertNull(WifiMath.channelOf(0))
        assertNull(WifiMath.channelOf(3000))
    }

    @Test
    fun `bands`() {
        assertEquals(WifiBand.GHZ_2_4, WifiMath.bandOf(2437))
        assertEquals(WifiBand.GHZ_5, WifiMath.bandOf(5180))
        assertEquals(WifiBand.GHZ_6, WifiMath.bandOf(5955))
        assertEquals(WifiBand.GHZ_60, WifiMath.bandOf(60_480))
        assertNull(WifiMath.bandOf(900))
    }

    // ── 代际、加密方式、带宽 ──

    @Test
    fun `generation from wifi standard, 11ax on 6 GHz is Wi-Fi 6E`() {
        assertEquals(WifiGeneration.LEGACY, WifiMath.generationOf(ScanResult.WIFI_STANDARD_LEGACY, 2437))
        assertEquals(WifiGeneration.WIFI_4, WifiMath.generationOf(ScanResult.WIFI_STANDARD_11N, 2437))
        assertEquals(WifiGeneration.WIFI_5, WifiMath.generationOf(ScanResult.WIFI_STANDARD_11AC, 5180))
        assertEquals(WifiGeneration.WIFI_6, WifiMath.generationOf(ScanResult.WIFI_STANDARD_11AX, 5180))
        assertEquals(WifiGeneration.WIFI_6E, WifiMath.generationOf(ScanResult.WIFI_STANDARD_11AX, 5955))
        assertEquals(WifiGeneration.WIFI_6, WifiMath.generationOf(ScanResult.WIFI_STANDARD_11AX, null))
        assertEquals(WifiGeneration.WIFI_7, WifiMath.generationOf(ScanResult.WIFI_STANDARD_11BE, 5955))
        assertEquals(WifiGeneration.WIGIG, WifiMath.generationOf(ScanResult.WIFI_STANDARD_11AD, 60_480))
        assertNull(WifiMath.generationOf(ScanResult.WIFI_STANDARD_UNKNOWN, 5180))
        assertNull(WifiMath.generationOf(99, 5180))
    }

    @Test
    fun `security types`() {
        assertEquals(WifiSecurity.OPEN, WifiMath.securityOf(WifiInfo.SECURITY_TYPE_OPEN))
        assertEquals(WifiSecurity.WPA_PSK, WifiMath.securityOf(WifiInfo.SECURITY_TYPE_PSK))
        assertEquals(WifiSecurity.WPA3_SAE, WifiMath.securityOf(WifiInfo.SECURITY_TYPE_SAE))
        assertEquals(WifiSecurity.WPA3_EAP, WifiMath.securityOf(WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE))
        assertEquals(WifiSecurity.PASSPOINT, WifiMath.securityOf(WifiInfo.SECURITY_TYPE_PASSPOINT_R3))
        assertNull(WifiMath.securityOf(WifiInfo.SECURITY_TYPE_UNKNOWN))
        assertNull(WifiMath.securityOf(1000))
    }

    @Test
    fun `channel width codes`() {
        assertEquals(WifiChannelWidth.MHZ_20, WifiMath.channelWidthOf(ScanResult.CHANNEL_WIDTH_20MHZ))
        assertEquals(WifiChannelWidth.MHZ_80, WifiMath.channelWidthOf(ScanResult.CHANNEL_WIDTH_80MHZ))
        assertEquals(WifiChannelWidth.MHZ_80_PLUS_80, WifiMath.channelWidthOf(ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ))
        assertEquals(WifiChannelWidth.MHZ_320, WifiMath.channelWidthOf(ScanResult.CHANNEL_WIDTH_320MHZ))
        assertEquals("80+80", WifiChannelWidth.MHZ_80_PLUS_80.label)
        assertNull(WifiMath.channelWidthOf(-1))
    }

    // ── 带宽：按 BSSID 在扫描结果里找 ──

    @Test
    fun `hidden or empty bssid is not real`() {
        assertFalse(WifiMath.isRealBssid(null))
        assertFalse(WifiMath.isRealBssid("02:00:00:00:00:00"))
        assertFalse(WifiMath.isRealBssid("00:00:00:00:00:00"))
        assertFalse(WifiMath.isRealBssid("not a mac"))
        assertTrue(WifiMath.isRealBssid("a4:2b:b0:12:34:56"))
        assertTrue(WifiMath.isRealBssid("A4:2B:B0:12:34:56"))
    }

    @Test
    fun `width comes from the matching scan entry only`() {
        val scans = listOf(
            ScanEntry("aa:bb:cc:00:00:01", ScanResult.CHANNEL_WIDTH_20MHZ),
            ScanEntry("AA:BB:CC:00:00:02", ScanResult.CHANNEL_WIDTH_80MHZ),
            ScanEntry(null, ScanResult.CHANNEL_WIDTH_160MHZ),
        )
        assertEquals(WifiChannelWidth.MHZ_80, WifiMath.channelWidthFor("aa:bb:cc:00:00:02", scans))
        assertNull(WifiMath.channelWidthFor("aa:bb:cc:00:00:03", scans))
        // 没有位置权限时 BSSID 被隐藏：不去匹配
        assertNull(WifiMath.channelWidthFor("02:00:00:00:00:00", scans + ScanEntry("02:00:00:00:00:00", 1)))
        assertNull(WifiMath.channelWidthFor("aa:bb:cc:00:00:01", emptyList()))
    }

    // ── 一条读数 ──

    @Test
    fun `off and disconnected readings carry no numbers`() {
        val off = WifiMath.reading(false, true, -50, 5180, 866, 6, 4, WifiChannelWidth.MHZ_80, 1L)
        assertEquals(WifiReading(WifiLink.OFF, timestampNanos = 1L), off)
        val disconnected = WifiMath.reading(true, false, -50, 5180, 866, 6, 4, WifiChannelWidth.MHZ_80, 2L)
        assertEquals(WifiReading(WifiLink.DISCONNECTED, timestampNanos = 2L), disconnected)
        assertNull(disconnected.channel)
    }

    @Test
    fun `connected reading maps every field and drops invalid ones`() {
        val r = WifiMath.reading(
            enabled = true,
            connected = true,
            rawRssi = -58,
            rawFrequency = 5180,
            rawLinkSpeed = 866,
            standard = ScanResult.WIFI_STANDARD_11AX,
            securityType = WifiInfo.SECURITY_TYPE_SAE,
            width = WifiChannelWidth.MHZ_80,
            timestampNanos = 3L,
        )
        assertEquals(WifiLink.CONNECTED, r.link)
        assertEquals(-58, r.rssiDbm)
        assertEquals(5180, r.frequencyMhz)
        assertEquals(36, r.channel)
        assertEquals(866, r.linkSpeedMbps)
        assertEquals(WifiGeneration.WIFI_6, r.generation)
        assertEquals(WifiSecurity.WPA3_SAE, r.security)
        assertEquals(WifiChannelWidth.MHZ_80, r.channelWidth)

        // 系统还没给出数值（刚连上）、旧版本拿不到代际和加密方式
        val early = WifiMath.reading(true, true, -127, 0, -1, null, null, null, 4L)
        assertEquals(WifiLink.CONNECTED, early.link)
        assertNull(early.rssiDbm)
        assertNull(early.frequencyMhz)
        assertNull(early.channel)
        assertNull(early.linkSpeedMbps)
        assertNull(early.generation)
        assertNull(early.security)
    }
}
