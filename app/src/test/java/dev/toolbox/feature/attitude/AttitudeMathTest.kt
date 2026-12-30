package dev.toolbox.feature.attitude

import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.source.MOTION_PX_PER_DP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class AttitudeMathTest {

    /** 绕单位轴 (ax, ay, az) 转 [degrees] 的四元数，按旋转向量传感器的顺序 x、y、z、w。 */
    private fun rotation(ax: Double, ay: Double, az: Double, degrees: Double): FloatArray {
        val half = Math.toRadians(degrees) / 2
        val s = sin(half)
        return floatArrayOf((ax * s).toFloat(), (ay * s).toFloat(), (az * s).toFloat(), cos(half).toFloat())
    }

    /** 两个四元数相乘（先 b 后 a），都是 x、y、z、w 的顺序。 */
    private fun compose(a: FloatArray, b: FloatArray): FloatArray {
        val (ax, ay, az, aw) = a
        val (bx, by, bz, bw) = b
        return floatArrayOf(
            aw * bx + ax * bw + ay * bz - az * by,
            aw * by - ax * bz + ay * bw + az * bx,
            aw * bz + ax * by - ay * bx + az * bw,
            aw * bw - ax * bx - ay * by - az * bz,
        )
    }

    @Test
    fun rawAnglesAndFilterInputsKeepTheOriginalRounding() {
        val rng = kotlin.random.Random(211)
        val out = FloatArray(3)
        repeat(12_000) { i ->
            val q = when (i % 12) {
                0 -> floatArrayOf(Float.NaN, 0f, 0f)
                1 -> floatArrayOf(1f, 0f)
                2 -> rotation(1.0, 0.0, 0.0, 89.99)
                3 -> floatArrayOf(Float.MAX_VALUE, 0f, 1f)
                else -> FloatArray(3 + i % 3) { rng.nextFloat() * 2 - 1 }
            }
            val reference = AttitudeMath.upVector(q)
            val heading = HeadingMath.fromRotationVector(q)
            var called = false
            AttitudeMath.project(q, out) { h ->
                called = true
                assertEquals(heading, h)
                for (k in out.indices) assertEquals(reference!![k].toRawBits(), out[k].toRawBits())
            }
            assertEquals(reference != null, called)
            val a = reference?.let { AttitudeMath.fromUp(it) }
            val result = AttitudeMath.raw(q) { p, r, h -> floatArrayOf(p, r, h) }
            if (a == null) {
                assertNull(result)
            } else {
                val flat = !AttitudeMath.isNearVertical(a.pitch)
                assertEquals(a.pitch.toRawBits(), result!![0].toRawBits())
                assertEquals((if (flat) a.roll else Float.NaN).toRawBits(), result[1].toRawBits())
                assertEquals((if (flat && heading != null) heading else Float.NaN).toRawBits(), result[2].toRawBits())
            }
        }
    }

    private fun attitudeOf(q: FloatArray): Attitude = AttitudeMath.fromUp(AttitudeMath.upVector(q)!!)!!

    @Test
    fun `flat screen up is the zero attitude`() {
        val a = attitudeOf(floatArrayOf(0f, 0f, 0f, 1f))
        assertEquals(0f, a.pitch, 1e-4f)
        assertEquals(0f, a.roll, 1e-4f)
    }

    @Test
    fun `raising the top edge is positive pitch`() {
        // 绕手机 x 轴（向右）正转：顶边抬起
        val a = attitudeOf(rotation(1.0, 0.0, 0.0, 30.0))
        assertEquals(30f, a.pitch, 1e-3f)
        assertEquals(0f, a.roll, 1e-3f)
        assertEquals(-45f, attitudeOf(rotation(1.0, 0.0, 0.0, -45.0)).pitch, 1e-3f)
    }

    @Test
    fun `lowering the right edge is positive roll`() {
        // 绕手机 y 轴（向顶边）正转：右边沉下
        val a = attitudeOf(rotation(0.0, 1.0, 0.0, 20.0))
        assertEquals(0f, a.pitch, 1e-3f)
        assertEquals(20f, a.roll, 1e-3f)
        assertEquals(-70f, attitudeOf(rotation(0.0, 1.0, 0.0, -70.0)).roll, 1e-3f)
    }

    @Test
    fun `screen down reads roll near 180`() {
        val a = attitudeOf(rotation(0.0, 1.0, 0.0, 179.0))
        assertEquals(179f, a.roll, 1e-2f)
        assertEquals(0f, a.pitch, 1e-2f)
    }

    @Test
    fun `turning around the vertical axis changes heading only`() {
        // 世界坐标里绕竖直轴转（先俯仰 10°，再整体转向）：俯仰、横滚不变
        val tilt = rotation(1.0, 0.0, 0.0, 10.0)
        val turned = compose(rotation(0.0, 0.0, 1.0, -90.0), tilt)
        val a = attitudeOf(turned)
        assertEquals(10f, a.pitch, 1e-3f)
        assertEquals(0f, a.roll, 1e-3f)
        // 世界坐标绕 z 轴转 −90°（俯视顺时针）：顶边从北转到东
        assertEquals(90f, HeadingMath.fromRotationVector(turned)!!, 1e-2f)
    }

    @Test
    fun `combined pitch and roll`() {
        // 先绕手机 y 轴横滚 25°，再绕手机 x 轴俯仰 15°（右乘 = 手机自身的轴）
        val q = compose(rotation(1.0, 0.0, 0.0, 15.0), rotation(0.0, 1.0, 0.0, 25.0))
        val a = attitudeOf(q)
        assertEquals(15f, a.pitch, 1e-3f)
        assertEquals(25f, a.roll, 1e-3f)
    }

    @Test
    fun `quaternion sign does not matter and w can be missing`() {
        val q = rotation(1.0, 0.0, 0.0, 30.0)
        val negated = FloatArray(4) { -q[it] }
        assertEquals(attitudeOf(q).pitch, attitudeOf(negated).pitch, 1e-4f)
        // 只有 x、y、z 时按单位四元数补 w（w ≥ 0）
        val noW = AttitudeMath.fromUp(AttitudeMath.upVector(q.copyOf(3))!!)!!
        assertEquals(30f, noW.pitch, 1e-3f)
    }

    @Test
    fun `invalid input gives no attitude`() {
        assertNull(AttitudeMath.upVector(floatArrayOf(0f, 0f)))
        assertNull(AttitudeMath.upVector(floatArrayOf(0f, Float.NaN, 0f, 1f)))
        assertNull(AttitudeMath.fromUp(floatArrayOf(0f, 0f, 0f)))
        // 平滑后的向量不是单位长度也能算
        assertNotNull(AttitudeMath.fromUp(floatArrayOf(0f, 0.4f, 0.4f)))
        assertEquals(45f, AttitudeMath.fromUp(floatArrayOf(0f, 0.4f, 0.4f))!!.pitch, 1e-4f)
    }

    @Test
    fun `near vertical threshold`() {
        assertFalse(AttitudeMath.isNearVertical(79.9f))
        assertTrue(AttitudeMath.isNearVertical(80.1f))
        assertTrue(AttitudeMath.isNearVertical(-85f))
    }

    @Test
    fun `formatting`() {
        assertEquals("−12.4°", AttitudeMath.formatAngle(-12.44f))
        assertEquals("0.0°", AttitudeMath.formatAngle(-0.04f))
        assertEquals("6.3°", AttitudeMath.formatAngle(6.3f))
        assertEquals("247°", AttitudeMath.formatHeading(246.6f))
        assertEquals("0°", AttitudeMath.formatHeading(359.7f))
    }

    @Test
    fun `pixels between two attitudes cover the far corners of the horizon`() {
        val a = Attitude(pitch = 5f, roll = 179.9f, heading = 10f)
        assertEquals(0f, AttitudeMath.pixelsBetween(a, a.copy(heading = 200f)), 0f)
        // 俯仰 1° 是 4 dp
        assertEquals(4 * MOTION_PX_PER_DP, AttitudeMath.pixelsBetween(a, a.copy(pitch = 6f)), 1e-3f)
        // 横滚过 ±180° 走近路；离中心 223 dp 的角挪得不比算出来的多
        val rolled = AttitudeMath.pixelsBetween(a, a.copy(roll = -179.1f))
        assertEquals(4 * MOTION_PX_PER_DP, rolled, 0.01f)
        assertTrue(rolled >= 223f * Math.toRadians(1.0).toFloat() * MOTION_PX_PER_DP)
        assertEquals(Float.POSITIVE_INFINITY, AttitudeMath.pixelsBetween(null, a), 0f)
        assertEquals(0f, AttitudeMath.pixelsBetween(null, null), 0f)
    }
}
