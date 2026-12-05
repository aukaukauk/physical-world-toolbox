package dev.toolbox.feature.elevator

import dev.toolbox.ui.haptics.HapticKind
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ElevatorMathTest {

    @Test
    fun `vertical component of a phone lying flat`() {
        assertEquals(10.3, ElevatorMath.vertical(0.0, 0.0, 10.3, 0.0, 0.0, 1.0)!!, 1e-9)
    }

    @Test
    fun `vertical component does not change when the phone is tilted 30 degrees`() {
        val tilt = Math.toRadians(30.0)
        // 「上」在手机坐标里的方向；重力读数的大小故意给得不一样，只用方向
        val ux = 0.0
        val uy = sin(tilt)
        val uz = cos(tilt)
        val vertical = 9.81 + 0.5
        // 竖直分量 + 一个和「上」垂直的水平分量
        val ax = 1.0 + vertical * ux
        val ay = vertical * uy
        val az = vertical * uz
        val p = ElevatorMath.vertical(ax, ay, az, ux * 9.6, uy * 9.6, uz * 9.6)!!
        assertEquals(vertical, p, 1e-4)
    }

    @Test
    fun `vertical needs a usable up direction`() {
        assertNull(ElevatorMath.vertical(0.0, 0.0, 9.8, 0.0, 0.0, 0.0))
        assertNull(ElevatorMath.vertical(0.0, 0.0, 9.8, Double.NaN, 0.0, 1.0))
    }

    @Test
    fun `trapezoid integration of a ramp is exact`() {
        val t = DoubleArray(11) { it * 0.1 }
        val y = DoubleArray(11) { 2 * t[it] }
        assertEquals(1.0, ElevatorMath.integrate(t, y).last(), 1e-12)
    }

    @Test
    fun `a clean ride gives top speed and height`() {
        val ride = SyntheticRide()
        val (t, a) = ride.sample()
        val r = ElevatorMath.analyze(t, a, sign = 1, baroHeight = null)
        assertEquals(1.75, r.maxSpeed, 0.02)
        assertEquals(30.0, r.height, 0.2)
        assertEquals(30.0, r.heightAccel, 0.2)
        assertEquals(RideQuality.ACCEL_ONLY, r.quality)
        assertEquals(0.8, r.startAccel, 0.02)
        assertEquals(0.8, r.brakeAccel, 0.02)
    }

    @Test
    fun `a constant bias is removed by the zero velocity correction`() {
        val (t, a) = SyntheticRide().sample(bias = 0.1)
        val r = ElevatorMath.analyze(t, a, sign = 1, baroHeight = null)
        assertEquals(1.75, r.maxSpeed, 0.02)
        assertEquals(30.0, r.height, 0.2)
    }

    @Test
    fun `bias and drift without a barometer leave a height error of metres`() {
        val (t, a) = SyntheticRide(pre = 5.0, post = 5.0).sample(bias = 0.03, drift = 0.002)
        val r = ElevatorMath.analyze(t, a, sign = 1, baroHeight = null)
        assertEquals(RideQuality.ACCEL_ONLY, r.quality)
        assertTrue("高度误差 ${r.height - 30}", abs(r.height - 30.0) > 2.0)
    }

    @Test
    fun `barometer height difference removes the drift`() {
        val (t, a) = SyntheticRide(pre = 5.0, post = 5.0).sample(bias = 0.03, drift = 0.002)
        val r = ElevatorMath.analyze(t, a, sign = 1, baroHeight = 30.3)
        assertEquals(RideQuality.FUSED, r.quality)
        assertEquals(1.75, r.maxSpeed, 0.05)
        assertEquals(30.3, r.height, 1e-9)
        assertEquals(0.0, r.speed.last(), 1e-6)
    }

    @Test
    fun `barometer far from the accelerometer is not fused`() {
        val (t, a) = SyntheticRide(pre = 5.0, post = 5.0).sample(bias = 0.03, drift = 0.002)
        val r = ElevatorMath.analyze(t, a, sign = 1, baroHeight = 80.0)
        assertEquals(RideQuality.MISMATCH, r.quality)
        assertEquals(r.heightAccel, r.height, 1e-9)
    }

    @Test
    fun `a ride down is the mirror image`() {
        val (t, a) = SyntheticRide(sign = -1).sample(bias = -0.05)
        val r = ElevatorMath.analyze(t, a, sign = -1, baroHeight = -30.0)
        assertEquals(RideQuality.FUSED, r.quality)
        assertEquals(1.75, r.maxSpeed, 0.02)
        assertEquals(-30.0, r.height, 1e-9)
        assertEquals(0.8, r.startAccel, 0.02)
        assertEquals(0.8, r.brakeAccel, 0.02)
    }

    @Test
    fun `drift correction keeps end speed at zero and hits the target height`() {
        val (t, raw) = SyntheticRide().sample(bias = 0.02, drift = 0.003)
        val bias = ElevatorMath.zeroVelocityBias(t, raw)
        val a1 = DoubleArray(raw.size) { raw[it] - bias }
        assertEquals(0.0, ElevatorMath.integrate(t, a1).last(), 1e-6)
        val c = ElevatorMath.driftForHeight(t, a1, 31.0)
        val a2 = ElevatorMath.removeDrift(t, a1, c)
        val v = ElevatorMath.integrate(t, a2)
        assertEquals(0.0, v.last(), 1e-6)
        assertEquals(31.0, ElevatorMath.integrate(t, v).last(), 1e-3)
    }

    @Test
    fun `drift on uneven sample spacing still hits the target`() {
        val t = doubleArrayOf(0.0, 0.01, 0.05, 0.2, 0.21, 0.5, 0.9, 1.0, 1.4, 2.0)
        val a = DoubleArray(t.size) { 0.3 - 0.1 * t[it] }
        val bias = ElevatorMath.zeroVelocityBias(t, a)
        val a1 = DoubleArray(a.size) { a[it] - bias }
        val a2 = ElevatorMath.removeDrift(t, a1, ElevatorMath.driftForHeight(t, a1, 0.25))
        val v = ElevatorMath.integrate(t, a2)
        assertEquals(0.0, v.last(), 1e-9)
        assertEquals(0.25, ElevatorMath.integrate(t, v).last(), 1e-9)
    }

    @Test
    fun `short or small rides are vetoed`() {
        assertTrue(ElevatorMath.isVetoed(1.4, 10.0))
        assertTrue(ElevatorMath.isVetoed(5.0, 1.0))
        assertTrue(ElevatorMath.isVetoed(5.0, -1.2))
        assertFalse(ElevatorMath.isVetoed(5.0, -3.0))
    }

    @Test
    fun `floors follow the floor height`() {
        assertEquals(10, ElevatorMath.floors(30.3, 30))
        assertEquals(10, ElevatorMath.floors(-30.3, 30))
        assertEquals(9, ElevatorMath.floors(30.3, 35))
        assertEquals(0, ElevatorMath.floors(30.3, 0))
    }

    @Test
    fun `floor height steps stay within range`() {
        assertEquals(31, ElevatorMath.stepFloor(30, 1))
        assertEquals(25, ElevatorMath.stepFloor(25, -1))
        assertEquals(50, ElevatorMath.stepFloor(50, 1))
    }

    @Test
    fun `formats`() {
        assertEquals("1.75", ElevatorMath.formatSpeed(1.746))
        assertEquals("0.00", ElevatorMath.formatSpeed(0.004))
        assertEquals("0.00", ElevatorMath.formatSpeed(-0.004))
        assertEquals("−1.20", ElevatorMath.formatSpeed(-1.2))
        assertEquals("+30.3", ElevatorMath.formatHeight(30.3))
        assertEquals("−12.0", ElevatorMath.formatHeight(-12.04))
        assertEquals("0.0", ElevatorMath.formatHeight(-0.04))
        assertEquals("12.4", ElevatorMath.formatDistance(-12.4))
        assertEquals("19.3", ElevatorMath.formatSeconds(19.26))
        assertEquals("3.0", ElevatorMath.formatFloorHeight(30))
        assertEquals("0.82", ElevatorMath.formatAccel(0.817))
    }

    @Test
    fun `moving average over a window`() {
        val t = DoubleArray(5) { it * 0.25 }
        val y = doubleArrayOf(0.0, 0.0, 4.0, 0.0, 0.0)
        val m = ElevatorMath.movingAverage(t, y, 0.5)
        assertEquals(4.0 / 3, m[2], 1e-12)
        assertEquals(4.0 / 3, m[1], 1e-12)
        assertEquals(0.0, m[0], 1e-12)
    }

    @Test
    fun `result haptic only when a ride finishes`() {
        assertEquals(HapticKind.CONFIRM, resultHaptic(ElevatorPhase.MOVING, ElevatorPhase.RESULT))
        assertNull(resultHaptic(ElevatorPhase.MOVING, ElevatorPhase.ARMED))
        assertNull(resultHaptic(ElevatorPhase.MOVING, ElevatorPhase.IDLE))
        assertNull(resultHaptic(ElevatorPhase.IDLE, ElevatorPhase.CALIBRATING))
        assertNull(resultHaptic(ElevatorPhase.RESULT, ElevatorPhase.CALIBRATING))
    }
}
