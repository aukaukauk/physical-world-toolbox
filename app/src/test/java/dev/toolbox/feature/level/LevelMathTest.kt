package dev.toolbox.feature.level

import dev.toolbox.core.measure.DialPoint
import dev.toolbox.core.measure.TiltMath
import dev.toolbox.core.source.MOTION_PX_PER_DP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class LevelMathTest {

    private fun gravityTilted(xDeg: Double, yDeg: Double): FloatArray {
        // 先绕 y 轴（右边抬起 x°），再绕 x 轴（顶边抬起 y°），近似即可
        val a = Math.toRadians(xDeg)
        val b = Math.toRadians(yDeg)
        return floatArrayOf((9.81 * sin(a)).toFloat(), (9.81 * cos(a) * sin(b)).toFloat(), (9.81 * cos(a) * cos(b)).toFloat())
    }

    @Test
    fun `level threshold follows the displayed value`() {
        assertTrue(LevelMath.isLevel(0f))
        assertTrue(LevelMath.isLevel(0.44f))
        // 0.46 显示为 0.5°，不算水平
        assertFalse(LevelMath.isLevel(0.46f))
        assertFalse(LevelMath.isLevel(0.5f))
        assertFalse(LevelMath.isLevel(3f))
    }

    @Test
    fun `zeroing at the current attitude reads zero`() {
        val ref = gravityTilted(2.0, -1.5)
        val t = TiltMath.fromGravity(LevelMath.relativeTo(ref, ref))!!
        assertEquals(0f, t.total, 1e-3f)
        assertEquals(0f, t.x, 1e-3f)
        assertEquals(0f, t.y, 1e-3f)
    }

    @Test
    fun `zeroing subtracts the reference tilt`() {
        val ref = gravityTilted(1.0, 0.0)
        val now = gravityTilted(4.0, 0.0)
        val t = TiltMath.fromGravity(LevelMath.relativeTo(ref, now))!!
        assertEquals(3f, t.x, 1e-3f)
        assertEquals(0f, t.y, 1e-3f)
        // 从零点往反方向倾斜
        val back = TiltMath.fromGravity(LevelMath.relativeTo(ref, gravityTilted(0.0, 0.0)))!!
        assertEquals(-1f, back.x, 1e-3f)
    }

    @Test
    fun `zeroing keeps magnitude and handles a flat reference`() {
        val g = gravityTilted(3.0, 2.0)
        val r = LevelMath.relativeTo(floatArrayOf(0f, 0f, 9.81f), g)
        for (i in 0..2) assertEquals(g[i], r[i], 1e-5f)
        val ref = gravityTilted(5.0, 5.0)
        val out = LevelMath.relativeTo(ref, g)
        assertEquals(hypot(hypot(g[0], g[1]), g[2]), hypot(hypot(out[0], out[1]), out[2]), 1e-4f)
    }

    @Test
    fun `bubble goes to the high side`() {
        // 右边高 → 向右；顶边高 → 向上（屏幕 y 为负）
        val (dx, dy) = LevelMath.bubbleOffset(1f, 2f)
        assertEquals(32f, dx, 1e-4f)
        assertEquals(-64f, dy, 1e-4f)
    }

    @Test
    fun `bubble is clamped radially`() {
        val (dx, dy) = LevelMath.bubbleOffset(30f, -40f)
        assertEquals(LevelMath.BUBBLE_MAX_RADIUS, hypot(dx, dy), 1e-3f)
        // 方向不变：3 : 4
        assertEquals(0.6f * LevelMath.BUBBLE_MAX_RADIUS, dx, 1e-3f)
        assertEquals(0.8f * LevelMath.BUBBLE_MAX_RADIUS, dy, 1e-3f)
    }

    @Test
    fun `formatting uses explicit signs and a true minus`() {
        assertEquals("+1.2°", LevelMath.formatSigned(1.24f))
        assertEquals("−0.8°", LevelMath.formatSigned(-0.76f))
        assertEquals("0.0°", LevelMath.formatSigned(-0.04f))
        assertEquals("0.0°", LevelMath.formatSigned(0.04f))
        assertEquals("+45.0°", LevelMath.formatSigned(44.96f))
        assertEquals("1.4°", LevelMath.formatMagnitude(1.44f))
        assertEquals("0.5°", LevelMath.formatMagnitude(0.46f))
    }

    @Test
    fun `non-finite input gives no reading instead of crashing`() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertFalse(LevelMath.isLevel(bad))
            assertEquals("—", LevelMath.formatSigned(bad))
            assertEquals("—", LevelMath.formatMagnitude(bad))
            assertEquals(DialPoint(0f, 0f), LevelMath.bubbleOffset(bad, 1f))
            assertEquals(DialPoint(0f, 0f), LevelMath.bubbleOffset(1f, bad))
        }
        // 置零后的重力含 NaN：倾角算不出来，不是一个 NaN 读数
        assertNull(TiltMath.fromGravity(LevelMath.relativeTo(gravityTilted(1.0, 1.0), floatArrayOf(Float.NaN, 0f, 9.8f))))
    }

    @Test
    fun `pixels between two bubbles follow the drawing`() {
        val a = LevelBubble(1f, 0f, true)
        val (x0, y0) = a.offset()
        val b = LevelBubble(1.2f, 0f, true)
        val (x1, y1) = b.offset()
        assertEquals(hypot(x1 - x0, y1 - y0) * MOTION_PX_PER_DP, LevelBubble.pixelsBetween(a, b), 1e-3f)
        assertEquals(Float.POSITIVE_INFINITY, LevelBubble.pixelsBetween(a, LevelBubble.Hidden), 0f)
        assertEquals(0f, LevelBubble.pixelsBetween(LevelBubble.Hidden, LevelBubble.Hidden.copy(x = 9f)), 0f)
        // 立着时按大圆上的位置算
        assertTrue(LevelBubble.pixelsBetween(LevelBubble.upright(2f), LevelBubble.upright(3f)) > 1f)
    }
}
