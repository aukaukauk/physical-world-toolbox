package dev.toolbox.feature.wifisignal

import dev.toolbox.core.source.wifi.WifiAccessPoint
import dev.toolbox.core.source.wifi.WifiBand
import dev.toolbox.core.source.wifi.WifiBeacon
import dev.toolbox.core.source.wifi.WifiChannelWidth
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.core.source.wifi.WifiScanSnapshot
import dev.toolbox.core.source.wifi.WifiScanState
import dev.toolbox.core.source.wifi.WifiScanStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiApDetailTest {

    private val sec = 1_000_000_000L
    private val table = OuiIndex("A42BB0\tTP-Link\n".toByteArray())

    private val home5 = WifiAccessPoint(
        "a4:2b:b0:12:34:56", "Home-5G", -58, 5180, centerMhz = 5210, width = WifiChannelWidth.MHZ_80,
        beacon = WifiBeacon(countryCode = "CN"),
    )
    private val home24 = WifiAccessPoint("a4:2b:b0:12:34:57", "Home", -49, 2437, beacon = WifiBeacon())
    private val guest = WifiAccessPoint("a6:2b:b0:12:34:56", "Guest", -60, 5180, beacon = WifiBeacon())
    private val stranger = WifiAccessPoint("3c:84:6a:00:00:01", "Cafe", -70, 2412, beacon = WifiBeacon())

    private val all = listOf(home5, home24, guest, stranger)

    @Test
    fun `detail of the connected router`() {
        val d = apDetail(home5, all, "A4:2B:B0:12:34:56", table)
        assertEquals(ApVendor(ApVendorKind.FOUND, "TP-Link", "A4:2B:B0"), d.vendor)
        // 同一台路由器的其他网络：按频率排，2.4 GHz 在前
        assertEquals(listOf(home24, guest), d.siblings)
    }

    @Test
    fun `detail of a nearby network`() {
        val d = apDetail(stranger, all, "a4:2b:b0:12:34:56", table)
        assertTrue(d.siblings.isEmpty())
    }

    @Test
    fun `vendor fallbacks`() {
        assertEquals(ApVendor(ApVendorKind.GUESSED, "TP-Link", "A6:2B:B0"), vendorOf("a6:2b:b0:12:34:56", table))
        assertEquals(ApVendor(ApVendorKind.LOCAL, null, "A6:00:00"), vendorOf("a6:00:00:12:34:56", table))
        assertEquals(ApVendor(ApVendorKind.NOT_IN_TABLE, null, "3C:84:6A"), vendorOf("3c:84:6a:00:00:01", table))
        // 厂商表还没读好：不说「未收录」
        assertNull(apDetail(home5, all, null, oui = null).vendor)
        assertNull(vendorOf("bad", table))
    }

    @Test
    fun `same device means the middle four bytes match`() {
        assertTrue(sameDevice("a4:2b:b0:12:34:56", "a6:2b:b0:12:34:56"))
        assertTrue(sameDevice("a4:2b:b0:12:34:56", "a4:2b:b0:12:34:57"))
        assertFalse(sameDevice("a4:2b:b0:12:34:56", "a4:2b:b1:12:34:56"))
        assertFalse(sameDevice("a4:2b:b0:12:34:56", "a4:2b:b0:12:35:56"))
        assertFalse(sameDevice("a4:2b:b0:12:34:56", "nonsense"))
    }

    @Test
    fun `utilization percent`() {
        assertEquals(50, utilizationPercent(128 / 255f))
        assertEquals(0, utilizationPercent(-1f))
        assertEquals(100, utilizationPercent(2f))
    }

    // ── 选中、消失、回到列表 ──

    @Test
    fun `nothing selected means no detail`() {
        assertNull(detailFor(null, all, null, table, last = null))
    }

    @Test
    fun `selection matches regardless of case`() {
        val d = detailFor("A4:2B:B0:12:34:56", all, null, table, last = null)
        assertEquals(home5, d!!.ap)
    }

    @Test
    fun `a network that vanished before the vendor table was read still gets its vendor`() {
        val first = detailFor(home5.bssid, all, home5.bssid, oui = null, last = null)
        val gone = detailFor(home5.bssid, listOf(stranger), home5.bssid, oui = null, last = first)
        assertNull(gone!!.vendor)
        val later = detailFor(home5.bssid, listOf(stranger), home5.bssid, table, last = gone)
        assertEquals("TP-Link", later!!.vendor?.name)
    }

    @Test
    fun `a vanished network keeps its last data`() {
        val first = detailFor(home5.bssid, all, home5.bssid, table, last = null)
        val gone = detailFor(home5.bssid, listOf(stranger), home5.bssid, table, last = first)
        assertEquals(home5, gone!!.ap)
        assertEquals(first!!.siblings, gone.siblings)
        // 又扫到了：换回新数据
        val seen = home5.copy(rssiDbm = -50)
        val back = detailFor(home5.bssid, listOf(seen, stranger), home5.bssid, table, last = gone)
        assertEquals(seen, back!!.ap)
    }

    @Test
    fun `a vanished network with no earlier detail shows nothing`() {
        assertNull(detailFor(home5.bssid, listOf(stranger), null, table, last = null))
        // 上一份是别的热点的详情，不拿来顶
        val other = detailFor(stranger.bssid, all, null, table, last = null)
        assertNull(detailFor(home5.bssid, listOf(stranger), null, table, last = other))
    }

    // ── 接进页面状态 ──

    private val reading = WifiReading(
        WifiLink.CONNECTED, rssiDbm = -58, frequencyMhz = 5180, channelWidth = WifiChannelWidth.MHZ_80,
        timestampNanos = 100 * sec, ssid = "Home-5G", bssid = "A4:2B:B0:12:34:56",
    )

    private fun snapshot(aps: List<WifiAccessPoint>, state: WifiScanState = WifiScanState.READY) =
        WifiScanSnapshot(state, aps, if (aps.isEmpty()) null else 95 * sec, WifiScanStatus(), 100 * sec)

    @Test
    fun `page state names the emptiest channel of the chart band`() {
        val state = buildWifiState(true, reading, snapshot(all), continuous = false, bandChoice = null)
        assertEquals(WifiBand.GHZ_5, state.band)
        assertEquals("36–48", state.bestChannel)
        val on24 = buildWifiState(true, reading, snapshot(all), continuous = false, bandChoice = WifiBand.GHZ_2_4)
        assertEquals("11", on24.bestChannel)
        assertNull(buildWifiState(true, reading, snapshot(all), continuous = false, bandChoice = WifiBand.GHZ_6).bestChannel)
    }

    @Test
    fun `no scan results means no advice`() {
        assertNull(buildWifiState(true, reading, null, continuous = false, bandChoice = null).bestChannel)
        assertNull(buildWifiState(true, reading, snapshot(emptyList()), continuous = false, bandChoice = null).bestChannel)
        val off = buildWifiState(true, reading, snapshot(all, WifiScanState.WIFI_OFF), continuous = false, bandChoice = null)
        assertNull(off.bestChannel)
    }

    @Test
    fun `page state carries the selected detail`() {
        val state = buildWifiState(true, reading, snapshot(all), false, null, selectedBssid = guest.bssid, oui = table)
        val d = state.detail!!
        assertEquals(guest, d.ap)
        assertEquals(ApVendorKind.GUESSED, d.vendor!!.kind)
        // 当前连接和同一台路由器的另一个网络
        assertEquals(listOf(home24, home5), d.siblings)
        assertNull(buildWifiState(true, reading, snapshot(all), false, null).detail)
    }

    @Test
    fun `detail survives the scan being blocked`() {
        val before = buildWifiState(true, reading, snapshot(all), false, null, selectedBssid = guest.bssid, oui = table)
        val after = buildWifiState(
            true, reading, snapshot(emptyList(), WifiScanState.LOCATION_OFF), false, null,
            selectedBssid = guest.bssid, lastDetail = before.detail, oui = table,
        )
        val detail = after.detail!!
        assertEquals(guest, detail.ap)
    }

    // ── 读数区的信号 ──

    @Test
    fun `the connected router shows the live signal`() {
        // 连接信息每半秒一次是 −52；扫描缓存里还是 −58
        val live = reading.copy(rssiDbm = -52)
        val d = buildWifiState(true, live, snapshot(all), false, null, selectedBssid = home5.bssid, oui = table).detail!!
        assertEquals(-52, d.liveRssiDbm)
        assertEquals(-52, d.rssiDbm)
        // 扫描结果那一条不动
        assertEquals(-58, d.ap.rssiDbm)
    }

    @Test
    fun `another network shows its scanned signal and how old it is`() {
        val seen = guest.copy(lastSeenNanos = 40 * sec)
        val d = buildWifiState(
            true, reading.copy(rssiDbm = -52), snapshot(listOf(home5, seen)), false, null,
            selectedBssid = guest.bssid, oui = table,
        ).detail!!
        assertNull(d.liveRssiDbm)
        assertEquals(-60, d.rssiDbm)
        // 快照是第 100 秒的
        assertEquals(60L, d.ageSeconds)
    }

    @Test
    fun `a vanished connection shows its last scan with a fresh age`() {
        val seen = home5.copy(lastSeenNanos = 95 * sec)
        val first = buildWifiState(
            true, reading.copy(rssiDbm = -52), snapshot(listOf(seen, stranger)), false, null,
            selectedBssid = home5.bssid, oui = table,
        )
        assertEquals(-52, first.detail!!.rssiDbm)
        val later = buildWifiState(
            true, reading.copy(rssiDbm = -50), snapshot(listOf(stranger)).copy(timestampNanos = 130 * sec), false, null,
            selectedBssid = home5.bssid, lastDetail = first.detail, oui = table,
        )
        val d = later.detail!!
        // 不混进实时信号，写明多旧
        assertNull(d.liveRssiDbm)
        assertEquals(-58, d.rssiDbm)
        assertEquals(35L, d.ageSeconds)
    }

    @Test
    fun `scan age needs both times`() {
        assertNull(scanAgeSeconds(home5.copy(lastSeenNanos = 95 * sec), null))
        assertNull(scanAgeSeconds(home5.copy(lastSeenNanos = 0L), 100 * sec))
        // 快照比结果还早（时钟抖动）按 0 算
        assertEquals(0L, scanAgeSeconds(home5.copy(lastSeenNanos = 101 * sec), 100 * sec))
    }
}
