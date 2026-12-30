package dev.toolbox.feature.gnsstime

import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GnssTimeTickTest {

    private val s = 1_000_000_000L

    private fun step(
        ticking: Boolean = true,
        pairedEpoch: Boolean = false,
        timerTick: Boolean = false,
        hasPlan: Boolean = true,
        lastPairedNanos: Long? = 0L,
        nowNanos: Long = 10 * s,
    ) = GnssTimeTick.step(ticking, pairedEpoch, timerTick, hasPlan, lastPairedNanos, nowNanos)

    @Test
    fun `ticks stop after a minute without a paired locked epoch`() {
        assertEquals(TickAction.NONE, step(nowNanos = 60 * s))
        assertEquals(TickAction.STOP, step(nowNanos = 60 * s + 1))
        // 还从没对上过：也停
        assertEquals(TickAction.STOP, step(lastPairedNanos = null))
        // 没在放时什么也不做
        assertEquals(TickAction.NONE, step(ticking = false, nowNanos = 600 * s))
        assertEquals(TickAction.NONE, step(ticking = false, pairedEpoch = true))
    }

    @Test
    fun `every paired locked epoch retimes but the timer only fills a missing plan`() {
        assertEquals(TickAction.RETIME, step(pairedEpoch = true, lastPairedNanos = 10 * s))
        assertEquals(TickAction.RETIME, step(timerTick = true, hasPlan = false))
        assertEquals(TickAction.NONE, step(timerTick = true, hasPlan = true))
        assertEquals(TickAction.NONE, step(hasPlan = false))
    }

    @Test
    fun `switching to headphones or bluetooth while ticking stops`() {
        assertTrue(GnssTimeTick.stopForRoute(AudioOutputState.Playing(OutputRoute.WIRED)))
        assertTrue(GnssTimeTick.stopForRoute(AudioOutputState.Playing(OutputRoute.BLUETOOTH)))
        assertFalse(GnssTimeTick.stopForRoute(AudioOutputState.Playing(OutputRoute.SPEAKER)))
        assertFalse(GnssTimeTick.stopForRoute(AudioOutputState.Starting))
        assertFalse(GnssTimeTick.stopForRoute(AudioOutputState.Idle(StopReason.REQUESTED)))
    }
}
