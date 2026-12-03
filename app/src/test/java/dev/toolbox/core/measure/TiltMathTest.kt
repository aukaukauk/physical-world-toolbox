package dev.toolbox.core.measure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class TiltMathTest {

    private val g = 9.81f
    private fun rad(deg: Double) = Math.toRadians(deg)

    @Test
    fun nonFiniteGravityIsNoReading() {
        // 以前 norm < MIN_NORM 拦不住 NaN，会算出一个全是 NaN 的倾角
        assertNull(TiltMath.fromGravity(Float.NaN, 0f, 9.8f))
        assertNull(TiltMath.fromGravity(0f, Float.NaN, 9.8f))
        assertNull(TiltMath.fromGravity(0f, 0f, Float.NaN))
        assertNull(TiltMath.fromGravity(Float.POSITIVE_INFINITY, 0f, 9.8f))
        assertNull(TiltMath.fromGravity(0f, Float.NEGATIVE_INFINITY, 9.8f))
        assertNull(TiltMath.fromGravity(floatArrayOf(Float.NaN, Float.NaN, Float.NaN)))
    }

    @Test
    fun `flat face up is zero tilt`() {
        val t = TiltMath.fromGravity(0f, 0f, g)!!
        assertEquals(0f, t.x, 1e-4f)
        assertEquals(0f, t.y, 1e-4f)
        assertEquals(0f, t.total, 1e-4f)
    }

    @Test
    fun `raising the right edge gives positive x`() {
        val a = rad(10.0)
        val t = TiltMath.fromGravity((g * sin(a)).toFloat(), 0f, (g * cos(a)).toFloat())!!
        assertEquals(10f, t.x, 1e-3f)
        assertEquals(0f, t.y, 1e-3f)
        assertEquals(10f, t.total, 1e-3f)
    }

    @Test
    fun `raising the top edge gives positive y`() {
        val a = rad(3.0)
        val t = TiltMath.fromGravity(0f, (g * sin(a)).toFloat(), (g * cos(a)).toFloat())!!
        assertEquals(0f, t.x, 1e-3f)
        assertEquals(3f, t.y, 1e-3f)
        assertEquals(3f, t.total, 1e-3f)
    }

    @Test
    fun `lowering the right edge gives negative x`() {
        val a = rad(-0.4)
        val t = TiltMath.fromGravity((g * sin(a)).toFloat(), 0f, (g * cos(a)).toFloat())!!
        assertEquals(-0.4f, t.x, 1e-3f)
        assertEquals(0.4f, t.total, 1e-3f)
    }

    @Test
    fun `total combines both axes`() {
        // 两轴各约 3°：总倾角约 4.24°
        val t = TiltMath.fromGravity(0.5135f, 0.5135f, 9.7830f)!!
        assertEquals(3f, t.x, 0.02f)
        assertEquals(3f, t.y, 0.02f)
        assertEquals(4.24f, t.total, 0.02f)
    }

    @Test
    fun `upright and face down`() {
        assertEquals(90f, TiltMath.fromGravity(0f, g, 0f)!!.total, 1e-3f)
        assertEquals(90f, TiltMath.fromGravity(0f, g, 0f)!!.y, 1e-3f)
        assertEquals(180f, TiltMath.fromGravity(0f, 0f, -g)!!.total, 1e-3f)
    }

    @Test
    fun `result does not depend on units`() {
        val a = TiltMath.fromGravity(1f, 2f, 9f)!!
        val b = TiltMath.fromGravity(0.1f, 0.2f, 0.9f)!!
        assertEquals(a.x, b.x, 1e-4f)
        assertEquals(a.total, b.total, 1e-4f)
    }

    @Test
    fun `zero vector has no tilt`() {
        assertNull(TiltMath.fromGravity(0f, 0f, 0f))
        assertNull(TiltMath.fromGravity(floatArrayOf(1f, 2f)))
        assertNotNull(TiltMath.fromGravity(floatArrayOf(0f, 0f, 9.8f, 123f)))
    }
}
