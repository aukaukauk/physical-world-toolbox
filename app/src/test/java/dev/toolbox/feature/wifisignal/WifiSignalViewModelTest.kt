package dev.toolbox.feature.wifisignal

import dev.toolbox.core.source.wifi.WifiAccessPoint
import dev.toolbox.core.source.wifi.WifiBand
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.core.source.wifi.WifiScanSnapshot
import dev.toolbox.core.source.wifi.WifiScanState
import dev.toolbox.core.source.wifi.WifiScanStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WifiSignalViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val sec = 1_000_000_000L

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val router = WifiAccessPoint("a4:2b:b0:12:34:56", "Home-5G", -58, 5180)
    private val cafe = WifiAccessPoint("3c:84:6a:00:00:01", "Cafe", -70, 2412)

    private fun snapshot(vararg aps: WifiAccessPoint, state: WifiScanState = WifiScanState.READY) =
        WifiScanSnapshot(state, aps.toList(), if (aps.isEmpty()) null else 95 * sec, WifiScanStatus(), 100 * sec)

    @Test
    fun `one scan can serve strength age and vendor changes without stale values`() {
        val page = WifiPage()
        val source = snapshot(router.copy(lastSeenNanos = 93 * sec), cafe)
        val read = WifiReading(WifiLink.CONNECTED, -57, 5180, timestampNanos = sec, bssid = router.bssid.uppercase())
        val oui = OuiIndex("A42BB0\tHome\n".toByteArray())
        val a = page.show(read, source, false, null, router.bssid, null, 34)
        val b = page.show(read.copy(rssiDbm = -63), source, true, null, router.bssid, oui, 34)
        assertSame(a.chart, b.chart)
        assertSame(a.advice, b.advice)
        assertEquals("Home", b.detail?.vendor?.name)
        assertEquals(-63, b.detail?.liveRssiDbm)
        val c = page.show(read, source.copy(timestampNanos = 102 * sec), false, null, router.bssid, oui, 34)
        assertSame(b.accessPoints, c.accessPoints)
        assertSame(b.detail?.siblings, c.detail?.siblings)
        assertEquals(9L, c.detail?.ageSeconds)
        assertEquals(-57, c.detail?.liveRssiDbm)
        assertEquals(0L, c.reading?.timestampNanos)
    }

    @Test
    fun `scan replacement disconnected fallback and missing details match full rebuild`() {
        val page = WifiPage()
        val link = WifiReading(WifiLink.CONNECTED, -71, 5180, timestampNanos = sec, bssid = router.bssid)
        val gone = snapshot(cafe)
        val all = snapshot(cafe, router)
        var last: WifiSignalUiState? = null
        fun check(scan: WifiScanSnapshot?, r: WifiReading?, band: WifiBand? = null, selected: String? = router.bssid) {
            val next = buildWifiState(true, r, scan, false, band, selected, last?.detail, null, 34).keeping(last)
            assertEquals(next, page.show(r, scan, false, band, selected, null, 34))
            last = next
        }
        check(all, link)
        check(all.copy(newestResultNanos = 200 * sec), link)
        check(gone, link)
        check(gone, link.copy(rssiDbm = -55))
        check(gone, link, WifiBand.GHZ_2_4)
        check(all, link)
        check(all, link, selected = cafe.bssid)
        check(all, link.copy(bssid = cafe.bssid, frequencyMhz = 2412))
        check(all.copy(state = WifiScanState.WIFI_OFF), null)
        check(null, null)
        check(all, link, selected = null)
    }

    private class Harness(
        val vm: WifiSignalViewModel,
        val readings: MutableStateFlow<WifiReading>,
        val scans: MutableStateFlow<WifiScanSnapshot>,
        val ouiLoads: IntArray,
    )

    private fun TestScope.harness(): Harness {
        val readings = MutableStateFlow(WifiReading(WifiLink.DISCONNECTED, timestampNanos = 100 * sec))
        val scans = MutableStateFlow(snapshot(router, cafe))
        val loads = IntArray(1)
        val vm = WifiSignalViewModel(
            present = true,
            readings = readings,
            scans = { scans },
            loadOui = {
                loads[0]++
                OuiIndex("A42BB0\tTP-Link\n".toByteArray())
            },
            io = dispatcher,
            compute = dispatcher,
            sdkInt = 34,
        )
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.setActive(true)
        return Harness(vm, readings, scans, loads)
    }

    @Test
    fun `the list shows no detail until a row is picked`() = runTest(dispatcher) {
        val h = harness()
        assertEquals(2, h.vm.state.value.accessPoints.size)
        assertNull(h.vm.state.value.detail)
        assertEquals(0, h.ouiLoads[0])
    }

    @Test
    fun `new readings that show nothing new leave the page alone`() = runTest(dispatcher) {
        val h = harness()
        val before = h.vm.state.value
        h.readings.value = h.readings.value.copy(timestampNanos = 101 * sec)
        h.scans.value = snapshot(router, cafe).copy(
            status = WifiScanStatus(lastRequestMillis = 90_000L, nextRequestMillis = 120_000L, scanning = true),
            timestampNanos = 101 * sec,
        )
        assertSame(before, h.vm.state.value)
        // 连上了：信号要显示出来，周围热点没变，还是原来的列表
        h.readings.value = WifiReading(WifiLink.CONNECTED, rssiDbm = -61, frequencyMhz = 2412, timestampNanos = 102 * sec)
        assertEquals(-61, h.vm.state.value.rssiDbm)
        assertSame(before.accessPoints, h.vm.state.value.accessPoints)
    }

    @Test
    fun `the open detail keeps counting how old its result is`() = runTest(dispatcher) {
        val h = harness()
        val seen = router.copy(lastSeenNanos = 95 * sec)
        h.scans.value = snapshot(seen, cafe)
        h.vm.select(router.bssid)
        assertEquals(5L, h.vm.state.value.detail!!.ageSeconds)
        h.scans.value = snapshot(seen, cafe).copy(timestampNanos = 107 * sec)
        assertEquals(12L, h.vm.state.value.detail!!.ageSeconds)
    }

    @Test
    fun `picking a row opens its detail and loads the vendor table once`() = runTest(dispatcher) {
        val h = harness()
        h.vm.select(router.bssid)
        val d = h.vm.state.value.detail!!
        assertEquals(router, d.ap)
        assertEquals(ApVendor(ApVendorKind.FOUND, "TP-Link", "A4:2B:B0"), d.vendor)
        h.vm.select(null)
        h.vm.select(cafe.bssid)
        assertEquals(cafe, h.vm.state.value.detail!!.ap)
        assertEquals(1, h.ouiLoads[0])
    }

    @Test
    fun `back returns to the list`() = runTest(dispatcher) {
        val h = harness()
        h.vm.select(router.bssid)
        h.vm.select(null)
        assertNull(h.vm.state.value.detail)
    }

    @Test
    fun `a network that drops out of the scan stays on screen marked gone`() = runTest(dispatcher) {
        val h = harness()
        h.vm.select(router.bssid)
        h.scans.value = snapshot(cafe)
        val gone = h.vm.state.value.detail!!
        assertEquals(ApDetailStatus.GONE, gone.status)
        assertEquals(router, gone.ap)
        // 又扫到了
        h.scans.value = snapshot(router.copy(rssiDbm = -50), cafe)
        val back = h.vm.state.value.detail!!
        assertEquals(ApDetailStatus.NEARBY, back.status)
        assertEquals(-50, back.ap.rssiDbm)
    }

    @Test
    fun `picking a row that just dropped out of the scan does not open it later`() = runTest(dispatcher) {
        val h = harness()
        val ghost = WifiAccessPoint("10:20:30:40:50:60", "Ghost", -66, 2437)
        // 列表上还显示着它，但最新一份扫描里已经没有了
        h.vm.select(ghost.bssid)
        assertNull(h.vm.state.value.detail)
        h.scans.value = snapshot(router, cafe, ghost)
        assertNull(h.vm.state.value.detail)
        // 之后照常能点开
        h.vm.select(ghost.bssid)
        assertEquals(ghost, h.vm.state.value.detail!!.ap)
    }

    @Test
    fun `wifi turning off keeps the last detail`() = runTest(dispatcher) {
        val h = harness()
        h.vm.select(router.bssid)
        h.scans.value = snapshot(state = WifiScanState.WIFI_OFF)
        assertEquals(ApDetailStatus.GONE, h.vm.state.value.detail!!.status)
        assertNull(h.vm.state.value.advice)
    }

    @Test
    fun `losing the permission closes the detail`() = runTest(dispatcher) {
        val h = harness()
        h.vm.select(router.bssid)
        h.vm.setActive(false)
        assertNull(h.vm.state.value.detail)
        assertFalse(h.vm.state.value.continuous)
        h.vm.setActive(true)
        assertNull(h.vm.state.value.detail)
        assertTrue(h.vm.state.value.accessPoints.isNotEmpty())
    }

    @Test
    fun `advice follows the chart band`() = runTest(dispatcher) {
        val h = harness()
        // 没连接：默认画热点最多的频段（两个频段各一个时取先出现的）
        val first = h.vm.state.value.advice!!
        assertNull(first.current)
        h.vm.selectBand(WifiBand.GHZ_6)
        assertNull(h.vm.state.value.advice)
        h.vm.selectBand(WifiBand.GHZ_2_4)
        assertEquals(3, h.vm.state.value.advice!!.candidates.size)
    }
}
