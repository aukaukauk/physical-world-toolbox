package dev.toolbox.feature.hid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerMathTest {

    private fun assertDelta(dx: Float, dy: Float, actual: PointerDelta) {
        assertEquals(dx, actual.dx, 1e-3f)
        assertEquals(dy, actual.dy, 1e-3f)
    }

    @Test
    fun `speeds increase`() {
        val speeds = PointerSpeed.entries
        assertTrue(speeds.zipWithNext().all { (a, b) -> a.touchCountsPerDp < b.touchCountsPerDp })
        assertDelta(16f, -8f, touchpadStep(10f, -5f, PointerSpeed.MEDIUM.touchCountsPerDp))
    }

    @Test
    fun `accumulator carries fractions`() {
        val acc = PointerAccumulator()
        assertEquals(0 to 0, acc.add(PointerDelta(0.4f, -0.4f)))
        assertEquals(0 to 0, acc.add(PointerDelta(0.4f, -0.4f)))
        assertEquals(1 to -1, acc.add(PointerDelta(0.4f, -0.4f)))
    }

    @Test
    fun `accumulator clamps a big step and drops the rest`() {
        val acc = PointerAccumulator()
        assertEquals(127 to -127, acc.add(PointerDelta(500f, -500f)))
        assertEquals(0 to 0, acc.add(PointerDelta(0.5f, 0f)))
        acc.reset()
        assertEquals(0 to 0, acc.add(PointerDelta(0.6f, 0f)))
        assertEquals(1 to 0, acc.add(PointerDelta(0.6f, 0f)))
    }

    @Test
    fun `accumulator ignores non finite input`() {
        val acc = PointerAccumulator()
        assertEquals(0 to 0, acc.add(PointerDelta(Float.NaN, Float.POSITIVE_INFINITY)))
        assertEquals(1 to 0, acc.add(PointerDelta(1f, 0f)))
    }
}
