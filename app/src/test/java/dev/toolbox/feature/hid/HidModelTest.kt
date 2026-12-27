package dev.toolbox.feature.hid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HidModelTest {

    private fun state(phase: HidPhase, proxyReady: Boolean = true, failure: HidFailure? = null) =
        HidUiState(link = HidLinkState(phase = phase, proxyReady = proxyReady, failure = failure))

    @Test
    fun `panel checks unsupported, then permission, then bluetooth`() {
        assertEquals(HidPanel.UNSUPPORTED, hidPanel(state(HidPhase.UNSUPPORTED), permissionReady = false))
        assertEquals(HidPanel.PROMPT, hidPanel(state(HidPhase.BLUETOOTH_OFF), permissionReady = false))
        assertEquals(HidPanel.PROMPT, hidPanel(state(HidPhase.IDLE), permissionReady = false))
        assertEquals(HidPanel.BLUETOOTH_OFF, hidPanel(state(HidPhase.BLUETOOTH_OFF), permissionReady = true))
        listOf(HidPhase.IDLE, HidPhase.REGISTERING, HidPhase.WAITING_HOST, HidPhase.CONNECTING, HidPhase.CONNECTED, HidPhase.FAILED)
            .forEach { assertEquals(it.name, HidPanel.MAIN, hidPanel(state(it), permissionReady = true)) }
    }

    @Test
    fun `stage follows the link`() {
        assertEquals(HidStage.IDLE, hidStage(state(HidPhase.IDLE)))
        assertEquals(HidStage.IDLE, hidStage(state(HidPhase.REGISTERING)))
        assertEquals(HidStage.IDLE, hidStage(state(HidPhase.WAITING_HOST)))
        assertEquals(HidStage.CONNECTING, hidStage(state(HidPhase.CONNECTING)))
        assertEquals(HidStage.CONNECTED, hidStage(state(HidPhase.CONNECTED)))
        assertEquals(HidStage.FAILED, hidStage(state(HidPhase.FAILED)))
        assertEquals(HidStage.CONNECTING, hidStage(state(HidPhase.REGISTERING).copy(pending = HidHost("电脑", "00:11:22:33:44:55"))))
        assertEquals(HidStage.WAIT_NEW_HOST, hidStage(state(HidPhase.WAITING_HOST).copy(discoverable = Discoverable.ON)))
    }

    @Test
    fun `the host list is up until a host is picked or a new one is awaited`() {
        assertTrue(state(HidPhase.REGISTERING).picking)
        assertTrue(state(HidPhase.WAITING_HOST).picking)
        assertTrue(state(HidPhase.WAITING_HOST).copy(discoverable = Discoverable.REFUSED).picking)
        assertFalse(state(HidPhase.WAITING_HOST).copy(discoverable = Discoverable.ON).picking)
        assertFalse(state(HidPhase.REGISTERING).copy(pending = HidHost("电脑", "00:11:22:33:44:55")).picking)
        listOf(HidPhase.IDLE, HidPhase.CONNECTING, HidPhase.CONNECTED, HidPhase.FAILED).forEach { assertFalse(it.name, state(it).picking) }
    }

    @Test
    fun `hint tells timeouts apart from refusals`() {
        assertEquals(HidHint.FAILED_TIMEOUT, hidHint(HidLinkState(HidPhase.FAILED, failure = HidFailure.TIMEOUT)))
        assertEquals(HidHint.FAILED_BUSY, hidHint(HidLinkState(HidPhase.FAILED, failure = HidFailure.REFUSED)))
        assertEquals(HidHint.FAILED_BUSY, hidHint(HidLinkState(HidPhase.FAILED, failure = HidFailure.REVOKED)))
        assertEquals(HidHint.WAITING, hidHint(HidLinkState(HidPhase.WAITING_HOST)))
        assertEquals(HidHint.CONNECTED, hidHint(HidLinkState(HidPhase.CONNECTED)))
        assertEquals(HidHint.IDLE, hidHint(HidLinkState()))
    }

    @Test
    fun `toggle needs proxy and permission to start but can always disconnect`() {
        assertFalse(hidToggleEnabled(state(HidPhase.IDLE, proxyReady = false), permissionReady = true))
        assertFalse(hidToggleEnabled(state(HidPhase.IDLE), permissionReady = false))
        assertTrue(hidToggleEnabled(state(HidPhase.IDLE), permissionReady = true))
        assertTrue(hidToggleEnabled(state(HidPhase.FAILED, failure = HidFailure.REFUSED), permissionReady = true))
        assertTrue(hidToggleEnabled(state(HidPhase.CONNECTED), permissionReady = false))
        assertTrue(hidToggleEnabled(state(HidPhase.REGISTERING), permissionReady = true))
    }

    @Test
    fun `hosts refresh while waiting or connecting`() {
        assertTrue(state(HidPhase.WAITING_HOST).showHosts)
        assertTrue(state(HidPhase.CONNECTING).showHosts)
        assertFalse(state(HidPhase.CONNECTED).showHosts)
        assertFalse(state(HidPhase.IDLE).showHosts)
        val many = HidUiState(hosts = (0 until 20).map { HidHost("H$it", "00:00:00:00:00:%02X".format(it)) })
        assertEquals(MAX_HOST_ROWS, many.shownHosts.size)
    }

    @Test
    fun `typing total counts typeable characters within the limit`() {
        assertEquals(2, HidUiState(typingText = "a中b").typingTotal)
        assertEquals(MAX_TYPING_CHARS, HidUiState(typingText = "x".repeat(800)).typingTotal)
    }

    @Test
    fun `discoverable result code`() {
        assertEquals(Discoverable.REFUSED, discoverableResult(0))
        assertEquals(Discoverable.ON, discoverableResult(DISCOVERABLE_SECONDS))
        assertEquals(Discoverable.ON, discoverableResult(300))
    }

    @Test
    fun `computers come first and headphones last`() {
        assertEquals(listOf(HostKind.COMPUTER, HostKind.PHONE, HostKind.AUDIO, HostKind.WEARABLE), listOf(0x100, 0x200, 0x400, 0x700).map(::hostKind))
        assertEquals(HostKind.OTHER, hostKind(null))
        assertEquals(HostKind.OTHER, hostKind(0x1F00))
        val sorted = sortHosts(listOf(HidHost("A", "1", HostKind.AUDIO), HidHost("B", "2"), HidHost("C", "3", HostKind.COMPUTER)))
        assertEquals(listOf("C", "B", "A"), sorted.map { it.name })
    }

    @Test
    fun `hosts sort by name ignoring case, unnamed last`() {
        val sorted = sortHosts(
            listOf(
                HidHost(null, "00:00:00:00:00:02"),
                HidHost("beta", "00:00:00:00:00:03"),
                HidHost("Alpha", "00:00:00:00:00:04"),
                HidHost(null, "00:00:00:00:00:01"),
                HidHost("alpha", "00:00:00:00:00:00"),
            ),
        )
        assertEquals(
            listOf("00:00:00:00:00:00", "00:00:00:00:00:04", "00:00:00:00:00:03", "00:00:00:00:00:01", "00:00:00:00:00:02"),
            sorted.map { it.address },
        )
    }
}
