package dev.toolbox.core.source.wifi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiScanTest {

    // ── 加密方式 ──

    @Test
    fun `security from capability strings`() {
        assertEquals(WifiApSecurity.OPEN, WifiScanMath.securityOf("[ESS]"))
        assertEquals(WifiApSecurity.OPEN, WifiScanMath.securityOf(""))
        assertEquals(WifiApSecurity.OPEN, WifiScanMath.securityOf(null))
        assertEquals(WifiApSecurity.WEP, WifiScanMath.securityOf("[WEP][ESS]"))
        assertEquals(WifiApSecurity.WPA_PSK, WifiScanMath.securityOf("[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS][WPS]"))
        assertEquals(WifiApSecurity.WPA_PSK, WifiScanMath.securityOf("[WPA-PSK-TKIP+CCMP][WPA2-PSK-TKIP+CCMP][ESS]"))
        assertEquals(WifiApSecurity.WPA3_SAE, WifiScanMath.securityOf("[RSN-SAE-CCMP][ESS][MFPR][MFPC]"))
        assertEquals(WifiApSecurity.WPA2_WPA3, WifiScanMath.securityOf("[RSN-PSK+SAE-CCMP][ESS][MFPC]"))
        assertEquals(WifiApSecurity.EAP, WifiScanMath.securityOf("[WPA2-EAP/SHA1-CCMP][RSN-EAP/SHA1-CCMP][ESS]"))
        assertEquals(WifiApSecurity.WPA3_EAP_192, WifiScanMath.securityOf("[RSN-EAP_SUITE_B_192-GCMP-256][ESS][MFPR]"))
        assertEquals(WifiApSecurity.OWE, WifiScanMath.securityOf("[RSN-OWE-CCMP][ESS][MFPR][MFPC]"))
        assertEquals(WifiApSecurity.WAPI_PSK, WifiScanMath.securityOf("[WAPI-PSK-SMS4][ESS]"))
        assertEquals(WifiApSecurity.WAPI_CERT, WifiScanMath.securityOf("[WAPI-CERT-SMS4][ESS]"))
        // OWE 过渡模式里开放的那个 BSS
        assertEquals(WifiApSecurity.OPEN, WifiScanMath.securityOf("[RSN-OWE_TRANSITION-CCMP][ESS]"))
        // 认不出的认证方式
        assertEquals(WifiApSecurity.OTHER, WifiScanMath.securityOf("[RSN-FOO-CCMP][ESS]"))
        // 大小写和多余空白
        assertEquals(WifiApSecurity.WPA_PSK, WifiScanMath.securityOf(" [wpa2-psk-ccmp] [ess] "))
    }

    // ── 网络名 ──

    @Test
    fun `ssid strips quotes and treats empty or unknown as hidden`() {
        assertEquals("家里", WifiScanMath.ssidOf("家里"))
        assertEquals("Office", WifiScanMath.ssidOf("\"Office\""))
        assertNull(WifiScanMath.ssidOf(""))
        assertNull(WifiScanMath.ssidOf(null))
        assertNull(WifiScanMath.ssidOf("<unknown ssid>"))
        assertNull(WifiScanMath.ssidOf("\u0000\u0000\u0000"))
        assertTrue(WifiAccessPoint("aa", null, -50, 2412).hidden)
        assertFalse(WifiAccessPoint("aa", "x", -50, 2412).hidden)
    }

    // ── 频率、信道 ──

    @Test
    fun `channel numbers map back to frequencies`() {
        assertEquals(2412, WifiScanMath.frequencyOf(WifiBand.GHZ_2_4, 1))
        assertEquals(2472, WifiScanMath.frequencyOf(WifiBand.GHZ_2_4, 13))
        assertEquals(2484, WifiScanMath.frequencyOf(WifiBand.GHZ_2_4, 14))
        assertNull(WifiScanMath.frequencyOf(WifiBand.GHZ_2_4, 15))
        assertEquals(5180, WifiScanMath.frequencyOf(WifiBand.GHZ_5, 36))
        assertEquals(5825, WifiScanMath.frequencyOf(WifiBand.GHZ_5, 165))
        assertNull(WifiScanMath.frequencyOf(WifiBand.GHZ_5, 1))
        assertEquals(5955, WifiScanMath.frequencyOf(WifiBand.GHZ_6, 1))
        assertEquals(5935, WifiScanMath.frequencyOf(WifiBand.GHZ_6, 2))
        assertEquals(7115, WifiScanMath.frequencyOf(WifiBand.GHZ_6, 233))
        assertEquals(58_320, WifiScanMath.frequencyOf(WifiBand.GHZ_60, 1))
        assertNull(WifiScanMath.frequencyOf(WifiBand.GHZ_60, 7))
        // 和 WifiMath.channelOf 互逆
        listOf(1, 6, 11, 13).forEach { ch ->
            assertEquals(ch, WifiMath.channelOf(WifiScanMath.frequencyOf(WifiBand.GHZ_2_4, ch)!!))
        }
        listOf(36, 64, 100, 149, 165).forEach { ch ->
            assertEquals(ch, WifiMath.channelOf(WifiScanMath.frequencyOf(WifiBand.GHZ_5, ch)!!))
        }
        listOf(1, 65, 129, 193, 233).forEach { ch ->
            assertEquals(ch, WifiMath.channelOf(WifiScanMath.frequencyOf(WifiBand.GHZ_6, ch)!!))
        }
    }

    @Test
    fun `every chart tick lies inside one of its band's chart ranges`() {
        WifiBand.entries.forEach { band ->
            val ranges = WifiScanMath.chartRanges(band)
            WifiScanMath.chartTicks(band).forEach { ch ->
                val f = WifiScanMath.frequencyOf(band, ch)
                assertTrue("$band $ch", f != null && ranges.any { f in it })
            }
        }
    }

    @Test
    fun `chart position runs from edge to edge and shrinks the gaps without channels`() {
        WifiBand.entries.forEach { band ->
            val ranges = WifiScanMath.chartRanges(band)
            assertEquals(0f, WifiScanMath.chartPosition(band, ranges.first().first), 0f)
            assertEquals(1f, WifiScanMath.chartPosition(band, ranges.last().last), 1e-6f)
            assertEquals(0f, WifiScanMath.chartPosition(band, ranges.first().first - 50), 0f)
            assertEquals(1f, WifiScanMath.chartPosition(band, ranges.last().last + 50), 1e-6f)
            // 频率越高越靠右，同样宽的信道画得一样宽
            val xs = (ranges.first().first..ranges.last().last).map { WifiScanMath.chartPosition(band, it) }
            assertTrue(xs.zipWithNext().all { (a, b) -> b > a })
        }
        fun width(from: Int, to: Int) =
            WifiScanMath.chartPosition(WifiBand.GHZ_5, to) - WifiScanMath.chartPosition(WifiBand.GHZ_5, from)
        assertEquals(width(5170, 5250), width(5735, 5815), 1e-5f)
        assertEquals(width(5170, 5250), width(5490, 5570), 1e-5f)
        // 64 和 100 之间 160 MHz 的空档，画得比一个 20 MHz 的信道还窄
        assertTrue(width(5330, 5490) < width(5170, 5190))
    }

    @Test
    fun `center frequency falls back to the primary channel when implausible`() {
        assertEquals(5210, WifiScanMath.centerOf(5180, 5210, WifiChannelWidth.MHZ_80))
        // 20 MHz 时系统常给 0
        assertEquals(2437, WifiScanMath.centerOf(2437, 0, WifiChannelWidth.MHZ_20))
        // 离主信道超过带宽一半：不可信
        assertEquals(5180, WifiScanMath.centerOf(5180, 5500, WifiChannelWidth.MHZ_80))
        assertEquals(5775, WifiScanMath.secondCenterOf(5775, WifiChannelWidth.MHZ_80_PLUS_80))
        assertNull(WifiScanMath.secondCenterOf(5775, WifiChannelWidth.MHZ_80))
        assertNull(WifiScanMath.secondCenterOf(0, WifiChannelWidth.MHZ_80_PLUS_80))
    }

    @Test
    fun `occupied ranges follow width and 80 plus 80 has two segments`() {
        val narrow = WifiAccessPoint("a", "x", -50, 2437)
        assertEquals(listOf(2427..2447), WifiScanMath.occupiedRanges(narrow))
        val wide = WifiAccessPoint("b", "y", -50, 5180, centerMhz = 5210, width = WifiChannelWidth.MHZ_80)
        assertEquals(listOf(5170..5250), WifiScanMath.occupiedRanges(wide))
        val split = WifiAccessPoint(
            "c", "z", -50, 5180, centerMhz = 5210, centerMhz2 = 5775, width = WifiChannelWidth.MHZ_80_PLUS_80,
        )
        assertEquals(listOf(5170..5250, 5735..5815), WifiScanMath.occupiedRanges(split))
    }

    @Test
    fun `access points are ordered current first then by signal, duplicates keep the newest`() {
        val a = WifiAccessPoint("aa", "A", -70, 2412)
        val b = WifiAccessPoint("bb", "B", -40, 2437)
        val c = WifiAccessPoint("cc", "C", -55, 5180)
        val d = WifiAccessPoint("dd", "D", -55, 5200)
        assertEquals(listOf("aa", "bb", "cc", "dd"), WifiScanMath.ordered(listOf(c, d, b, a), "AA").map { it.bssid })
        assertEquals(listOf("bb", "cc", "dd", "aa"), WifiScanMath.ordered(listOf(c, d, b, a), null).map { it.bssid })
        val old = a.copy(rssiDbm = -80, lastSeenNanos = 1)
        val new = a.copy(rssiDbm = -60, lastSeenNanos = 2)
        assertEquals(listOf(new), WifiScanMath.dedupe(listOf(old, new)))
        val other = old.copy(bssid = "00:11:22:33:44:77")
        val tied = new.copy(ssid = "同一时间的另一条")
        assertEquals(listOf(new, other), WifiScanMath.dedupe(listOf(old, other, new, tied, other)))
    }

    // ── 主动扫描的次数安排 ──

    @Test
    fun `throttled planner spaces requests and never exceeds four in the window`() {
        val p = WifiScanPlanner()
        var now = 0L
        val made = mutableListOf<Long>()
        // 一直想扫，每秒问一次，模拟 10 分钟
        while (now <= 600_000L) {
            if (p.canRequest(now, throttled = true)) {
                p.record(now, accepted = true)
                made += now
            }
            now += 1_000L
        }
        // 任意 120 秒（系统的窗口）里不超过 4 次
        made.forEach { t -> assertTrue(made.count { it in t until t + 120_000L } <= 4) }
        // 相邻两次至少隔 30 秒
        made.zipWithNext().forEach { (x, y) -> assertTrue(y - x >= 30_000L) }
        // 也不至于太慢：10 分钟里至少 18 次
        assertTrue("${made.size}", made.size >= 18)
        assertEquals(0L, made.first())
    }

    @Test
    fun `fifth request waits for the oldest to leave the window`() {
        val p = WifiScanPlanner(spacingMillis = 0L)
        listOf(0L, 1_000L, 2_000L, 3_000L).forEach { p.record(it, accepted = true) }
        assertFalse(p.canRequest(4_000L, throttled = true))
        assertEquals(122_000L, p.nextAllowedMillis(4_000L, throttled = true))
        assertTrue(p.canRequest(122_000L, throttled = true))
    }

    @Test
    fun `refusal backs off and acceptance clears it`() {
        val p = WifiScanPlanner()
        p.record(0L, accepted = false)
        assertTrue(p.refused)
        assertEquals(30_000L, p.nextAllowedMillis(1_000L, throttled = true))
        p.record(30_000L, accepted = true)
        assertFalse(p.refused)
        // 结果广播说没有更新：同样退避
        p.refusedLater(35_000L)
        assertTrue(p.refused)
        assertEquals(65_000L, p.nextAllowedMillis(40_000L, throttled = true))
        assertEquals(30_000L, p.lastRequestMillis)
    }

    @Test
    fun `unthrottled planner only keeps a short spacing`() {
        val p = WifiScanPlanner()
        assertTrue(p.canRequest(0L, throttled = false))
        listOf(0L, 10_000L, 20_000L, 30_000L, 40_000L).forEach {
            assertTrue("$it", p.canRequest(it, throttled = false))
            p.record(it, accepted = true)
        }
        assertFalse(p.canRequest(45_000L, throttled = false))
        assertEquals(50_000L, p.nextAllowedMillis(45_000L, throttled = false))
    }

    // ── 当前连接的名称、BSSID ──

    @Test
    fun `reading keeps ssid and a real bssid in lower case`() {
        fun read(ssid: String?, bssid: String?) = WifiMath.reading(
            enabled = true, connected = true, rawRssi = -50, rawFrequency = 2437, rawLinkSpeed = 72,
            standard = null, securityType = null, width = null, timestampNanos = 1L, ssid = ssid, bssid = bssid,
        )
        val r = read("家里", "AA:BB:CC:DD:EE:FF")
        assertEquals("家里", r.ssid)
        assertEquals("aa:bb:cc:dd:ee:ff", r.bssid)
        // 没有位置权限时系统给的占位 BSSID 不算
        assertNull(read(null, "02:00:00:00:00:00").bssid)
        assertNull(read(null, null).bssid)
    }
}
