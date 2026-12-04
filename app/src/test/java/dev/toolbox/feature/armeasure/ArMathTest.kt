package dev.toolbox.feature.armeasure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArMathTest {

    private val width = 1000f
    private val height = 800f

    /** 90° 竖直视场的透视投影（列主序，和 OpenGL 的 frustum 一样）。 */
    private fun perspective(aspect: Float, near: Float = 0.1f, far: Float = 100f): FloatArray {
        val f = 1f // 1 / tan(45°)
        return floatArrayOf(
            f / aspect, 0f, 0f, 0f,
            0f, f, 0f, 0f,
            0f, 0f, (far + near) / (near - far), -1f,
            0f, 0f, 2f * far * near / (near - far), 0f,
        )
    }

    private fun translation(x: Float, y: Float, z: Float) = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        x, y, z, 1f,
    )

    private val identity = translation(0f, 0f, 0f)
    private val proj = perspective(aspect = width / height)

    @Test
    fun `multiply by identity keeps the matrix`() {
        val m = FloatArray(16) { it.toFloat() }
        assertArrayEquals(m, ArMath.multiply(identity, m))
        assertArrayEquals(m, ArMath.multiply(m, identity))
    }

    @Test
    fun `multiply is column major`() {
        // 先平移 (1,2,3) 再平移 (10,20,30) = 平移 (11,22,33)
        val m = ArMath.multiply(translation(10f, 20f, 30f), translation(1f, 2f, 3f))
        val p = ArMath.transform(m, Vec3(0f, 0f, 0f))
        assertEquals(11f, p[0], 1e-6f)
        assertEquals(22f, p[1], 1e-6f)
        assertEquals(33f, p[2], 1e-6f)
        assertEquals(1f, p[3], 1e-6f)
    }

    @Test
    fun `point straight ahead lands in the center`() {
        val s = ArMath.project(proj, Vec3(0f, 0f, -2f), width, height)
        assertNotNull(s)
        assertEquals(width / 2, s!!.x, 1e-3f)
        assertEquals(height / 2, s.y, 1e-3f)
    }

    @Test
    fun `right goes right and up goes up on screen`() {
        val aspect = width / height
        // x_ndc = x / (aspect * -z)，y_ndc = y / -z
        val right = ArMath.project(proj, Vec3(1f, 0f, -2f), width, height)!!
        assertEquals((0.5f / aspect + 1f) / 2f * width, right.x, 1e-2f)
        assertEquals(height / 2, right.y, 1e-3f)
        val up = ArMath.project(proj, Vec3(0f, 1f, -2f), width, height)!!
        assertEquals(width / 2, up.x, 1e-3f)
        assertEquals(0.25f * height, up.y, 1e-2f) // 屏幕 y 向下
    }

    @Test
    fun `view matrix moves the camera`() {
        // 相机在 (0, 0, 5) 看向 −Z：view = 平移 (0, 0, −5)
        val viewProj = ArMath.multiply(proj, translation(0f, 0f, -5f))
        val s = ArMath.project(viewProj, Vec3(0f, 0f, 0f), width, height)!!
        assertEquals(width / 2, s.x, 1e-3f)
        assertEquals(height / 2, s.y, 1e-3f)
        // 原点后面（相机这一侧的背后）的点
        assertNull(ArMath.project(viewProj, Vec3(0f, 0f, 6f), width, height))
    }

    @Test
    fun `point behind the camera or at the lens is not projected`() {
        assertNull(ArMath.project(proj, Vec3(0f, 0f, 2f), width, height))
        assertNull(ArMath.project(proj, Vec3(0.5f, 0.5f, 0f), width, height))
        assertNull(ArMath.project(proj, Vec3(Float.NaN, 0f, -1f), width, height))
    }

    @Test
    fun `segment with both ends in front is projected unchanged`() {
        val a = Vec3(-1f, 0f, -2f)
        val b = Vec3(1f, 0f, -3f)
        val (p, q) = ArMath.projectSegment(proj, a, b, width, height)!!
        assertEquals(ArMath.project(proj, a, width, height), p)
        assertEquals(ArMath.project(proj, b, width, height), q)
    }

    @Test
    fun `segment crossing behind the camera is clipped instead of flipping`() {
        // 前面的点在右边，后面的点也在右边：裁剪后的端点应该继续往右跑出画面，不能翻到左边
        val a = Vec3(1f, 0f, -1f)
        val b = Vec3(1f, 0f, 1f)
        val (p, q) = ArMath.projectSegment(proj, a, b, width, height)!!
        assertTrue(p.x > width / 2)
        assertTrue("clipped end should run off the right edge, was ${q.x}", q.x > width)
        // 不裁剪直接除以负的 w 会落到左半边
        val naive = ArMath.transform(proj, b)
        val naiveX = (naive[0] / naive[3] + 1f) / 2f * width
        assertTrue(naiveX < width / 2)
    }

    @Test
    fun `segment fully behind the camera is dropped`() {
        assertNull(ArMath.projectSegment(proj, Vec3(0f, 0f, 1f), Vec3(1f, 1f, 3f), width, height))
    }

    @Test
    fun `camera must be on the front side of the plane`() {
        val hit = Vec3(0f, 0f, 0f)
        val up = Vec3(0f, 1f, 0f)
        assertTrue(ArMath.isCameraInFront(hit, up, Vec3(0.3f, 1.4f, 0.5f)))
        assertFalse(ArMath.isCameraInFront(hit, up, Vec3(0f, -1f, 0f)))
    }

    private fun assertArrayEquals(expected: FloatArray, actual: FloatArray) {
        assertEquals(expected.size, actual.size)
        expected.indices.forEach { assertEquals("index $it", expected[it], actual[it], 1e-5f) }
    }
}
