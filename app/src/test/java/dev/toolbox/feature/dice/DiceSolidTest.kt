package dev.toolbox.feature.dice

import kotlin.math.abs
import kotlin.math.acos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiceSolidTest {
    private val solids = SolidShape.entries.map(Solid::of)

    @Test
    fun `every solid has the right number of faces and vertices`() {
        val vertices = mapOf(
            SolidShape.D4 to 4, SolidShape.D6 to 8, SolidShape.D8 to 6,
            SolidShape.D10 to 12, SolidShape.D12 to 20, SolidShape.D20 to 12,
            SolidShape.D100 to 196,
        )
        for (s in solids) {
            assertEquals(s.shape.name, s.shape.faces, s.faces.size)
            assertEquals(s.shape.name, vertices[s.shape], s.vertices.size)
            // 欧拉公式：每条棱被两个面共用
            assertEquals(s.shape.name, 2, s.vertices.size + s.faces.size - s.faces.sumOf { it.corners.size } / 2)
            assertEquals(s.shape.name, s.faces.sumOf { it.corners.size } / 2, s.edges.size)
        }
    }

    @Test
    fun `numbers are used once and opposite faces add up`() {
        for (s in solids.filter { it.shape != SolidShape.D4 }) {
            assertEquals((1..s.shape.faces).toSet(), s.faces.map { it.marks.single().number }.toSet())
            for (f in s.faces) {
                val opposite = s.faces.single { (it.normal dot f.normal) < -0.999f }
                assertEquals(s.shape.name, s.shape.faces + 1, f.marks[0].number + opposite.marks[0].number)
            }
        }
    }

    @Test
    fun `a four sided die shows the same number around each corner`() {
        val s = Solid.of(SolidShape.D4)
        for (number in 1..4) {
            val at = s.faces.flatMap { it.marks }.filter { it.number == number }
            assertEquals(3, at.size)
            assertTrue(at.all { m -> s.vertices.indices.minBy { (s.vertices[it] - m.at).length } == number - 1 })
        }
    }

    @Test
    fun `resting pose puts the number on top and upright`() {
        for (s in solids) for (number in 1..s.shape.faces) for (yaw in listOf(-0.4f, 0f, 0.3f)) {
            val pose = s.rest(number, yaw)
            assertEquals("${s.shape} $number", number, numberUp(s, pose))
            // 底面平贴桌面：最低的几个点一样高
            val z = s.vertices.map { (pose * it).z }.sorted()
            assertEquals("${s.shape} $number", z[0], z[2], 1e-3f)
            if (s.shape == SolidShape.D4) continue
            val up = pose * s.faces.first { it.marks[0].number == number }.marks[0].up
            val tilt = acos(up.y.coerceIn(-1f, 1f))
            assertEquals("${s.shape} $number", abs(yaw), tilt, 1e-2f)
        }
    }

    @Test
    fun `a hundred faces are spread evenly`() {
        val normals = Solid.of(SolidShape.D100).faces.map { it.normal }
        for (n in normals) {
            val nearest = normals.filter { it !== n }.maxOf { it dot n }
            // 停稳时旁边的面都不到写数的门槛（0.95）
            assertTrue("$nearest", nearest in 0.93f..0.944f)
        }
    }

    @Test
    fun `quaternions compose and split`() {
        val a = Quat.turn(Vec3(1f, 2f, 3f).unit(), 0.7f)
        val b = Quat.turn(Vec3.Y, -1.1f)
        val v = Vec3(0.3f, -0.2f, 0.9f)
        assertTrue(((a * b) * v - a * (b * v)).length < 1e-5f)
        assertTrue((a.part(0.5f) * (a.part(0.5f) * v) - a * v).length < 1e-5f)
        assertTrue((a.inverse() * (a * v) - v).length < 1e-5f)
    }
}

/** 这个姿势下朝上的是几点：四面骰看顶上的尖，别的看朝上的面。 */
private fun numberUp(s: Solid, pose: Quat): Int =
    if (s.shape == SolidShape.D4) {
        s.vertices.indices.maxBy { (pose * s.vertices[it]).z } + 1
    } else {
        s.faces.maxBy { (pose * it.normal).z }.marks.single().number
    }
