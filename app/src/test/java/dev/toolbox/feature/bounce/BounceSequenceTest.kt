package dev.toolbox.feature.bounce

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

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

    /** 照引擎的顺序喂完 [times]，接着走帧末检查，直到数完。 */
    private fun finishLive(times: DoubleArray): BounceStep.Finished {
        val s = BounceSequence()
        var frameEnd = 0.0
        var i = 0
        while (frameEnd < times.last() + 2 * BounceSequence.MAX_FLIGHT_SECONDS) {
            while (i < times.size && times[i] <= frameEnd + FRAME_SECONDS) {
                val t = times[i++]
                s.onTime(t).finished()?.let { return it }
                s.onImpact(t).finished()?.let { return it }
            }
            frameEnd += FRAME_SECONDS
            s.onTime(frameEnd).finished()?.let { return it }
        }
        throw AssertionError("没有数完")
    }

    private fun BounceStep.finished(): BounceStep.Finished? = when (this) {
        BounceStep.Continue -> null
        is BounceStep.Finished -> this
        BounceStep.Single -> throw AssertionError("只算出一声")
    }

    /** 第一次落地在 [start]、第一段 [first] 秒、恢复系数 [e] 的落地时刻，最后一个是第一段短于下限的（球在地上颤）。 */
    private fun bounce(first: Double, e: Double, start: Double = 1.0): DoubleArray {
        val out = ArrayList<Double>()
        var t = start
        var flight = first
        out += t
        while (flight >= BounceSequence.MIN_FLIGHT_SECONDS) {
            t += flight
            out += t
            flight *= e
        }
        out += t + flight
        return out.toDoubleArray()
    }

    /** 从 [height] 米落下、恢复系数 [e] 的落地时刻（见 [bounce]）。 */
    private fun drop(height: Double, e: Double): DoubleArray = bounce(2 * e * sqrt(2 * height / G), e)

    /** 多了 [extra] 这一声，数出来的和没有它时一样，并且没有它时用上了颤之前的每一次落地。 */
    private fun assertSameAsClean(clean: DoubleArray, extra: Double) {
        val expected = finishLive(clean)
        assertArrayEquals(clean.copyOf(clean.size - 1), expected.times, 1e-12)
        assertFalse(expected.truncated)
        val noisy = (clean + extra).sortedArray()
        val step = finishLive(noisy)
        assertArrayEquals("多一声 $extra", expected.times, step.times, 1e-12)
        assertEquals("多一声 $extra", expected.truncated, step.truncated)
    }

    @Test
    fun `a decreasing sequence finishes once the next bounce is overdue`() {
        val s = BounceSequence()
        s.feed(0.0, 0.6, 1.05, 1.3875, 1.640625)
        val prev = 0.253125
        assertSame(BounceStep.Continue, s.onTime(1.640625 + prev + 0.09))
        val step = s.onTime(1.640625 + prev + 0.11)
        assertTrue(step is BounceStep.Finished)
        step as BounceStep.Finished
        assertArrayEquals(doubleArrayOf(0.0, 0.6, 1.05, 1.3875, 1.640625), step.times, 1e-12)
        assertFalse(step.truncated)
        assertEquals(0, s.size)
    }

    @Test
    fun `three impacts not yet verified wait the longest flight before finishing`() {
        // 三次落地只有一个比值，对不上节奏：前面可能混着杂音，真正的下一次落地可能比「上一段」晚得多
        val s = BounceSequence()
        s.feed(0.0, 0.6, 1.05)
        assertSame(BounceStep.Continue, s.onTime(1.05 + 0.45 + 0.11))
        assertSame(BounceStep.Continue, s.onTime(1.05 + 2.4))
        val step = s.onTime(1.05 + 2.6)
        assertTrue(step is BounceStep.Finished)
        step as BounceStep.Finished
        assertArrayEquals(doubleArrayOf(0.0, 0.6, 1.05), step.times, 1e-12)
        assertFalse(step.truncated)
    }

    @Test
    fun `a sound shortly before the first landing does not change the result`() {
        // 第一段 0.6 s、e = 0.75：杂音离第一次落地多近，都不能让它顶掉第一次落地或者提前数完
        val clean = bounce(first = 0.6, e = 0.75)
        for (before in doubleArrayOf(0.06, 0.1, 0.2, 0.22, 0.25, 0.28, 0.3, 0.4, 0.45, 0.49)) {
            assertSameAsClean(clean, clean[0] - before)
        }
    }

    @Test
    fun `a sound soon after the second landing does not change the result`() {
        // 离第二次落地 0.2 s 多的一声：比值低于下限、离得又不近，但丢掉的不能是第一次落地
        assertSameAsClean(drop(height = 1.0, e = 0.8), drop(height = 1.0, e = 0.8)[1] + 0.21)
        assertSameAsClean(drop(height = 1.5, e = 0.7), drop(height = 1.5, e = 0.7)[1] + 0.22)
        assertSameAsClean(drop(height = 1.0, e = 0.9), drop(height = 1.0, e = 0.9)[1] + 0.22)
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
    fun `two impacts wait the longest flight before finishing`() {
        // 第一声可能是下落途中的响声：真正的第二次落地可以比两倍的「第一段」还晚
        val s = BounceSequence()
        s.feed(0.0, 0.4)
        assertSame(BounceStep.Continue, s.onTime(0.4 + 0.81))
        assertSame(BounceStep.Continue, s.onTime(0.4 + 2.4))
        val step = s.onTime(0.4 + 2.6)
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
    fun `a longer interval after five impacts finishes truncated without it`() {
        val s = BounceSequence()
        s.feed(0.0, 0.6, 1.05, 1.3875, 1.640625)
        val step = s.onImpact(1.640625 + 0.3)
        assertTrue(step is BounceStep.Finished)
        step as BounceStep.Finished
        assertTrue(step.truncated)
        assertArrayEquals(doubleArrayOf(0.0, 0.6, 1.05, 1.3875, 1.640625), step.times, 1e-12)
    }

    @Test
    fun `a longer interval before the rhythm is verified finishes truncated after the longest flight`() {
        val s = BounceSequence()
        s.feed(0.0, 0.6, 1.05, 1.05 + 0.5)
        assertArrayEquals(doubleArrayOf(0.0, 0.6, 1.05), s.times(), 1e-12)
        assertSame(BounceStep.Continue, s.onTime(1.55 + 2.4))
        val step = s.onTime(1.55 + 2.6)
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
        const val G = 9.80665
    }
}
