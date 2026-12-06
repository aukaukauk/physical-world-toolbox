package dev.toolbox.feature.bounce

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 落地序列：什么时候记下、忽略、截断、结束。 */
class BounceSequenceTest {

    private fun BounceSequence.feed(vararg times: Double) = times.forEach { assertSame(BounceStep.Continue, onImpact(it)) }

    /** 照引擎的顺序喂：每 20 ms 一次帧末检查，每一声之前先用它自己的时刻检查一次。每一步都要还在数。 */
    private fun BounceSequence.feedLive(vararg times: Double) {
        var frameEnd = 0.0
        for (t in times) {
            while (frameEnd + FRAME_SECONDS < t) {
                frameEnd += FRAME_SECONDS
                assertSame("帧末 $frameEnd", BounceStep.Continue, onTime(frameEnd))
            }
            assertSame("$t 之前", BounceStep.Continue, onTime(t))
            assertSame("$t", BounceStep.Continue, onImpact(t))
        }
    }

    @Test
    fun `a decreasing sequence finishes once the next bounce is overdue`() {
        val s = BounceSequence()
        s.feed(0.0, 0.6, 1.05)
        val prev = 0.45
        assertSame(BounceStep.Continue, s.onTime(1.05 + prev + 0.09))
        val step = s.onTime(1.05 + prev + 0.11)
        assertTrue(step is BounceStep.Finished)
        step as BounceStep.Finished
        assertArrayEquals(doubleArrayOf(0.0, 0.6, 1.05), step.times, 1e-12)
        assertFalse(step.truncated)
        assertEquals(0, s.size)
    }

    @Test
    fun `a second trigger right after a landing is ignored`() {
        val s = BounceSequence()
        s.feed(0.0, 0.6)
        assertSame(BounceStep.Continue, s.onImpact(0.6 + 0.06))
        assertEquals(2, s.size)
        assertSame(BounceStep.Continue, s.onImpact(0.6 + 0.45))
        assertEquals(3, s.size)
        assertArrayEquals(doubleArrayOf(0.0, 0.6, 1.05), s.times(), 1e-12)
    }

    @Test
    fun `a second trigger shorter than the shortest flight is ignored instead of ending`() {
        val s = BounceSequence()
        s.feed(0.0, 0.6, 1.05)
        assertSame(BounceStep.Continue, s.onImpact(1.05 + 0.03))
        assertEquals(3, s.size)
        assertSame(BounceStep.Continue, s.onImpact(1.05 + 0.34))
        assertArrayEquals(doubleArrayOf(0.0, 0.6, 1.05, 1.39), s.times(), 1e-12)
    }

    @Test
    fun `a second trigger right after the first landing is dropped instead of the first landing`() {
        val s = BounceSequence()
        s.feedLive(0.0, 0.06, 0.6)
        assertArrayEquals(doubleArrayOf(0.0, 0.6), s.times(), 1e-12)
        s.feedLive(1.05)
        assertArrayEquals(doubleArrayOf(0.0, 0.6, 1.05), s.times(), 1e-12)
    }

    @Test
    fun `a release sound before the first landing is dropped`() {
        // 松手声到第一次落地 0.4 s，第一段 0.64 s（e = 0.8）：比值 1.6，比「上一段 + 0.1 s」来得晚
        val s = BounceSequence()
        s.feedLive(0.0, 0.4, 1.04)
        assertArrayEquals(doubleArrayOf(0.4, 1.04), s.times(), 1e-12)
        s.feedLive(1.552)
        assertArrayEquals(doubleArrayOf(0.4, 1.04, 1.552), s.times(), 1e-12)
    }

    @Test
    fun `a sound long before the first landing is dropped instead of the second landing`() {
        // 杂音比第一次落地早 1.6 s，第一段 0.447 s：比值不到 0.30，但隔了这么久不会是二次触发
        val s = BounceSequence()
        s.feedLive(0.0, 1.6, 2.047)
        assertArrayEquals(doubleArrayOf(1.6, 2.047), s.times(), 1e-12)
        s.feedLive(2.047 + 0.313)
        assertEquals(3, s.size)
    }

    @Test
    fun `a second trigger soon after a long first interval is still ignored`() {
        val s = BounceSequence()
        s.feedLive(0.0, 1.6)
        s.feedLive(1.6 + 0.1)
        assertArrayEquals(doubleArrayOf(0.0, 1.6), s.times(), 1e-12)
    }

