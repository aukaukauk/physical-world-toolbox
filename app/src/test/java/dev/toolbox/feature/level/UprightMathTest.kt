package dev.toolbox.feature.level

import dev.toolbox.core.measure.DialPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** 手机立着时：放法和换边的回差、读数的正负、圆点的位置。 */
class UprightMathTest {

    /** 立着的手机：「上」从顶边起顺时针转了 [angle] 度，屏幕往上仰 [lean] 度。 */
    private fun gravity(angle: Double, lean: Double): FloatArray {
        val a = Math.toRadians(angle)
        val b = Math.toRadians(lean)
        return floatArrayOf((9.81 * cos(b) * sin(a)).toFloat(), (9.81 * cos(b) * cos(a)).toFloat(), (9.81 * sin(b)).toFloat())
    }

    @Test
    fun `mode follows the attitude`() {
        assertEquals(LevelMode.FLAT, UprightMath.mode(10f, LevelMode.FLAT))
        assertEquals(LevelMode.FLAT, UprightMath.mode(45f, LevelMode.FLAT))
        assertEquals(LevelMode.UPRIGHT, UprightMath.mode(90f, LevelMode.FLAT))
        assertEquals(LevelMode.FACE_DOWN, UprightMath.mode(175f, LevelMode.FLAT))
        for (m in LevelMode.entries) assertEquals(m, UprightMath.mode(Float.NaN, m))
    }

    @Test
    fun `noise at the borders switches mode once`() {
        for ((border, from, to) in listOf(Triple(45f, LevelMode.FLAT, LevelMode.UPRIGHT), Triple(135f, LevelMode.UPRIGHT, LevelMode.FACE_DOWN))) {
            var mode = from
            var changes = 0
            for (d in listOf(-4f, 0.4f, -0.8f, 0.9f, -2.5f, 1.2f, -1f, 3f)) {
                val next = UprightMath.mode(border + d, mode)
                if (next != mode) changes++
                mode = next
            }
            assertEquals(1, changes)
            assertEquals(to, mode)
        }
        assertEquals(LevelMode.FLAT, UprightMath.mode(41.9f, LevelMode.UPRIGHT))
        assertEquals(LevelMode.UPRIGHT, UprightMath.mode(131.9f, LevelMode.FACE_DOWN))
    }

    @Test
    fun `the edge is followed face down until the phone lies flat`() {
        assertTrue(UprightMath.showsEdge(LevelMode.UPRIGHT, 90f))
        assertTrue(UprightMath.showsEdge(LevelMode.FACE_DOWN, 150f))
        assertFalse(UprightMath.showsEdge(LevelMode.FACE_DOWN, 178f))
        assertFalse(UprightMath.showsEdge(LevelMode.FLAT, 3f))
    }

    @Test
    fun `angle and lean read back the attitude`() {
        for (angle in listOf(0.0, 2.3, -88.0, 90.0, 135.0)) for (lean in listOf(-30.0, 0.0, 12.0)) {
            val g = gravity(angle, lean)
            assertEquals(angle.toFloat(), UprightMath.angle(g), 1e-3f)
            assertEquals(lean.toFloat(), UprightMath.lean(g), 1e-3f)
        }
        assertTrue(UprightMath.lean(floatArrayOf(0f, 0f, 0f)).isNaN())
    }

    @Test
    fun `any edge can be on top and a new one needs a clear turn`() {
        assertEquals(0, UprightMath.edge(3f, null))
        assertEquals(1, UprightMath.edge(88f, null))
        assertEquals(2, UprightMath.edge(-179f, null))
        assertEquals(3, UprightMath.edge(-91f, null))
        assertEquals(0, UprightMath.edge(49f, 0))
        assertEquals(1, UprightMath.edge(51f, 0))
        // 换过去以后同样要多转一点才换回来
        assertEquals(1, UprightMath.edge(41f, 1))
        assertEquals(0, UprightMath.edge(39f, 1))
        // 跨过 ±180 不会换边
        assertEquals(2, UprightMath.edge(179f, 2))
        assertEquals(2, UprightMath.edge(-179f, 2))
    }

    @Test
    fun `the dot sits in the ring only when level`() {
        // 环内半径 34 − 2，圆点半径 26：圆点中心离环心不到 6 就整个在圈里
        for (edge in 0..3) {
            val (cx, cy) = UprightMath.railOffset(UprightMath.wrap(edge * 90f))
            fun away(off: Float): Float {
                val (x, y) = UprightMath.railOffset(UprightMath.wrap(edge * 90f + off))
                return hypot(x - cx, y - cy)
            }
            assertTrue(away(0.25f) < 6f)
            assertTrue(away(0.5f) in 8f..12f)
            assertTrue(away(5f) > 60f)
        }
    }

    @Test
    fun `the dot moves to the high side and never jumps`() {
        val (x, y) = UprightMath.railOffset(5f)
        assertTrue(x > 0f && y < 0f)
        var last = UprightMath.railOffset(-180f)
        var a = -180f
        while (a <= 180f) {
            val at = UprightMath.railOffset(a)
            assertEquals(UprightMath.RAIL_RADIUS, hypot(at.x, at.y), 1e-2f)
            assertTrue("$a", hypot(at.x - last.x, at.y - last.y) < 2.5f)
            last = at
            a += 0.1f
        }
        assertEquals(DialPoint(0f, 0f), UprightMath.railOffset(Float.NaN))
    }

    @Test
    fun `rise agrees with the shown angle`() {
        assertEquals("0\u00A0mm", UprightMath.formatRise(0.04f))
        assertEquals("40\u00A0mm", UprightMath.formatRise(2.3f))
        assertEquals("40\u00A0mm", UprightMath.formatRise(-2.34f))
        assertEquals("1000\u00A0mm", UprightMath.formatRise(45f))
        assertEquals("—", UprightMath.formatRise(Float.NaN))
    }

    @Test
    fun `changing between flat and upright glides without a kick`() {
        val motion = BubbleMotion()
        val frame = 8_333_333L
        var t = 5_000_000_000L
        val flat = LevelBubble(20f, 40f, true)
        val upright = LevelBubble.upright(26f)
        repeat(60) { t += frame; motion.step(t, flat) }
        val (x0, y0) = flat.offset()
        val (x1, y1) = upright.offset()
        val gap = hypot(x1 - x0, y1 - y0)
        t += frame
        val first = motion.step(t, upright)
        assertTrue(hypot(first.x - x0, first.y - y0) < gap * 0.1f)
        var peak = 0f
        repeat(120) {
            t += frame
            val p = motion.step(t, upright)
            if (abs(x1 - x0) > 1f) peak = maxOf(peak, (p.x - x0) / (x1 - x0))
        }
        assertTrue("$peak", peak < 1.2f)
        assertFalse(motion.step(t + frame, LevelBubble.Hidden).visible)
    }
}
