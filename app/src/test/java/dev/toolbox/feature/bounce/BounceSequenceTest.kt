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
        s.feed(0.0, 0.06)
        assertSame(BounceStep.Continue, s.onImpact(0.6))
        assertArrayEquals(doubleArrayOf(0.0, 0.6), s.times(), 1e-12)
        assertSame(BounceStep.Continue, s.onImpact(1.05))
        assertArrayEquals(doubleArrayOf(0.0, 0.6, 1.05), s.times(), 1e-12)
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
        s.feed(0.0, 0.4)
        assertSame(BounceStep.Continue, s.onImpact(0.4 + 0.45))
        assertArrayEquals(doubleArrayOf(0.4, 0.85), s.times(), 1e-12)
        assertSame(BounceStep.Continue, s.onImpact(0.85 + 0.36))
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
}
