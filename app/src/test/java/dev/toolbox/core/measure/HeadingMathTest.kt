package dev.toolbox.core.measure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class HeadingMathTest {

    /** 平放、绕竖直轴旋转：顶边指向 [heading]（顺时针为正）时的旋转向量。 */
    private fun flatRotationVector(heading: Double, withW: Boolean = true): FloatArray {
        // 设备逆时针转 φ → 方向角 −φ。所以 φ = −heading
        val half = Math.toRadians(-heading) / 2
        val z = sin(half).toFloat()
        val w = cos(half).toFloat()
        return if (withW) floatArrayOf(0f, 0f, z, w, 0f) else floatArrayOf(0f, 0f, z)
    }

    private fun assertAngle(expected: Float, actual: Float?, tol: Float = 1e-2f) {
        requireNotNull(actual)
        assertEquals(0f, AngleMath.difference(expected, actual), tol)
        assert(actual >= 0f && actual < 360f) { "not normalized: $actual" }
    }

    @Test
    fun `rotation vector identity points north`() {
        assertAngle(0f, HeadingMath.fromRotationVector(floatArrayOf(0f, 0f, 0f, 1f)))
    }

    @Test
    fun `rotation vector headings around the circle`() {
        for (h in listOf(1.0, 45.0, 90.0, 135.0, 180.0, 247.0, 270.0, 359.0)) {
            assertAngle(h.toFloat(), HeadingMath.fromRotationVector(flatRotationVector(h)))
        }
    }

    @Test
    fun `rotation vector without w is reconstructed`() {
        // 只有 x y z 时 w 取正根，适用于 |θ| ≤ 180°
        assertAngle(30f, HeadingMath.fromRotationVector(flatRotationVector(30.0, withW = false)))
        // 300° 用等价的 −60° 构造，转角在 ±180° 内
        assertAngle(300f, HeadingMath.fromRotationVector(flatRotationVector(-60.0, withW = false)))
    }

    @Test
    fun `rotation vector with small tilt keeps heading`() {
        // 先绕 z 转到 90°（顶边朝东），再绕设备 x 轴抬起 10°：方向角不变
        val hz = Math.toRadians(-90.0) / 2
        val hx = Math.toRadians(10.0) / 2
        // q = qz * qx
        val qz = doubleArrayOf(cos(hz), 0.0, 0.0, sin(hz)) // w x y z
        val qx = doubleArrayOf(cos(hx), sin(hx), 0.0, 0.0)
        val w = qz[0] * qx[0] - qz[1] * qx[1] - qz[2] * qx[2] - qz[3] * qx[3]
        val x = qz[0] * qx[1] + qz[1] * qx[0] + qz[2] * qx[3] - qz[3] * qx[2]
        val y = qz[0] * qx[2] - qz[1] * qx[3] + qz[2] * qx[0] + qz[3] * qx[1]
        val z = qz[0] * qx[3] + qz[1] * qx[2] - qz[2] * qx[1] + qz[3] * qx[0]
        assertAngle(90f, HeadingMath.fromRotationVector(floatArrayOf(x.toFloat(), y.toFloat(), z.toFloat(), w.toFloat())))
    }

    @Test
    fun `rotation vector too short or upright gives null`() {
        assertNull(HeadingMath.fromRotationVector(floatArrayOf(0f, 0f)))
        // 绕 x 轴转 90°：手机竖直，顶边朝天
        val h = Math.toRadians(90.0) / 2
        assertNull(HeadingMath.fromRotationVector(floatArrayOf(sin(h).toFloat(), 0f, 0f, cos(h).toFloat())))
    }

    @Test
    fun `accelerometer and magnetometer flat facing north`() {
        // 北半球：地磁场水平分量指北（设备 +y），竖直分量向下（设备 −z）
        assertAngle(0f, HeadingMath.fromAccelerometerAndMagnetometer(0f, 0f, 9.81f, 0f, 20f, -40f))
    }

    @Test
    fun `accelerometer and magnetometer flat facing east south west`() {
        // 顶边朝东：北在设备左边（−x）
        assertAngle(90f, HeadingMath.fromAccelerometerAndMagnetometer(0f, 0f, 9.81f, -20f, 0f, -40f))
        // 顶边朝南：北在设备下边（−y）
        assertAngle(180f, HeadingMath.fromAccelerometerAndMagnetometer(0f, 0f, 9.81f, 0f, -20f, -40f))
        // 顶边朝西：北在设备右边（+x）
        assertAngle(270f, HeadingMath.fromAccelerometerAndMagnetometer(0f, 0f, 9.81f, 20f, 0f, -40f))
    }

    @Test
    fun `accelerometer and magnetometer agree with rotation vector`() {
        for (h in listOf(10.0, 123.0, 200.0, 350.0)) {
            val r = Math.toRadians(h)
            // 顶边朝 h：北方向在设备坐标里是 (−sin h, cos h)
            val mx = (-20 * sin(r)).toFloat()
            val my = (20 * cos(r)).toFloat()
            assertAngle(
                HeadingMath.fromRotationVector(flatRotationVector(h))!!,
                HeadingMath.fromAccelerometerAndMagnetometer(floatArrayOf(0f, 0f, 9.81f), floatArrayOf(mx, my, -40f)),
            )
        }
    }

    @Test
    fun `parallel field gives null`() {
        assertNull(HeadingMath.fromAccelerometerAndMagnetometer(0f, 0f, 9.81f, 0f, 0f, -40f))
        assertNull(HeadingMath.fromAccelerometerAndMagnetometer(0f, 0f, 0f, 0f, 20f, -40f))
    }

    @Test
    fun `octants`() {
        assertEquals(0, HeadingMath.octant(0f))
        assertEquals(0, HeadingMath.octant(22.4f))
        assertEquals(1, HeadingMath.octant(22.6f))
        assertEquals(2, HeadingMath.octant(90f))
        assertEquals(5, HeadingMath.octant(247f))
        assertEquals(7, HeadingMath.octant(337.4f))
        assertEquals(0, HeadingMath.octant(337.6f))
        assertEquals(0, HeadingMath.octant(359.9f))
        assertEquals(0, HeadingMath.octant(-1f))
    }

    @Test
    fun `non-finite readings give null`() {
        assertNull(HeadingMath.fromRotationVector(floatArrayOf(Float.NaN, 0f, 0f, 1f)))
        assertNull(HeadingMath.fromRotationVector(floatArrayOf(0f, 0f, 0f, Float.NaN)))
        assertNull(HeadingMath.fromRotationVector(floatArrayOf(0f, Float.POSITIVE_INFINITY, 0f)))
        // 第五个分量（精度估计）不参与计算，是 NaN 也照常给方向
        assertEquals(0f, HeadingMath.fromRotationVector(floatArrayOf(0f, 0f, 0f, 1f, Float.NaN))!!, 1e-4f)
        assertNull(HeadingMath.fromAccelerometerAndMagnetometer(Float.NaN, 0f, 9.81f, 0f, 20f, -40f))
        assertNull(HeadingMath.fromAccelerometerAndMagnetometer(0f, 0f, 9.81f, 0f, Float.NEGATIVE_INFINITY, -40f))
    }
}
