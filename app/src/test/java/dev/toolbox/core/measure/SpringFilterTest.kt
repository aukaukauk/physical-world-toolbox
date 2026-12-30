package dev.toolbox.core.measure

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SpringFilterTest {

    private val step = 5_000_000L

    private fun start(value: Float) = SpringState.start(floatArrayOf(value, 7f), size = 1, speed = 10.0, nanos = 0)!!

    /** 按 200 Hz 喂 [seconds] 秒，返回后半段的输出。 */
    private fun run(seconds: Double, signal: (Double) -> Double): List<Float> {
        var state = start(0f)
        val out = mutableListOf<Float>()
        for (i in 1..Math.round(seconds * 200).toInt()) {
            state = state.input(floatArrayOf(signal(i / 200.0).toFloat()), i * step)
            if (i > seconds * 100) out += state.at(i * step)[0]
        }
        return out
    }

    @Test
    fun `shaking is swallowed however fast it is`() {
        for (hz in listOf(4.0, 7.0, 12.0)) {
            val out = run(4.0) { t -> 5 * sin(2 * PI * hz * t) }
            assertTrue("$hz Hz: ${out.max()}", out.max() < 0.8f)
        }
    }

    @Test
    fun `a lasting push gets through without overshoot`() {
        val out = run(2.0) { 3.0 }
        assertEquals(3f, out.last(), 0.01f)
        assertTrue(out.all { it <= 3.0001f })
    }

    @Test
    fun `goes on by itself and settles`() {
        val state = start(0f).input(floatArrayOf(2f), step)
        assertFalse(state.isSettled(step))
        assertEquals(state.input(floatArrayOf(2f), 40 * step).at(80 * step)[0], state.at(80 * step)[0], 1e-4f)
        assertTrue(state.isSettled(2_000_000_000L))
        assertEquals(2f, state.at(2_000_000_000L)[0], 1e-3f)
    }

    @Test
    fun `bad readings are ignored`() {
        val state = start(1f)
        assertSame(state, state.input(floatArrayOf(Float.NaN), step))
        assertSame(state, state.input(floatArrayOf(), step))
        assertNull(SpringState.start(floatArrayOf(Float.NaN), 1, 10.0, 0))
    }
}
