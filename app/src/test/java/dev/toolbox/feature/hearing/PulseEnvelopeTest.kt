package dev.toolbox.feature.hearing

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

class PulseEnvelopeTest {

    private val rate = 48_000

    private fun run(envelope: PulseEnvelope, frames: Int): FloatArray = FloatArray(frames) { envelope.next() }

    @Test
    fun `values stay within 0 to 1 and never jump`() {
        val e = run(PulseEnvelope(rate), 3 * rate)
        val maxStep = (PI / 2) / (0.05 * rate) * 1.01
        for (i in e.indices) {
            assertTrue("第 $i 帧 ${e[i]}", e[i] in 0f..1f)
            if (i > 0) assertTrue("第 $i 帧跳了 ${abs(e[i] - e[i - 1])}", abs(e[i] - e[i - 1]) <= maxStep)
        }
    }

    @Test
    fun `one period sounds for 0_65 s and sits at the top for 0_55 s`() {
        val e = run(PulseEnvelope(rate), rate)
        val nonZero = e.count { it > 0f }
        val top = e.count { it >= 0.9999f }
        assertEquals(31_200.0, nonZero.toDouble(), 4.0)
        assertEquals(26_400.0, top.toDouble(), 50.0)
    }

    @Test
    fun `ramps land exactly on 1 and back on 0`() {
        val envelope = PulseEnvelope(rate)
        val e = run(envelope, rate)
        assertEquals(1f, e[rate / 2], 0f)
        assertEquals(0f, e[rate - 1], 0f)
        assertTrue(envelope.silent)
    }

    @Test
    fun `the second period repeats the first frame by frame`() {
        val e = run(PulseEnvelope(rate), 2 * rate)
        assertArrayEquals(e.copyOfRange(0, rate), e.copyOfRange(rate, 2 * rate), 0f)
    }

    @Test
    fun `restart holds silence first and then starts a fresh period`() {
        val envelope = PulseEnvelope(rate)
        run(envelope, rate * 9 / 10)
        assertTrue(envelope.silent)
        envelope.restart(7_200)
        val after = run(envelope, 7_200 + rate)
        for (i in 0 until 7_200) assertEquals("第 $i 帧", 0f, after[i], 0f)
        val fresh = run(PulseEnvelope(rate), rate)
        assertArrayEquals(fresh, after.copyOfRange(7_200, 7_200 + rate), 0f)
    }

    @Test
    fun `muting ramps down to silence within 50 ms`() {
        val envelope = PulseEnvelope(rate)
        run(envelope, rate / 4)
        envelope.muted = true
        val down = run(envelope, rate / 20)
        assertTrue(envelope.silent)
        assertEquals(0f, down.last(), 0f)
        for (i in 1 until down.size) assertTrue(down[i] <= down[i - 1])
    }
}
