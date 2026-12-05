package dev.toolbox.feature.hid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerMathTest {

    private val flat = floatArrayOf(0f, 0f, 9.81f)
    private val upright = floatArrayOf(0f, 9.81f, 0f)

    private fun assertDelta(dx: Float, dy: Float, actual: PointerDelta) {
        assertEquals(dx, actual.dx, 1e-3f)
        assertEquals(dy, actual.dy, 1e-3f)
    }

    @Test
    fun `yaw around the vertical moves the cursor sideways`() {
        // 平握：绕竖直轴顺时针转（ω_z < 0）→ 光标向右
        assertDelta(20f, 0f, airMouseStep(0f, 0f, -1f, flat, 0.01f, 2000f))
        assertDelta(-20f, 0f, airMouseStep(0f, 0f, 1f, flat, 0.01f, 2000f))
    }

    @Test
    fun `tilting the top up moves the cursor up`() {
        assertDelta(0f, -20f, airMouseStep(1f, 0f, 0f, flat, 0.01f, 2000f))
    }

    @Test
    fun `upright grip uses the gravity axis for yaw`() {
        assertDelta(20f, 0f, airMouseStep(0f, -1f, 0f, upright, 0.01f, 2000f))
        // 竖握时绕屏幕法线转不算左右
        assertDelta(0f, 0f, airMouseStep(0f, 0f, -1f, upright, 0.01f, 2000f))
    }

    @Test
    fun `missing or zero gravity means lying flat`() {
        assertDelta(20f, 0f, airMouseStep(0f, 0f, -1f, null, 0.01f, 2000f))
        assertDelta(20f, 0f, airMouseStep(0f, 0f, -1f, floatArrayOf(0f, 0f, 0f), 0.01f, 2000f))
    }

    @Test
    fun `still hand and gaps give no motion`() {
        assertDelta(0f, 0f, airMouseStep(0f, 0f, 0.02f, flat, 0.01f, 2000f))
        assertDelta(0f, 0f, airMouseStep(0f, 0f, -1f, flat, 0.06f, 2000f))
        assertDelta(0f, 0f, airMouseStep(0f, 0f, -1f, flat, 0f, 2000f))
        assertDelta(0f, 0f, airMouseStep(0f, 0f, -1f, flat, -0.01f, 2000f))
    }

    @Test
    fun `tracker skips the first sample after press`() {
        val tracker = AirMouseTracker()
        assertDelta(0f, 0f, tracker.step(0f, 0f, -1f, 1_000_000_000L, flat, 2000f))
        assertDelta(20f, 0f, tracker.step(0f, 0f, -1f, 1_010_000_000L, flat, 2000f))
        // 断档一步不出位移，之后照常
        assertDelta(0f, 0f, tracker.step(0f, 0f, -1f, 1_200_000_000L, flat, 2000f))
        assertDelta(20f, 0f, tracker.step(0f, 0f, -1f, 1_210_000_000L, flat, 2000f))
        tracker.reset()
        assertDelta(0f, 0f, tracker.step(0f, 0f, -1f, 1_220_000_000L, flat, 2000f))
    }

    @Test
    fun `speeds increase`() {
        val speeds = PointerSpeed.entries
        assertTrue(speeds.zipWithNext().all { (a, b) -> a.airCountsPerRadian < b.airCountsPerRadian })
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

    @Test
    fun `tap needs short and small`() {
        assertTrue(isTap(120, 2f))
        assertFalse(isTap(200, 2f))
        assertFalse(isTap(120, 8f))
        assertFalse(isTap(-1, 0f))
    }
}
