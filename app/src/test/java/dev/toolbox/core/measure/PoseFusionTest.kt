package dev.toolbox.core.measure

import java.util.Random
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PoseFusionTest {

    /** 一部假手机：按给定的转速真的转，读数里加上噪声、零偏和手的推力，200 Hz 喂给 [fusion]。 */
    private class Phone(val fusion: PoseFusion = PoseFusion(), var truth: Rotation = Rotation.IDENTITY, val gyroscope: Boolean = true) {
        private val random = Random(7)
        var nanos = 1_000_000_000L
        var gyroBias = 0.0
        var noise = 0.02
        lateinit var pose: Pose
        val poses = mutableListOf<Pose>()

        fun move(seconds: Double, push: (Double) -> Vector = { Vector(0.0, 0.0, 0.0) }, turn: (Double) -> Vector = { Vector(0.0, 0.0, 0.0) }) {
            val steps = Math.round(seconds * 200).toInt()
            for (i in 1..steps) {
                val t = i / 200.0
                nanos += STEP
                val w = turn(t)
                truth = (truth * Rotation.ofVector(w * (STEP / 1e9))).normalized()
                val a = truth.up() * 9.81 + push(t)
                fusion.accelerometer(noisy(a.x, noise), noisy(a.y, noise), noisy(a.z, noise), nanos)?.let(::keep)
                if (gyroscope) {
                    fusion.gyroscope(noisy(w.x + gyroBias, 0.001), noisy(w.y + gyroBias, 0.001), noisy(w.z + gyroBias, 0.001), nanos)?.let(::keep)
                }
            }
        }

        private fun keep(p: Pose) {
            pose = p
            poses += p
        }

        private fun noisy(v: Double, sigma: Double) = (v + random.nextGaussian() * sigma).toFloat()

        /** 算出来的「上」和真的差多少度。 */
        fun error(): Double = Math.toDegrees(acos(pose.rotation.up().dot(truth.up()).coerceIn(-1.0, 1.0)))
    }

    private fun deg(x: Double = 0.0, y: Double = 0.0, z: Double = 0.0) = Vector(Math.toRadians(x), Math.toRadians(y), Math.toRadians(z))

    @Test
    fun `starts where the accelerometer points`() {
        val phone = Phone(truth = Rotation.ofVector(deg(x = 20.0, y = -10.0)))
        phone.move(0.5)
        assertTrue(phone.error() < 0.1)
    }

    @Test
    fun `comes back to the same reading after being handled`() {
        val phone = Phone().apply { gyroBias = 0.003 }
        phone.move(2.0)
        val zero = phone.pose.rotation.up()
        val put = phone.truth
        repeat(5) {
            // 拿起来乱晃、手还在推，再放回原处
            phone.move(1.5, push = { t -> Vector(4 * sin(11 * t), 5 * sin(17 * t), 6 * sin(9 * t)) }) { t ->
                deg(x = 120 * sin(6 * t), y = 90 * sin(8 * t), z = 60 * sin(4 * t))
            }
            val back = (phone.truth.inverse() * put).toVector()
            phone.move(0.5) { back * 2.0 }
        }
        // 放下 0.7 秒以后就该是原来的数
        phone.move(0.7)
        val off = Math.toDegrees(acos(phone.pose.rotation.up().dot(zero).coerceIn(-1.0, 1.0)))
        assertTrue("$off", off < 0.1)
    }

    @Test
    fun `pushing the phone around does not tilt it`() {
        val phone = Phone()
        phone.move(1.0)
        // 平着来回推，加速度到 3 m/s²：光看加速度计会以为歪了 17°
        phone.move(3.0, push = { t -> Vector(3 * sin(12 * t), 0.0, 0.0) }) { deg(z = 5.0) }
        assertTrue("${phone.error()}", phone.error() < 1.0)
    }

    @Test
    fun `a steady turn moves evenly between frames`() {
        val phone = Phone().apply { noise = 0.0 }
        phone.move(1.0)
        phone.poses.clear()
        val from = phone.nanos
        phone.move(1.0) { deg(x = 20.0) }
        // 界面每秒拿到 60 份，按 120 Hz 画：每一帧挪得差不多一样多
        val drawn = (30..110).map { frame ->
            val now = from + frame * 1_000_000_000L / 120
            val beat = from + (frame / 2) * 2 * 1_000_000_000L / 120
            val held = phone.poses.last { it.isBefore(beat) }
            Math.toDegrees(kotlin.math.asin(held.at(now).up().y))
        }
        val steps = drawn.zipWithNext { a, b -> b - a }
        val even = 20.0 / 120
        assertTrue("${steps.min()}..${steps.max()}", steps.all { abs(it - even) < even * 0.15 })
    }

    private fun Pose.isBefore(nanos: Long) = isSettled(nanos + 30_000_000L)

    @Test
    fun `only the turn about the chosen axis counts`() {
        val phone = Phone()
        phone.move(1.0)
        val from = phone.pose.rotation
        phone.move(1.0) { deg(z = 90.0) }
        // 拿起来歪 50°、再放平
        phone.move(0.5) { deg(x = 100.0) }
        assertEquals(90f, Rotation.turnDegrees(from, phone.pose.rotation, TurnAxis.Z), 3f)
        phone.move(0.5) { deg(x = -100.0) }
        phone.move(1.0)
        assertEquals(90f, Rotation.turnDegrees(from, phone.pose.rotation, TurnAxis.Z), 0.5f)
        phone.move(2.0) { deg(z = -90.0) }
        phone.move(1.0)
        assertEquals(-90f, Rotation.turnDegrees(from, phone.pose.rotation, TurnAxis.Z), 0.5f)
    }

    @Test
    fun `an upright phone can turn about each of its own axes`() {
        for (axis in TurnAxis.entries) {
            val phone = Phone(truth = Rotation.ofVector(deg(x = 90.0)))
            phone.move(1.0)
            val from = phone.pose.rotation
            phone.move(1.0) { deg(axis.direction.x * 60, axis.direction.y * 60, axis.direction.z * 60) }
            phone.move(1.0)
            for (other in TurnAxis.entries) {
                assertEquals("$axis $other", if (other == axis) 60f else 0f, Rotation.turnDegrees(from, phone.pose.rotation, other), 0.6f)
            }
        }
    }

    @Test
    fun `resting learns the bias so the turn does not creep`() {
        val phone = Phone().apply { gyroBias = 0.0026 }
        phone.move(1.5)
        val from = phone.pose.rotation
        phone.move(20.0)
        assertEquals(0f, Rotation.turnDegrees(from, phone.pose.rotation, TurnAxis.Z), 0.1f)
    }

    @Test
    fun `a slow steady turn is not mistaken for bias`() {
        val phone = Phone()
        phone.move(1.0)
        val from = phone.pose.rotation
        phone.move(10.0) { deg(z = 0.5) }
        assertEquals(5f, Rotation.turnDegrees(from, phone.pose.rotation, TurnAxis.Z), 0.2f)
    }

    @Test
    fun `a short gap is bridged, a long one starts over`() {
        val phone = Phone()
        phone.move(1.0)
        phone.move(0.5) { deg(z = 60.0) }
        val before = phone.pose
        phone.nanos += 400_000_000L
        phone.move(0.5)
        assertEquals(before.generation, phone.pose.generation)
        phone.nanos += 2_000_000_000L
        phone.move(0.5)
        assertEquals(before.generation + 1, phone.pose.generation)
        assertEquals(0f, Rotation.turnDegrees(Rotation.IDENTITY, phone.pose.rotation, TurnAxis.Z), 0.5f)
    }

    @Test
    fun `works from the accelerometer alone`() {
        val phone = Phone(PoseFusion(hasGyroscope = false), gyroscope = false)
        phone.move(0.5)
        phone.move(1.0) { deg(y = 25.0) }
        phone.move(1.0)
        assertTrue("${phone.error()}", phone.error() < 0.2)
        assertTrue(phone.pose.still)
    }

    @Test
    fun `free fall and repeated readings are skipped`() {
        val fusion = PoseFusion()
        assertNull(fusion.accelerometer(0f, 0f, 0.1f, 1))
        assertNull(fusion.gyroscope(0f, 0f, 0f, 2))
        fusion.accelerometer(0f, 0f, 9.8f, 3)
        fusion.gyroscope(0f, 0f, 0f, 4)
        assertNull(fusion.gyroscope(0f, 0f, 9f, 4))
    }

    private companion object {
        const val STEP = 5_000_000L
    }
}
