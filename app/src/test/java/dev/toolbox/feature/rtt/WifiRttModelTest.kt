package dev.toolbox.feature.rtt

import dev.toolbox.core.source.wifi.RttFailure
import dev.toolbox.core.source.wifi.RttResult
import dev.toolbox.core.source.wifi.RttResultStatus
import dev.toolbox.core.source.wifi.RttRound
import dev.toolbox.core.source.wifi.WifiAccessPoint
import dev.toolbox.core.source.wifi.WifiScanSnapshot
import dev.toolbox.core.source.wifi.WifiScanState
import dev.toolbox.core.source.wifi.WifiScanStatus
import dev.toolbox.ui.components.TimeSeriesBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiRttModelTest {

    private fun ok(bssid: String, mm: Int, sd: Int = 500) = RttResult(bssid, RttResultStatus.SUCCESS, mm, sd, -55, 8, 7)

    private fun round(t: Long, vararg results: RttResult, failure: RttFailure? = null) =
        RttRound(t, 50, results.toList(), failure)

    private fun ap(bssid: String, rssi: Int, rtt: Boolean = true, ssid: String? = "n") =
        WifiAccessPoint(bssid, ssid, rssi, 5180, rtt = rtt)

    private fun scan(aps: List<WifiAccessPoint>, state: WifiScanState = WifiScanState.READY) =
        WifiScanSnapshot(state, aps, 1_000_000_000L, WifiScanStatus(nextRequestMillis = 31_000L, throttleEnabled = true), 2_000_000_000L)

    @Test
    fun advancingScansAgeTheMedianAndChartWithoutAnotherResult() {
        val aps = listOf(ap("a", -49))
        val session = RttSession() + round(0, ok("a", 2500)) + round(1000, ok("a", 3000))
        fun focusAt(ms: Long, running: Boolean = true, stop: Long = 0L): RttFocus {
            val tick = scan(aps).copy(timestampNanos = ms * 1_000_000)
            return buildRttState(true, true, tick, true, running, null, session, 10, stop).focus!!
        }
        assertEquals(3.0, focusAt(11_000L).medianM!!, 0.0)
        val old = focusAt(11_001L)
        assertNull(old.medianM)
        assertEquals(2, old.history.size)
        val buffer = TimeSeriesBuffer(128)
        buffer.setRttHistory(old.history, old.endMillis)
        assertEquals(3, buffer.size)
        assertEquals(11_001L, buffer.latestTime)
        assertTrue(buffer.valueAt(0, 2).isNaN())
        assertEquals(3f, buffer.valueAt(0, 1), 0f)
        assertEquals(1, focusAt(61_000L).history.size)
        assertTrue(focusAt(61_001L).history.isEmpty())
        assertEquals(2.75, focusAt(80_000L, false, 2_000L).medianM!!, 0.0)
        assertNull(focusAt(80_000L, false, 76_000L).medianM)
    }

    @Test
    fun waitingTargetsMatchTheActualRequestEvenWhenFocusRanksLast() {
        val peers = List(16) { ap("ap$it", -30 - it, rtt = it % 3 != 0) }
        for (focus in listOf("ap13", "ap1", "ap3", null)) {
            for (limit in listOf(0, 1, 4, 20)) {
                val sent = dev.toolbox.core.source.wifi.WifiRttMath.targets(peers, focusOf(peers, focus), limit)
                val ui = buildRttState(true, true, scan(peers), true, true, focus, RttSession(), limit)
                assertEquals(sent.toSet(), ui.rows.filter { it.ranging == RowRanging.WAITING }.map { it.bssid }.toSet())
            }
        }
    }

    @Test
    fun `median handles odd even and empty`() {
        assertNull(median(emptyList()))
        assertEquals(2.0, median(listOf(3.0, 1.0, 2.0))!!, 1e-9)
        assertEquals(2.5, median(listOf(4.0, 1.0, 2.0, 3.0))!!, 1e-9)
    }

    @Test
    fun `stable distance is the median of the last nine within ten seconds`() {
        var s = RttSession()
        // 12 次：前 3 次是离群值 100 m，应该被「最近 9 次」挤掉
        for (i in 0 until 12) s += round(i * 500L, ok("a", if (i < 3) 100_000 else 4_000 + i * 10))
        val now = checkNotNull(s.lastRoundMillis)
        val (m, n) = stableDistance(s.tracks["a"], now)!!
        assertEquals(MEDIAN_COUNT, n)
        assertEquals(4.07, m, 1e-9)
        // 10 秒以后没有新结果：没有稳定读数
        assertNull(stableDistance(s.tracks["a"], now + MEDIAN_WINDOW_MILLIS + 1))
    }

    @Test
    fun `failed results count rounds but not samples and keep the last good counts`() {
        var s = RttSession()
        s += round(1_000L, ok("a", 3_000))
        s += round(2_000L, RttResult("a", RttResultStatus.FAIL))
        val t = s.tracks.getValue("a")
        assertEquals(2, t.rounds)
        assertEquals(1, t.okRounds)
        assertEquals(1, t.samples.size)
        assertEquals(RttResultStatus.FAIL, t.lastStatus)
        assertEquals(7, t.lastSuccessful)
        assertEquals(8, t.lastAttempted)
        assertEquals(0.5, t.latest!!.stdDevM!!, 1e-9)
    }

    @Test
    fun `negative distances are kept as reported`() {
        val s = RttSession() + round(1_000L, ok("a", -300))
        assertEquals(-0.3, s.tracks.getValue("a").latest!!.distanceM, 1e-9)
    }

    @Test
    fun `history keeps only the last minute`() {
        var s = RttSession()
        for (i in 0..70) s += round(i * 1_000L, ok("a", 2_000))
        val samples = s.tracks.getValue("a").samples
        assertTrue(samples.first().timeMillis >= 70_000L - HISTORY_WINDOW_MILLIS)
        assertEquals(70_000L, samples.last().timeMillis)
    }

    @Test
    fun `whole round failures are remembered without touching tracks`() {
        var s = RttSession() + round(1_000L, ok("a", 2_000))
        s += round(2_000L, failure = RttFailure.NOT_AVAILABLE)
        assertEquals(RttFailure.NOT_AVAILABLE, s.lastFailure)
        assertEquals(1, s.tracks.getValue("a").rounds)
        s += round(3_000L, ok("a", 2_000))
        assertNull(s.lastFailure)
    }

    @Test
    fun `block picks the first reason in priority order`() {
        assertEquals(RttBlock.UNSUPPORTED, rttBlock(false, false, null, null))
        assertEquals(RttBlock.NO_PERMISSION, rttBlock(true, false, WifiScanState.READY, true))
        assertEquals(RttBlock.NO_PERMISSION, rttBlock(true, true, WifiScanState.NO_PERMISSION, true))
        assertEquals(RttBlock.WIFI_OFF, rttBlock(true, true, WifiScanState.WIFI_OFF, false))
        assertEquals(RttBlock.LOCATION_OFF, rttBlock(true, true, WifiScanState.LOCATION_OFF, false))
        assertEquals(RttBlock.UNAVAILABLE, rttBlock(true, true, WifiScanState.READY, false))
        assertEquals(RttBlock.UNAVAILABLE, rttBlock(true, true, null, false))
        assertNull(rttBlock(true, true, null, true))
        assertNull(rttBlock(true, true, WifiScanState.READY, null))
        assertEquals(RttBlock.NONE, rttBlock(true, true, WifiScanState.READY, true))
    }

    @Test
    fun `focus keeps the user's choice while it is in range`() {
        val aps = listOf(ap("a", -70), ap("b", -50), ap("c", -40, rtt = false))
        assertEquals("b", focusOf(aps, null))
        assertEquals("a", focusOf(aps, "a"))
        assertEquals("b", focusOf(aps, "gone"))
        assertEquals("b", focusOf(aps, "c"))
        assertNull(focusOf(listOf(ap("c", -40, rtt = false)), null))
    }

    @Test
    fun `list puts supported first and caps the unsupported`() {
        val unsupported = (0 until 9).map { ap("u$it", -40 - it, rtt = false) }
        val aps = unsupported + listOf(ap("a", -80), ap("b", -60))
        val state = buildRttState(true, true, scan(aps), true, false, null, RttSession(), 10)
        assertEquals(listOf("b", "a"), state.rows.take(2).map { it.bssid })
        assertEquals(2 + UNSUPPORTED_SHOWN, state.rows.size)
        assertEquals(9 - UNSUPPORTED_SHOWN, state.hiddenUnsupported)
        assertEquals(2, state.supportedCount)
        assertTrue(state.rows.first().focused)
        assertEquals(RowRanging.IDLE, state.rows.first().ranging)
        assertTrue(state.canToggle)
        assertEquals(1L, state.resultAgeSeconds)
        assertEquals(29L, state.nextScanSeconds)
    }

    @Test
    fun `rows show ranging progress and the focus carries the readings`() {
        val aps = listOf(ap("a", -50), ap("b", -60), ap("c", -70))
        var s = RttSession()
        s += round(1_000L, ok("a", 4_800), RttResult("b", RttResultStatus.FAIL), RttResult("c", RttResultStatus.NOT_IN_SCAN))
        s += round(2_000L, ok("a", 5_000), RttResult("b", RttResultStatus.FAIL), RttResult("c", RttResultStatus.NOT_IN_SCAN))
        val state = buildRttState(true, true, scan(aps + ap("d", -80)), true, true, null, s, 10)
        val byId = state.rows.associateBy { it.bssid }
        assertEquals(RowRanging.OK, byId.getValue("a").ranging)
        assertEquals(4.9, byId.getValue("a").distanceM!!, 1e-9)
        assertEquals(RowRanging.FAILED, byId.getValue("b").ranging)
        assertEquals(RowRanging.GONE, byId.getValue("c").ranging)
        assertEquals(RowRanging.WAITING, byId.getValue("d").ranging)
        val focus = state.focus!!
        assertEquals("a", focus.bssid)
        assertEquals(4.9, focus.medianM!!, 1e-9)
        assertEquals(2, focus.medianCount)
        assertEquals(5.0, focus.latestM!!, 1e-9)
        assertEquals(2, focus.history.size)
        assertEquals(2, focus.okRounds)
    }

    @Test
    fun `cannot start without a supported access point or while blocked`() {
        assertFalse(buildRttState(true, true, scan(listOf(ap("x", -50, rtt = false))), true, false, null, RttSession(), 10).canToggle)
        assertFalse(buildRttState(true, true, scan(listOf(ap("a", -50))), false, false, null, RttSession(), 10).canToggle)
        // 正在测的时候总能停
        assertTrue(buildRttState(true, true, scan(emptyList()), false, true, null, RttSession(), 10).canToggle)
        val off = buildRttState(true, true, scan(emptyList(), WifiScanState.WIFI_OFF), false, false, null, RttSession(), 10)
        assertEquals(RttBlock.WIFI_OFF, off.block)
        assertFalse(off.canRescan)
    }

    @Test
    fun `meters use a real minus and never show minus zero`() {
        assertEquals("4.8", formatMeters(4.8))
        assertEquals("4.80", formatMeters(4.8, decimals = 2))
        assertEquals("−0.3", formatMeters(-0.3))
        assertEquals("0.0", formatMeters(-0.01))
        assertEquals("12.36", formatMeters(12.356, decimals = 2))
        assertNull(formatMeters(null))
        assertNull(formatMeters(Double.NaN))
        assertEquals("−58", signed(-58))
    }
}