    @Test
    fun `two impacts close enough to be one landing wait the longest flight before finishing`() {
        val s = BounceSequence()
        s.feed(0.0, 0.1)
        assertSame(BounceStep.Continue, s.onTime(0.1 + 2.4))
        val step = s.onTime(0.1 + 2.6)
        assertTrue(step is BounceStep.Finished)
        assertArrayEquals(doubleArrayOf(0.0, 0.1), (step as BounceStep.Finished).times, 1e-12)
    }

    @Test
    fun `two impacts wait twice the first interval before finishing`() {
        val s = BounceSequence()
        s.feed(0.0, 0.4)
        assertSame(BounceStep.Continue, s.onTime(0.4 + 0.79))
        val step = s.onTime(0.4 + 0.81)
        assertTrue(step is BounceStep.Finished)
        step as BounceStep.Finished
        assertArrayEquals(doubleArrayOf(0.0, 0.4), step.times, 1e-12)
        assertFalse(step.truncated)
    }

    @Test
    fun `a lone impact followed much later starts over from the new one`() {
        val s = BounceSequence()
        s.feed(0.0)
        assertSame(BounceStep.Continue, s.onImpact(3.0))
        assertArrayEquals(doubleArrayOf(3.0), s.times(), 1e-12)
    }

    @Test
    fun `two impacts followed much later start over from the new one`() {
        val s = BounceSequence()
        s.feed(0.0, 0.4)
        assertSame(BounceStep.Continue, s.onImpact(3.0))
        assertArrayEquals(doubleArrayOf(3.0), s.times(), 1e-12)
    }

    @Test
    fun `a longer interval after three impacts finishes truncated without it`() {
        val s = BounceSequence()
        s.feed(0.0, 0.6, 1.05)
        val step = s.onImpact(1.05 + 0.5)
        assertTrue(step is BounceStep.Finished)
        step as BounceStep.Finished
        assertTrue(step.truncated)
        assertArrayEquals(doubleArrayOf(0.0, 0.6, 1.05), step.times, 1e-12)
    }

    @Test
    fun `a longer interval after two impacts drops the first and goes on`() {
        val s = BounceSequence()
        s.feedLive(0.0, 0.4, 0.4 + 0.45)
        assertArrayEquals(doubleArrayOf(0.4, 0.85), s.times(), 1e-12)
        s.feedLive(0.85 + 0.36)
        assertEquals(3, s.size)
    }

    @Test
    fun `a lone impact expires as single after the longest flight`() {
        val s = BounceSequence()
        s.feed(1.0)
        assertSame(BounceStep.Continue, s.onTime(1.0 + 2.4))
        assertSame(BounceStep.Single, s.onTime(1.0 + 2.6))
        assertEquals(0, s.size)
    }

    @Test
    fun `a second impact closer than the shortest flight is ignored`() {
        val s = BounceSequence()
        s.feed(0.0, 0.03)
        assertEquals(1, s.size)
    }

    @Test
    fun `an interval shorter than the shortest flight finishes without it`() {
        val s = BounceSequence()
        s.feed(0.0, 0.1, 0.18)
        val step = s.onImpact(0.18 + 0.045)
        assertTrue(step is BounceStep.Finished)
        step as BounceStep.Finished
        assertFalse(step.truncated)
        assertArrayEquals(doubleArrayOf(0.0, 0.1, 0.18), step.times, 1e-12)
    }

    @Test
    fun `the fortieth impact finishes`() {
        val s = BounceSequence()
        var t = 0.0
        var flight = 1.0
        for (i in 1 until BounceSequence.MAX_IMPACTS) {
            assertSame("第 $i 次", BounceStep.Continue, s.onImpact(t))
            t += flight
            flight *= 0.95
        }
        val step = s.onImpact(t)
        assertTrue(step is BounceStep.Finished)
        assertEquals(BounceSequence.MAX_IMPACTS, (step as BounceStep.Finished).times.size)
    }

    @Test
    fun `nothing recorded never finishes`() {
        val s = BounceSequence()
        assertSame(BounceStep.Continue, s.onTime(100.0))
    }

    private companion object {
        const val FRAME_SECONDS = 0.02
    }
}
