package dev.toolbox.feature.hid

import dev.toolbox.ui.haptics.HapticKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HidSessionTest {

    private val host = "4C:11:AE:02:3A:9F"
    private val other = "D8:3B:BF:6E:11:C0"

    private fun reduce(state: HidLinkState, vararg events: HidEvent): HidLinkState =
        events.fold(state) { s, e -> HidSession.reduce(s, e) }

    private val ready = HidLinkState(proxyReady = true)
    private val waiting = reduce(ready, HidEvent.RegisterSent(true), HidEvent.AppStatus(true))
    private val connected = reduce(waiting, HidEvent.Host("Laptop", host, HostState.CONNECTED))

    @Test
    fun `proxy ready enables start`() {
        assertFalse(HidLinkState().canStart)
        val s = reduce(HidLinkState(), HidEvent.ProxyReady)
        assertTrue(s.proxyReady)
        assertTrue(s.canStart)
        assertEquals(HidPhase.IDLE, s.phase)
    }

    @Test
    fun `proxy unavailable is terminal`() {
        val s = reduce(ready, HidEvent.ProxyUnavailable)
        assertEquals(HidPhase.UNSUPPORTED, s.phase)
        listOf(
            HidEvent.ProxyReady, HidEvent.Bluetooth(true), HidEvent.Bluetooth(false), HidEvent.RegisterSent(true),
            HidEvent.AppStatus(true), HidEvent.Host("x", host, HostState.CONNECTED), HidEvent.Connect("x", host),
            HidEvent.Timeout, HidEvent.Stop, HidEvent.ProxyLost,
        ).forEach { assertEquals(s, HidSession.reduce(s, it)) }
    }

    @Test
    fun `bluetooth off and back on`() {
        val off = reduce(connected, HidEvent.Bluetooth(false))
        assertEquals(HidPhase.BLUETOOTH_OFF, off.phase)
        assertNull(off.hostAddress)
        // 关着时点停止不变
        assertEquals(off, reduce(off, HidEvent.Stop))
        assertEquals(HidPhase.IDLE, reduce(off, HidEvent.Bluetooth(true)).phase)
        // 本来就开着的再报一次开着不变
        assertEquals(waiting, reduce(waiting, HidEvent.Bluetooth(true)))
    }

    @Test
    fun `register accepted then app status registered waits for a host`() {
        val registering = reduce(ready, HidEvent.RegisterSent(true))
        assertEquals(HidPhase.REGISTERING, registering.phase)
        assertTrue(registering.registered)
        assertEquals(HidPhase.WAITING_HOST, waiting.phase)
    }

    @Test
    fun `register refused fails`() {
        val s = reduce(ready, HidEvent.RegisterSent(false))
        assertEquals(HidPhase.FAILED, s.phase)
        assertEquals(HidFailure.REFUSED, s.failure)
        assertTrue(s.canStart)
        // 从失败可以重来，原因清掉
        val again = reduce(s, HidEvent.RegisterSent(true))
        assertEquals(HidPhase.REGISTERING, again.phase)
        assertNull(again.failure)
    }

    @Test
    fun `register without proxy is ignored`() {
        assertEquals(HidLinkState(), reduce(HidLinkState(), HidEvent.RegisterSent(true)))
    }

    @Test
    fun `app status false while registering is refused`() {
        val s = reduce(ready, HidEvent.RegisterSent(true), HidEvent.AppStatus(false))
        assertEquals(HidPhase.FAILED, s.phase)
        assertEquals(HidFailure.REFUSED, s.failure)
    }

    @Test
    fun `app status false after registering is revoked`() {
        listOf(waiting, connected, reduce(waiting, HidEvent.Connect("Laptop", host))).forEach {
            val s = reduce(it, HidEvent.AppStatus(false))
            assertEquals(HidPhase.FAILED, s.phase)
            assertEquals(HidFailure.REVOKED, s.failure)
            assertNull(s.hostAddress)
        }
    }

    @Test
    fun `app status false when not registered is ignored`() {
        assertEquals(ready, reduce(ready, HidEvent.AppStatus(false)))
    }

    @Test
    fun `proxy lost while registered fails, otherwise only clears readiness`() {
        val s = reduce(connected, HidEvent.ProxyLost)
        assertEquals(HidPhase.FAILED, s.phase)
        assertEquals(HidFailure.REVOKED, s.failure)
        assertFalse(s.proxyReady)
        val idle = reduce(ready, HidEvent.ProxyLost)
        assertEquals(HidPhase.IDLE, idle.phase)
        assertFalse(idle.proxyReady)
    }

    @Test
    fun `host states drive connecting connected and waiting`() {
        val connecting = reduce(waiting, HidEvent.Host(null, host, HostState.CONNECTING))
        assertEquals(HidPhase.CONNECTING, connecting.phase)
        assertEquals(HidPhase.CONNECTED, connected.phase)
        assertEquals("Laptop", connected.hostName)
        assertEquals(host, connected.hostAddress)
        val dropped = reduce(connected, HidEvent.Host("Laptop", host, HostState.DISCONNECTED))
        assertEquals(HidPhase.WAITING_HOST, dropped.phase)
        assertNull(dropped.hostAddress)
        // 正在断开不算断开
        assertEquals(connected, reduce(connected, HidEvent.Host("Laptop", host, HostState.DISCONNECTING)))
    }

    @Test
    fun `another host disconnecting does not drop the current one`() {
        assertEquals(connected, reduce(connected, HidEvent.Host("Tablet", other, HostState.DISCONNECTED)))
        assertEquals(connected, reduce(connected, HidEvent.Host("Tablet", other, HostState.CONNECTING)))
    }

    @Test
    fun `host events before registration are ignored`() {
        assertEquals(ready, reduce(ready, HidEvent.Host("Laptop", host, HostState.CONNECTED)))
        val registering = reduce(ready, HidEvent.RegisterSent(true))
        assertEquals(registering, reduce(registering, HidEvent.Host("Laptop", host, HostState.CONNECTED)))
    }

    @Test
    fun `tapping a host only works while waiting`() {
        val s = reduce(waiting, HidEvent.Connect("Laptop", host))
        assertEquals(HidPhase.CONNECTING, s.phase)
        assertEquals("Laptop", s.hostName)
        assertEquals(connected, reduce(connected, HidEvent.Connect("Tablet", other)))
        assertEquals(ready, reduce(ready, HidEvent.Connect("Tablet", other)))
    }

    @Test
    fun `connected keeps the name from the connect request`() {
        val s = reduce(waiting, HidEvent.Connect("Laptop", host), HidEvent.Host(null, host, HostState.CONNECTED))
        assertEquals("Laptop", s.hostName)
    }

    @Test
    fun `timeout only fails while registering`() {
        val s = reduce(ready, HidEvent.RegisterSent(true), HidEvent.Timeout)
        assertEquals(HidPhase.FAILED, s.phase)
        assertEquals(HidFailure.TIMEOUT, s.failure)
        assertEquals(waiting, reduce(waiting, HidEvent.Timeout))
    }

    @Test
    fun `stop returns to idle and clears failure`() {
        listOf(waiting, connected, reduce(ready, HidEvent.RegisterSent(false))).forEach {
            val s = reduce(it, HidEvent.Stop)
            assertEquals(HidPhase.IDLE, s.phase)
            assertNull(s.failure)
            assertNull(s.hostAddress)
            assertTrue(s.proxyReady)
        }
    }

    @Test
    fun `haptic only when entering connected or failed`() {
        assertEquals(HapticKind.CONFIRM, HidSession.outcomeHaptic(HidPhase.CONNECTING, HidPhase.CONNECTED))
        assertEquals(HapticKind.CONFIRM, HidSession.outcomeHaptic(HidPhase.WAITING_HOST, HidPhase.CONNECTED))
        assertEquals(HapticKind.REJECT, HidSession.outcomeHaptic(HidPhase.REGISTERING, HidPhase.FAILED))
        assertNull(HidSession.outcomeHaptic(HidPhase.CONNECTED, HidPhase.CONNECTED))
        assertNull(HidSession.outcomeHaptic(HidPhase.FAILED, HidPhase.FAILED))
        HidPhase.entries.filter { it != HidPhase.CONNECTED && it != HidPhase.FAILED }.forEach { to ->
            HidPhase.entries.forEach { from -> assertNull("$from → $to", HidSession.outcomeHaptic(from, to)) }
        }
    }
}
