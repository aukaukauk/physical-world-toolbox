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
    fun `stage follows the phase and then the tab`() {
        fun state(phase: HidPhase) = HidUiState(link = HidLinkState(phase), hosts = listOf(HidHost("电脑", "00:11:22:33:44:55")))
        assertEquals(HidStage.IDLE, hidStage(state(HidPhase.IDLE)))
        assertEquals(HidStage.IDLE, hidStage(state(HidPhase.REGISTERING)))
        assertEquals(HidStage.CONNECTING, hidStage(state(HidPhase.CONNECTING)))
        assertEquals(HidStage.FAILED, hidStage(state(HidPhase.FAILED)))
        assertEquals(HidStage.PRESENTER, hidStage(state(HidPhase.CONNECTED)))
        assertEquals(HidStage.TYPING, hidStage(state(HidPhase.CONNECTED).copy(tab = HidTab.TYPING)))
    }

    @Test
    fun `waiting asks for a host only when one can be picked`() {
        val waiting = HidUiState(link = HidLinkState(HidPhase.WAITING_HOST), hosts = listOf(HidHost("电脑", "00:11:22:33:44:55")))
        assertEquals(HidStage.PICK_HOST, hidStage(waiting))
        assertEquals(HidStage.PICK_HOST, hidStage(waiting.copy(discoverable = Discoverable.REFUSED)))
        assertEquals(HidStage.WAIT_NEW_HOST, hidStage(waiting.copy(discoverable = Discoverable.ON)))
        assertEquals(HidStage.WAIT_NEW_HOST, hidStage(waiting.copy(hosts = emptyList())))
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
    fun `hosts card while waiting or connecting`() {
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
