package dev.toolbox.feature.wifisignal

import dev.toolbox.core.source.wifi.WifiAccessPoint
import dev.toolbox.core.source.wifi.WifiBand
import dev.toolbox.core.source.wifi.WifiChannelWidth
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.core.source.wifi.WifiScanMath
import dev.toolbox.core.source.wifi.WifiScanSnapshot
import dev.toolbox.core.source.wifi.WifiScanState
import dev.toolbox.core.source.wifi.WifiScanStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiSignalModelTest {

    private val sec = 1_000_000_000L

    private val home = WifiAccessPoint("aa:aa:aa:aa:aa:01", "家里", -48, 5180, centerMhz = 5210, width = WifiChannelWidth.MHZ_80)
    private val neighbor = WifiAccessPoint("aa:aa:aa:aa:aa:02", "邻居", -72, 2437)
    private val weak = WifiAccessPoint("aa:aa:aa:aa:aa:03", null, -90, 2412)
    private val cafe = WifiAccessPoint("aa:aa:aa:aa:aa:04", "咖啡店", -65, 2462)

    private val connected = WifiReading(
        WifiLink.CONNECTED, rssiDbm = -48, frequencyMhz = 5180, linkSpeedMbps = 866,
        channelWidth = WifiChannelWidth.MHZ_80, timestampNanos = 100 * sec, ssid = "家里", bssid = "AA:AA:AA:AA:AA:01",
    )

    private fun snapshot(vararg aps: WifiAccessPoint, state: WifiScanState = WifiScanState.READY, now: Long = 100 * sec) =
        WifiScanSnapshot(state, aps.toList(), aps.maxOfOrNull { it.lastSeenNanos }, WifiScanStatus(), now)

    @Test
    fun `quality thresholds follow the design`() {
        assertEquals(WifiQuality.STRONG, wifiQuality(-59))
        assertEquals(WifiQuality.MEDIUM, wifiQuality(-60))
        assertEquals(WifiQuality.MEDIUM, wifiQuality(-79))
        assertEquals(WifiQuality.WEAK, wifiQuality(-80))
        assertNull(wifiQuality(null))
    }

    @Test
    fun `block height scales with rssi and never vanishes`() {
        assertEquals(1f, blockHeight(-55), 1e-6f)
        assertEquals(1f, blockHeight(-20), 1e-6f)
        assertEquals(0.5f, blockHeight(-75), 1e-6f)
        assertEquals(MIN_BLOCK_HEIGHT, blockHeight(-100), 1e-6f)
    }

    @Test
    fun `channel blocks cover each access point's span in the chosen band, strongest first`() {
        val blocks = channelBlocks(WifiBand.GHZ_2_4, listOf(neighbor, weak, cafe, home), null, null)
        assertEquals(3, blocks.size)
        // 强的先画，矮的叠在前面
        assertEquals(listOf(blockHeight(-65), blockHeight(-72), blockHeight(-90)), blocks.map { it.height })
        // 信道 6（2437 MHz，20 MHz 宽）：2427–2447 在 2400–2495 里的位置
        val ch6 = blocks[1]
        assertEquals(27f / 95f, ch6.from, 1e-4f)
        assertEquals(47f / 95f, ch6.to, 1e-4f)
        assertFalse(blocks.any { it.current })

        val five = channelBlocks(WifiBand.GHZ_5, listOf(neighbor, home), "AA:AA:AA:AA:AA:01", connected)
        assertEquals(1, five.size)
        assertTrue(five.single().current)
        assertEquals(0f, five.single().from, 0f)
        assertEquals(WifiScanMath.chartPosition(WifiBand.GHZ_5, 5250), five.single().to, 0f)
    }

    @Test
    fun `current connection keeps its place by strength and wins ties`() {
        val stronger = neighbor.copy(bssid = "ff:01", rssiDbm = -40)
        val equal = neighbor.copy(bssid = "ff:02", rssiDbm = neighbor.rssiDbm)
        val blocks = channelBlocks(WifiBand.GHZ_2_4, listOf(neighbor, stronger, equal), neighbor.bssid, null)
        assertEquals(listOf(false, false, true), blocks.map { it.current })
        assertEquals(blockHeight(-40), blocks.first().height, 0f)
    }

    @Test
    fun `current connection is drawn from the reading when the scan misses it`() {
        val blocks = channelBlocks(WifiBand.GHZ_5, emptyList(), "aa:aa:aa:aa:aa:01", connected)
        assertEquals(1, blocks.size)
        assertTrue(blocks.single().current)
        // 不在这个频段就不画
        assertTrue(channelBlocks(WifiBand.GHZ_2_4, emptyList(), "aa:aa:aa:aa:aa:01", connected).isEmpty())
    }

    @Test
    fun `blocks past the chart edge are clipped`() {
        val edge = WifiAccessPoint("bb", "x", -50, 2484, width = WifiChannelWidth.MHZ_40)
        val block = channelBlocks(WifiBand.GHZ_2_4, listOf(edge), null, null).single()
        assertEquals(1f, block.to, 0f)
        assertTrue(block.from < 1f)
    }

    @Test
    fun `default band follows choice, then connection, then the busiest band`() {
        assertEquals(WifiBand.GHZ_6, defaultBand(WifiBand.GHZ_6, WifiBand.GHZ_5, listOf(neighbor)))
        assertEquals(WifiBand.GHZ_5, defaultBand(null, WifiBand.GHZ_5, listOf(neighbor, cafe)))
        assertEquals(WifiBand.GHZ_2_4, defaultBand(null, null, listOf(neighbor, cafe, home)))
        assertEquals(WifiBand.GHZ_5, defaultBand(null, null, listOf(home)))
        assertEquals(WifiBand.GHZ_2_4, defaultBand(null, null, emptyList()))
    }

    @Test
    fun `band options always list 2_4, 5 and 6 GHz and add 60 GHz only when seen`() {
        val options = bandOptions(listOf(neighbor, cafe, home))
        assertEquals(listOf(WifiBand.GHZ_2_4, WifiBand.GHZ_5, WifiBand.GHZ_6), options.map { it.band })
        assertEquals(listOf(2, 1, 0), options.map { it.count })
        val wigig = WifiAccessPoint("cc", "x", -50, 60_480)
        assertEquals(WifiBand.GHZ_60, bandOptions(listOf(wigig)).last().band)
    }

    @Test
    fun `ticks are positioned inside the chart`() {
        val ticks = chartTicks(WifiBand.GHZ_2_4)
        assertEquals(listOf(1, 6, 11, 13), ticks.map { it.channel })
        assertEquals(12f / 95f, ticks.first().position, 1e-4f)
        WifiBand.entries.forEach { band -> chartTicks(band).forEach { assertTrue(it.position in 0f..1f) } }
    }

    @Test
    fun `rows mark the current connection and old results`() {
        val old = neighbor.copy(lastSeenNanos = 40 * sec)
        val fresh = home.copy(lastSeenNanos = 100 * sec)
        assertTrue(apRow(fresh, "AA:AA:AA:AA:AA:01", 100 * sec).current)
        assertNull(apRow(fresh, null, 100 * sec).ageSeconds)
        assertEquals(60L, apRow(old, null, 100 * sec).ageSeconds)
        // 29 秒内的不标
        assertNull(apRow(neighbor.copy(lastSeenNanos = 71 * sec), null, 100 * sec).ageSeconds)
    }

    @Test
    fun `state puts the current connection first`() {
        val aps = arrayOf(
            neighbor.copy(lastSeenNanos = 90 * sec),
            home.copy(lastSeenNanos = 95 * sec),
            cafe.copy(lastSeenNanos = 92 * sec),
        )
        val scan = WifiScanSnapshot(WifiScanState.READY, aps.toList(), 95 * sec, WifiScanStatus(throttleEnabled = true), 100 * sec)
        val state = buildWifiState(true, connected, scan, continuous = true, bandChoice = null)
        assertEquals(listOf("家里", "咖啡店", "邻居"), state.accessPoints.map { it.ssid })
        assertTrue(state.accessPoints.first().current)
        assertEquals(WifiBand.GHZ_5, state.band)
        assertEquals(WifiChannelWidth.MHZ_80, state.width)
        assertEquals(WifiQuality.STRONG, state.quality)
        assertTrue(state.throttled)
        assertTrue(state.continuous)
        assertFalse(buildWifiState(true, connected, scan.copy(status = WifiScanStatus(throttleEnabled = false)), true, null).throttled)
        // 问不到限制开没开的系统按开着算
        assertTrue(buildWifiState(true, connected, scan.copy(status = WifiScanStatus()), true, null).throttled)
    }

    @Test
    fun `time passing alone does not change the state`() {
        val before = buildWifiState(true, connected, snapshot(home, neighbor), false, null)
        val after = buildWifiState(true, connected.copy(timestampNanos = 103 * sec), snapshot(home, neighbor, now = 103 * sec), false, null)
        assertEquals(before, after)
    }

    @Test
    fun `parts that did not change keep their objects`() {
        val before = buildWifiState(true, connected, snapshot(home, neighbor), false, null)
        // 只有当前连接的信号变了
        val stronger = buildWifiState(true, connected.copy(rssiDbm = -45), snapshot(home, neighbor), false, null)
        val after = stronger.keeping(before)
        assertEquals(stronger, after)
        assertEquals(-45, after.rssiDbm)
        assertSame(before.accessPoints, after.accessPoints)
        assertSame(before.bands, after.bands)
        assertSame(before.chart, after.chart)
        assertSame(before.ticks, after.ticks)
        // 扫到了新的热点
        val more = buildWifiState(true, connected, snapshot(home, neighbor, cafe), false, WifiBand.GHZ_2_4)
        val next = more.keeping(before)
        assertEquals(more, next)
        assertNotSame(before.accessPoints, next.accessPoints)
        assertSame(more, more.keeping(null))
    }

    @Test
    fun `blocked scans show no access points but keep the connection`() {
        val state = buildWifiState(true, connected, snapshot(neighbor, state = WifiScanState.LOCATION_OFF), false, null)
        assertTrue(state.accessPoints.isEmpty())
        assertEquals(WifiScanState.LOCATION_OFF, state.scanState)
        assertEquals(-48, state.rssiDbm)
        // 扫描被拦住时「扫描周围」不可点，但正在连续扫描时要能停
        assertFalse(state.canToggleScan)
        assertTrue(buildWifiState(true, connected, snapshot(neighbor, state = WifiScanState.WIFI_OFF), true, null).canToggleScan)
        assertTrue(buildWifiState(true, connected, snapshot(neighbor), false, null).canToggleScan)
        // 还没有扫描快照（没有权限）时也一样
        val noScan = buildWifiState(true, connected, null, false, null)
        assertNull(noScan.scanState)
        assertTrue(noScan.canToggleScan)
        assertEquals(WifiBand.GHZ_5, noScan.band)
        // 没有 Wi-Fi
        assertFalse(buildWifiState(false, null, null, false, null).present)
    }

    @Test
    fun `width falls back to the scan result of the connected bssid`() {
        val reading = connected.copy(channelWidth = null)
        val scan = snapshot(home)
        assertEquals(WifiChannelWidth.MHZ_80, buildWifiState(true, reading, scan, false, null).width)
        val off = WifiReading(WifiLink.OFF, timestampNanos = 1)
        assertNull(buildWifiState(true, off, scan, false, null).width)
        assertNull(buildWifiState(true, off, scan, false, null).rssiDbm)
    }

    @Test
    fun `negative readings use the minus sign`() {
        assertEquals("−48", signed(-48))
        assertEquals("5", signed(5))
    }
}
