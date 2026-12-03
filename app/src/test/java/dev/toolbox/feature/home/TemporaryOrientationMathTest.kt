package dev.toolbox.feature.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** 随 [TemporaryOrientationMath] 一起删掉。 */
class TemporaryOrientationMathTest {

    private val g = 9.81f

    @Test
    fun `flat face up is zero tilt, upright is 90, face down is 180`() {
        assertEquals(0f, TemporaryOrientationMath.tiltDegrees(floatArrayOf(0f, 0f, g))!!, 1e-4f)
        assertEquals(90f, TemporaryOrientationMath.tiltDegrees(floatArrayOf(0f, g, 0f))!!, 1e-4f)
        assertEquals(180f, TemporaryOrientationMath.tiltDegrees(floatArrayOf(0f, 0f, -g))!!, 1e-4f)
    }

    @Test
    fun `tilt does not depend on the direction of the slope`() {
        val a = Math.toRadians(12.0)
        val x = (g * sin(a)).toFloat()
        val z = (g * cos(a)).toFloat()
        assertEquals(12f, TemporaryOrientationMath.tiltDegrees(floatArrayOf(x, 0f, z))!!, 1e-3f)
        assertEquals(12f, TemporaryOrientationMath.tiltDegrees(floatArrayOf(0f, -x, z))!!, 1e-3f)
    }

    @Test
    fun `tilt needs a non zero vector`() {
        assertNull(TemporaryOrientationMath.tiltDegrees(floatArrayOf(0f, 0f, 0f)))
        assertNull(TemporaryOrientationMath.tiltDegrees(floatArrayOf(1f)))
    }

    /** 绕 z 轴转 [degrees] 度（从上往下看逆时针为正）的旋转向量 x、y、z、w。 */
    private fun yaw(degrees: Double): FloatArray {
        val half = Math.toRadians(degrees) / 2
        return floatArrayOf(0f, 0f, sin(half).toFloat(), cos(half).toFloat())
    }

    @Test
    fun `identity rotation points north`() {
        assertEquals(0f, TemporaryOrientationMath.headingDegrees(yaw(0.0))!!, 1e-3f)
    }

    @Test
    fun `turning left decreases the heading`() {
        // 逆时针转 90°，屏幕顶端指向西
        assertEquals(270f, TemporaryOrientationMath.headingDegrees(yaw(90.0))!!, 1e-3f)
        assertEquals(90f, TemporaryOrientationMath.headingDegrees(yaw(-90.0))!!, 1e-3f)
        assertEquals(180f, TemporaryOrientationMath.headingDegrees(yaw(180.0))!!, 1e-3f)
    }

    @Test
    fun `heading stays in 0 to 360 around north`() {
        val justEast = TemporaryOrientationMath.headingDegrees(yaw(-0.5))!!
        val justWest = TemporaryOrientationMath.headingDegrees(yaw(0.5))!!
        assertEquals(0.5f, justEast, 1e-3f)
        assertEquals(359.5f, justWest, 1e-3f)
    }

    @Test
    fun `missing w is derived from the unit quaternion`() {
        val full = yaw(-60.0)
        val withoutW = full.copyOf(3)
        assertEquals(60f, TemporaryOrientationMath.headingDegrees(withoutW)!!, 1e-3f)
    }

    @Test
    fun `normalize wraps negatives and 360`() {
        assertEquals(350f, TemporaryOrientationMath.normalizeDegrees(-10f), 1e-4f)
        assertEquals(0f, TemporaryOrientationMath.normalizeDegrees(360f), 0f)
        assertEquals(10f, TemporaryOrientationMath.normalizeDegrees(730f), 1e-4f)
    }
}
