package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PillBodyTest {
    private fun PillBody.play(ms: Int, frame: Float = 0.008f, onFrame: () -> Unit = {}): Int {
        var t = 0f
        while (t < ms / 1000f && !idle) {
            step(frame)
            t += frame
            onFrame()
        }
        return (t * 1000).toInt()
    }

    @Test
    fun `a tap overshoots a little and settles quickly`() {
        val body = PillBody(0f)
        body.flyTo(1f)
        var peak = 0f
        var widest = 0f
        val took = body.play(2000) {
            peak = maxOf(peak, body.head)
            widest = maxOf(widest, PillBody.stretch(body.lag))
        }
        assertTrue("$peak", peak in 1.02f..1.08f)
        assertTrue("$widest", widest in 0.05f..0.2f)
        assertTrue("$took", took in 250..700)
        assertEquals(1f, body.head, 0f)
        assertEquals(0f, body.lag, 0f)
    }

    @Test
    fun `frame rate makes no visible difference`() {
        fun at(ms: Int, frame: Float): Float {
            val body = PillBody(0f)
            body.flyTo(2f)
            repeat((ms / 1000f / frame).toInt()) { body.step(frame) }
            return body.head
        }
        assertEquals(at(96, 0.008f), at(96, 0.016f), 0.02f)
        assertEquals(at(192, 0.008f), at(192, 0.016f), 0.02f)
    }

    @Test
    fun `a long stall moves it by one ordinary step only`() {
        val body = PillBody(0f)
        body.flyTo(2f)
        repeat(8) { body.step(0.008f) }
        val stalled = body.head
        body.step(0.5f)
        assertTrue(abs(body.head - stalled) < 0.6f)
        assertFalse(body.resting)
    }

    @Test
    fun `it catches up with a finger that is not on it, then follows exactly`() {
        val body = PillBody(0f)
        body.hold(2f)
        assertEquals(0f, body.head, 0f)
        body.play(900)
        assertEquals(2f, body.head, 0.01f)
        assertTrue(body.idle)
        assertFalse(body.resting)
        body.dragTo(1.5f)
        assertEquals(1.5f, body.head, 0.01f)
    }

    @Test
    fun `a throw carries its speed and changing the target keeps it`() {
        val body = PillBody(0f)
        body.hold(0f)
        body.dragTo(0.3f)
        body.release(1f, 8f)
        body.step(0.008f)
        assertTrue(body.head > 0.35f)
        val speed = body.velocity
        body.flyTo(0f)
        assertEquals(speed, body.velocity, 0f)
        body.play(2000)
        assertEquals(0f, body.head, 0f)
        assertTrue(body.resting)
    }

    @Test
    fun `pulling past the end gets tighter and never goes far`() {
        assertEquals(0f, PillBody.rubber(0f), 0f)
        val a = PillBody.rubber(0.2f)
        val b = PillBody.rubber(0.4f)
        assertTrue(a > 0f && b > a && b - a < a)
        assertTrue(PillBody.rubber(9f) <= 0.3f)
        assertEquals(-a, PillBody.rubber(-0.2f), 1e-6f)
        assertTrue(PillBody.squash(1f) <= 0.16f)
        assertEquals(0f, PillBody.stretch(0f), 0f)
    }
}
