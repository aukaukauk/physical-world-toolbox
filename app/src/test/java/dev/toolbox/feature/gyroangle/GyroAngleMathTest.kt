package dev.toolbox.feature.gyroangle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GyroAngleMathTest {

    @Test
    fun fusedStepAndJointReadingKeepEveryComponent() {
        val rng = kotlin.random.Random(617)
        var from = Rotation.IDENTITY
        var to = from
        repeat(24_000) { i ->
            val size = when (i % 8) {
                0 -> 0.0
                1 -> 1e-14
                2 -> Math.PI
                else -> 0.01
            }
            val x = size * rng.nextDouble(-1.0, 1.0)
            val y = size * rng.nextDouble(-1.0, 1.0)
            val z = size * rng.nextDouble(-1.0, 1.0)
            if (i % 49 == 0) from = to
            val reference = (to * Rotation.ofVector(x, y, z)).normalized()
            to = to.advance(x, y, z)
            assertEquals(reference.w.toRawBits(), to.w.toRawBits())
            assertEquals(reference.x.toRawBits(), to.x.toRawBits())
            assertEquals(reference.y.toRawBits(), to.y.toRawBits())
            assertEquals(reference.z.toRawBits(), to.z.toRawBits())
            GyroAngleMath.reading(from, to) { value, clockwise ->
                assertEquals(GyroAngleMath.angleDegrees(from, to).toRawBits(), value.toRawBits())
                assertEquals(GyroAngleMath.isClockwise(from, to), clockwise)
                assertEquals(GyroAngleMath.isClockwise(from, to, value), value != 0f && clockwise)
            }
        }
    }

    private val stepNanos = 16_666_667L

    /**
     * 按 60 Hz 喂 [seconds] 秒同一个转速（度每秒），返回最后的朝向和时间。
     * [from] 为 null 时是头一段，先喂 0 时刻的那一条；接着喂时传上一段结束的时间。
     * 积分取相邻两条的平均，所以转速变了的那一步按两个转速的平均算。
     */
    private fun GyroIntegrator.turn(
        seconds: Double,
        x: Double = 0.0,
        y: Double = 0.0,
        z: Double = 0.0,
        from: Long? = null,
        jitter: Double = 0.0,
    ): Pair<GyroPose, Long> {
        var t = from ?: 0L
        var pose = if (from == null) step(rad(x), rad(y), rad(z), t) else null
        val steps = Math.round(seconds * 60).toInt()
        for (i in 1..steps) {
            t += stepNanos
            // 抖动：一正一负，平均为 0
            val j = if (i % 2 == 0) jitter else -jitter
            pose = step(rad(x + j), rad(y - j), rad(z + j), t)
        }
        return pose!! to t
    }

    private fun rad(degreesPerSecond: Double) = Math.toRadians(degreesPerSecond).toFloat()

    private fun angle(pose: GyroPose, from: Rotation = Rotation.IDENTITY) = GyroAngleMath.angleDegrees(from, pose.rotation)

    @Test
    fun `turning about the screen normal adds up to the angle`() {
        val (pose, _) = GyroIntegrator().turn(seconds = 1.0, z = 90.0)
        assertEquals(90f, angle(pose), 0.01f)
        assertFalse(GyroAngleMath.isClockwise(Rotation.IDENTITY, pose.rotation))
        val (back, _) = GyroIntegrator().turn(seconds = 0.5, z = -75.0)
        assertEquals(37.5f, angle(back), 0.01f)
        assertTrue(GyroAngleMath.isClockwise(Rotation.IDENTITY, back.rotation))
    }

    @Test
    fun `any axis counts`() {
        val (lifted, _) = GyroIntegrator().turn(seconds = 2.0, x = 30.0)
        assertEquals(60f, angle(lifted), 0.01f)
        // 掀起来没有顺逆可言，按逆时针画
        assertFalse(GyroAngleMath.isClockwise(Rotation.IDENTITY, lifted.rotation))
        val (rolled, _) = GyroIntegrator().turn(seconds = 1.0, y = -45.0)
        assertEquals(45f, angle(rolled), 0.01f)
        assertFalse(GyroAngleMath.isClockwise(Rotation.IDENTITY, rolled.rotation))
    }

    @Test
    fun `a direction is only told once the angle shows`() {
        // 停着时多转、少转的那一点点，方向全是噪声
        val (pose, _) = GyroIntegrator().turn(seconds = 0.5, z = -0.05, jitter = 0.5)
        assertTrue(angle(pose) < 0.05f)
        assertFalse(GyroAngleMath.isClockwise(Rotation.IDENTITY, pose.rotation, shown = 0f))
        val (turned, _) = GyroIntegrator().turn(seconds = 0.5, z = -75.0)
        assertTrue(GyroAngleMath.isClockwise(Rotation.IDENTITY, turned.rotation, shown = 37.5f))
    }

    @Test
    fun `past half a turn the angle comes back down`() {
        val (pose, _) = GyroIntegrator().turn(seconds = 2.0, z = 100.0)
        assertEquals(160f, angle(pose), 0.02f)
        // 逆时针转了 200°，看上去就是顺时针 160°
        assertTrue(GyroAngleMath.isClockwise(Rotation.IDENTITY, pose.rotation))
        val (full, _) = GyroIntegrator().turn(seconds = 4.0, z = 90.0)
        assertEquals(0f, angle(full), 0.02f)
    }

    @Test
    fun `lifting the phone and putting it back does not change the angle`() {
        val gyro = GyroIntegrator()
        var t = gyro.turn(seconds = 1.0, z = 30.0).second
        t = gyro.turn(seconds = 0.2, from = t).second
        // 拿起来（绕 X 掀 40°）、停一下、再放回去
        t = gyro.turn(seconds = 1.0, x = 40.0, from = t).second
        t = gyro.turn(seconds = 0.2, from = t).second
        t = gyro.turn(seconds = 1.0, x = -40.0, from = t).second
        val pose = gyro.turn(seconds = 0.2, from = t).first
        // 30°/s 转 1 秒再停下：停下的那一步按 15°/s 算，多 0.25°
        assertEquals(30.25f, angle(pose), 0.01f)
        assertFalse(GyroAngleMath.isClockwise(Rotation.IDENTITY, pose.rotation))
    }

    @Test
    fun `angle is measured from the zero point`() {
        val gyro = GyroIntegrator()
        val (zero, t) = gyro.turn(seconds = 1.0, z = 40.0)
        val (pose, _) = gyro.turn(seconds = 1.5, z = 40.0, from = t)
        assertEquals(60f, angle(pose, from = zero.rotation), 0.01f)
        assertEquals(zero.generation, pose.generation)
    }

    @Test
    fun `resting still learns the bias`() {
        // 零偏 0.15°/s，不处理的话 20 秒漂 3°
        val gyro = GyroIntegrator()
        val (zero, t) = gyro.turn(seconds = 1.0, z = 0.15)
        val (pose, _) = gyro.turn(seconds = 20.0, z = 0.15, from = t)
        assertEquals(0f, angle(pose, from = zero.rotation), 0.05f)
    }

    @Test
    fun `bias is taken off while turning`() {
        val gyro = GyroIntegrator()
        // 先停一秒学到零偏，再带着同样的零偏转 2 秒
        val (zero, t) = gyro.turn(seconds = 1.0, z = 0.15)
        val (pose, _) = gyro.turn(seconds = 2.0, z = 45.15, from = t)
        // 起步的那一步按一半转速算：119 步 0.75° 加半步 0.375°
        assertEquals(89.625f, angle(pose, from = zero.rotation), 0.02f)
    }

    @Test
    fun `a slow steady turn is not mistaken for bias`() {
        // 0.5°/s 转 10 秒：比零偏的上限大，一度不少
        val (pose, _) = GyroIntegrator().turn(seconds = 10.0, z = 0.5)
        assertEquals(5f, angle(pose), 0.02f)
    }

    @Test
    fun `a shaking hand never sets the bias`() {
        // 平均 0.15°/s，但每条读数来回抖 1°/s：不算停稳，照实积分
        val (pose, _) = GyroIntegrator().turn(seconds = 10.0, z = 0.15, jitter = 1.0)
        assertEquals(1.5f, angle(pose), 0.1f)
    }

    @Test
    fun `a gap starts over`() {
        val gyro = GyroIntegrator()
        val (before, t) = gyro.turn(seconds = 1.0, z = 50.0)
        assertEquals(1, before.generation)
        // 断了一秒：朝向从头算
        val after = gyro.step(0f, 0f, rad(50.0), t + 1_000_000_000L)
        assertEquals(2, after.generation)
        assertEquals(0f, angle(after), 0f)
        val (later, _) = gyro.turn(seconds = 1.0, z = 50.0, from = t + 1_000_000_000L)
        assertEquals(2, later.generation)
        assertEquals(50f, angle(later), 0.01f)
    }

    @Test
    fun `repeated timestamps are skipped`() {
        val gyro = GyroIntegrator()
        val (pose, t) = gyro.turn(seconds = 1.0, z = 20.0)
        val again = gyro.step(0f, 0f, rad(500.0), t)
        assertEquals(angle(pose), angle(again), 0f)
        assertEquals(pose.generation, again.generation)
        // 重复的那条不改上一条的转速
        val next = gyro.step(0f, 0f, rad(20.0), t + stepNanos)
        assertEquals(20f + 20f / 60f, angle(next), 0.01f)
    }

    @Test
    fun `supplement, half and format`() {
        assertEquals(142.6f, GyroAngleMath.supplement(37.4f), 1e-4f)
        assertEquals(18.7f, GyroAngleMath.half(37.4f), 1e-4f)
        assertEquals("37.4", GyroAngleMath.format(37.42f))
        assertEquals("0.0", GyroAngleMath.format(0f))
        assertEquals("180.0", GyroAngleMath.format(180f))
        assertEquals("—", GyroAngleMath.format(null))
        assertEquals("—", GyroAngleMath.format(Float.NaN))
    }
}
