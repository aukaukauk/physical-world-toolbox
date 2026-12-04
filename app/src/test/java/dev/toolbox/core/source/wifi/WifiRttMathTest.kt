package dev.toolbox.core.source.wifi

import android.net.wifi.rtt.RangingResult
import android.net.wifi.rtt.RangingResultCallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiRttMathTest {

    private fun ap(bssid: String, rssi: Int, mc: Boolean = true, az: Boolean = false) =
        WifiAccessPoint(bssid, "n", rssi, 5180, rtt = mc, rtt80211az = az)

    @Test
    fun `system constants match the copies`() {
        assertEquals(RangingResult.STATUS_SUCCESS, WifiRttMath.STATUS_SUCCESS)
        assertEquals(
            RangingResult.STATUS_RESPONDER_DOES_NOT_SUPPORT_IEEE80211MC,
            WifiRttMath.STATUS_RESPONDER_DOES_NOT_SUPPORT_IEEE80211MC,
        )
        assertEquals(RangingResultCallback.STATUS_CODE_FAIL_RTT_NOT_AVAILABLE, WifiRttMath.STATUS_CODE_FAIL_RTT_NOT_AVAILABLE)
    }

    @Test
    fun `result and failure codes map to statuses`() {
        assertEquals(RttResultStatus.SUCCESS, WifiRttMath.resultStatusOf(RangingResult.STATUS_SUCCESS))
        assertEquals(RttResultStatus.FAIL, WifiRttMath.resultStatusOf(RangingResult.STATUS_FAIL))
        assertEquals(
            RttResultStatus.NOT_SUPPORTED_BY_AP,
            WifiRttMath.resultStatusOf(RangingResult.STATUS_RESPONDER_DOES_NOT_SUPPORT_IEEE80211MC),
        )
        assertEquals(RttResultStatus.FAIL, WifiRttMath.resultStatusOf(99))
        assertEquals(RttFailure.UNSPECIFIED, WifiRttMath.failureOf(RangingResultCallback.STATUS_CODE_FAIL))
        assertEquals(RttFailure.NOT_AVAILABLE, WifiRttMath.failureOf(RangingResultCallback.STATUS_CODE_FAIL_RTT_NOT_AVAILABLE))
    }

    @Test
    fun `rounds start about a period apart but never back to back`() {
        assertEquals(1_000L, WifiRttMath.delayBeforeNext(0L))
        assertEquals(940L, WifiRttMath.delayBeforeNext(60L))
        assertEquals(WifiRttMath.MIN_GAP_MILLIS, WifiRttMath.delayBeforeNext(950L))
        assertEquals(WifiRttMath.MIN_GAP_MILLIS, WifiRttMath.delayBeforeNext(4_000L))
        assertEquals(1_000L, WifiRttMath.delayBeforeNext(-5L))
    }

    @Test
    fun `targets put the focus first then strongest and respect max peers`() {
        val aps = listOf(ap("a", -70), ap("b", -50), ap("c", -60, mc = false), ap("d", -80), ap("e", -55, mc = false, az = true))
        assertEquals(listOf("d", "b", "e", "a"), WifiRttMath.targets(aps, focus = "d", maxPeers = 10))
        assertEquals(listOf("b", "e"), WifiRttMath.targets(aps, focus = null, maxPeers = 2))
        // 选中的不支持测距：不会被塞进去
        assertEquals(listOf("b"), WifiRttMath.targets(aps, focus = "c", maxPeers = 1))
        assertTrue(WifiRttMath.targets(aps, focus = null, maxPeers = 0).isEmpty())
    }

    @Test
    fun `rangeable covers mc and az only`() {
        assertTrue(ap("a", -50).rangeable)
        assertTrue(ap("a", -50, mc = false, az = true).rangeable)
        assertFalse(ap("a", -50, mc = false).rangeable)
    }
}
