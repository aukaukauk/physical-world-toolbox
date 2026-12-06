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
        autoStop: AutoStop? = null,
    ) = GnssTimeTick.step(ticking, pairedEpoch, timerTick, hasPlan, lastPairedNanos, nowNanos, autoStop)

    @Test
    fun `ticks stop after a minute without a paired locked epoch`() {
        assertEquals(TickStep(TickAction.NONE, null), step(nowNanos = 60 * s))
        assertEquals(TickStep(TickAction.STOP, AutoStop.EXPIRED), step(nowNanos = 60 * s + 1))
        // 还从没对上过：也停
        assertEquals(TickStep(TickAction.STOP, AutoStop.EXPIRED), step(lastPairedNanos = null))
        // 没在放时什么也不做
        assertEquals(TickStep(TickAction.NONE, null), step(ticking = false, nowNanos = 600 * s))
    }

    @Test
    fun `every paired locked epoch retimes but the timer only fills a missing plan`() {
        assertEquals(TickAction.RETIME, step(pairedEpoch = true, lastPairedNanos = 10 * s).action)
        assertEquals(TickAction.RETIME, step(timerTick = true, hasPlan = false).action)
        assertEquals(TickAction.NONE, step(timerTick = true, hasPlan = true).action)
        assertEquals(TickAction.NONE, step(hasPlan = false).action)
    }

    @Test
    fun `locking again clears the expired notice`() {
        assertEquals(TickStep(TickAction.NONE, null), step(ticking = false, pairedEpoch = true, autoStop = AutoStop.EXPIRED))
        // 没有配对过的已对上历元时保留（只来没配对的也一样）
        assertEquals(TickStep(TickAction.NONE, AutoStop.EXPIRED), step(ticking = false, autoStop = AutoStop.EXPIRED))
        // 改走耳机停的不归卫星信号管
        assertEquals(TickStep(TickAction.NONE, AutoStop.EXTERNAL), step(ticking = false, pairedEpoch = true, autoStop = AutoStop.EXTERNAL))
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
