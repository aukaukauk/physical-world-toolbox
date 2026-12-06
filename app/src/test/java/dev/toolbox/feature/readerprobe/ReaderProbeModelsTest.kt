package dev.toolbox.feature.readerprobe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderProbeModelsTest {
    private var asked = 0
    private fun observe(answer: Boolean): () -> Boolean = {
        asked++
        answer
    }

    @Test fun `support is checked in order and the chip is asked last`() {
        assertEquals(ProbeSupport.TOO_OLD, probeSupport(34, hasNfc = false, hasHce = false, nfcOn = false, observe(false)))
        assertEquals(ProbeSupport.NO_NFC, probeSupport(35, hasNfc = false, hasHce = false, nfcOn = false, observe(false)))
        assertEquals(ProbeSupport.NO_HCE, probeSupport(35, hasNfc = true, hasHce = false, nfcOn = true, observe(true)))
        assertEquals(ProbeSupport.DISABLED, probeSupport(36, hasNfc = true, hasHce = true, nfcOn = false, observe(true)))
        // 前面不满足时不去问芯片
        assertEquals(0, asked)
        assertEquals(ProbeSupport.NO_OBSERVE, probeSupport(35, hasNfc = true, hasHce = true, nfcOn = true, observe(false)))
        assertEquals(ProbeSupport.READY, probeSupport(37, hasNfc = true, hasHce = true, nfcOn = true, observe(true)))
        assertEquals(2, asked)
    }

    @Test fun `an old system wins even when everything else is missing`() {
        assertEquals(ProbeSupport.TOO_OLD, probeSupport(29, hasNfc = true, hasHce = true, nfcOn = true, observe(true)))
        assertEquals(0, asked)
    }

    @Test fun `android version names for old systems`() {
        assertEquals("10", androidVersionName(29))
        assertEquals("11", androidVersionName(30))
        assertEquals("12", androidVersionName(31))
        assertEquals("12L", androidVersionName(32))
        assertEquals("13", androidVersionName(33))
        assertEquals("14", androidVersionName(34))
    }

    @Test fun `millis keep one decimal below 10`() {
        assertEquals("152", formatMillis(152_000))
        assertEquals("152", formatMillis(151_600))
        assertEquals("9.5", formatMillis(9_500))
        assertEquals("0.8", formatMillis(760))
        assertEquals("10", formatMillis(10_000))
    }

    @Test fun `rates keep one decimal below 10`() {
        assertEquals("6.7", formatRate(20 / 3.0))
        assertEquals("27", formatRate(26.7))
        assertEquals("0.0", formatRate(0.0))
    }

    @Test fun `types, order and system code`() {
        assertEquals("A\u2009·\u2009B\u2009·\u2009F", formatTypes(listOf('A', 'B', 'F')))
        assertEquals("A → B → U", formatOrder(listOf('A', 'B', 'U')))
        assertEquals("FFFF", formatSystemCode(0xFFFF))
        assertEquals("0003", formatSystemCode(3))
        assertEquals("A", frameTypeLetter('A'))
        assertEquals(null, frameTypeLetter('O'))
        assertEquals(null, frameTypeLetter('X'))
    }

    @Test fun `status follows phase, listening and quiet`() {
        assertEquals(ProbeStatus.IDLE, ReaderProbeUiState().status)
        assertEquals(ProbeStatus.STOPPED, ReaderProbeUiState(summary = ProbeSummary(total = 3)).status)
        assertEquals(ProbeStatus.ENTERING, ReaderProbeUiState(listening = true, phase = ProbePhase.ENTERING).status)
        assertEquals(ProbeStatus.LISTENING, ReaderProbeUiState(listening = true, phase = ProbePhase.LISTENING).status)
        assertEquals(
            ProbeStatus.NO_READER,
            ReaderProbeUiState(listening = true, phase = ProbePhase.LISTENING, summary = ProbeSummary(total = 3, quiet = true)).status,
        )
        assertEquals(ProbeStatus.FAILED, ReaderProbeUiState(phase = ProbePhase.FAILED).status)
    }

    @Test fun `active only once observe mode is really on`() {
        assertFalse(ReaderProbeUiState(listening = true, phase = ProbePhase.ENTERING).active)
        assertTrue(ReaderProbeUiState(listening = true, phase = ProbePhase.LISTENING).active)
        assertFalse(ReaderProbeUiState(phase = ProbePhase.FAILED).active)
        assertTrue(ReaderProbeUiState(phase = ProbePhase.FAILED).failed)
    }
}
