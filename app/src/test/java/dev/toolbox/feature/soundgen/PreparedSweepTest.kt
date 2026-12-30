package dev.toolbox.feature.soundgen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PreparedSweepTest {
    @Test fun theReaderKeepsAnImmutableSnapshotAcrossRestartAndReconfiguration() {
        val rate = 48_000
        val buffer = FloatArray(240)
        val gen = SweepGenerator(rate)
        assertNull(gen.plan)
        gen.render(buffer, 240, 0L)
        val first = gen.plan!!
        gen.sweep = gen.sweep.copy()
        gen.render(buffer, 240, 240L)
        assertSame(first, gen.plan)
        gen.restart()
        assertNull(gen.plan)
        gen.render(buffer, 240, 480L)
        val after = gen.plan!!
        assertNotSame(first, after)
        gen.sweep = SweepSettings(SweepMode.LINEAR, 6)
        assertSame(after, gen.plan)
        gen.render(buffer, 240, 720L)
        val linear = gen.plan!!
        assertEquals(0L, first.startFrame)
        assertEquals(480L, after.startFrame)
        assertEquals(SweepMode.LOG, after.mode)
        assertEquals(720L, linear.startFrame)
        assertEquals(SweepMode.LINEAR, linear.mode)
        assertEquals(rate * 6L, linear.durationFrames)
    }
}
