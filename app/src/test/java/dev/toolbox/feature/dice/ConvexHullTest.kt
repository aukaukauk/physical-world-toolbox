package dev.toolbox.feature.dice

import kotlin.math.PI
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/** 影子的外形：和照着定义一步步算的完全一样，点的先后也一样。 */
class ConvexHullTest {
    private val hull = ConvexHull()

    private fun solve(points: List<Pair<Float, Float>>): List<Pair<Float, Float>> {
        hull.start()
        for ((x, y) in points) hull.add(x, y)
        return List(hull.solve()) { hull.x(it) to hull.y(it) }
    }

    /** 先按 x、再按 y 排好，正着走一遍、反着走一遍，往里拐的点都去掉。 */
    private fun byDefinition(points: List<Pair<Float, Float>>): List<Pair<Float, Float>> {
        fun chain(order: List<Pair<Float, Float>>): List<Pair<Float, Float>> {
            val out = ArrayList<Pair<Float, Float>>()
            for (p in order) {
                while (out.size >= 2) {
                    val (ax, ay) = out[out.size - 2]
                    val (bx, by) = out[out.size - 1]
                    if ((bx - ax) * (p.second - ay) - (by - ay) * (p.first - ax) > 0f) break
                    out.removeAt(out.lastIndex)
                }
                out += p
            }
            return out.dropLast(1)
        }
        val sorted = points.sortedWith(compareBy({ it.first }, { it.second }))
        return chain(sorted) + chain(sorted.reversed())
    }

    @Test
    fun `corners of a square without what is inside`() {
        val points = listOf(0f to 0f, 1f to 1f, -1f to 1f, 0.5f to -0.25f, 1f to -1f, -1f to -1f, 0f to 1f)
        assertEquals(listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to 1f), solve(points))
    }

    @Test
    fun `outlines of dice in any pose match the definition`() {
        val random = Random(11)
        fun axis() = Vec3(random.nextFloat() - 0.5f, random.nextFloat() - 0.5f, random.nextFloat() + 0.1f).unit()
        for (shape in SolidShape.entries) repeat(40) {
            val pose = Quat.turn(axis(), random.nextFloat() * 2 * PI.toFloat())
            // 有的在画面外面，坐标是负的
            val dx = random.nextFloat() * 400 - 200
            val dy = random.nextFloat() * 400 - 200
            val points = Solid.of(shape).vertices.map { v -> (pose * v).let { it.x * 90 + dx to it.y * 80 - it.z * 40 + dy } }
            assertEquals("$shape", byDefinition(points), solve(points))
        }
    }

    @Test
    fun `repeated points and points in a row match the definition`() {
        val random = Random(12)
        repeat(200) {
            val points = List(60) { random.nextInt(-3, 4).toFloat() to random.nextInt(-3, 4).toFloat() }
            assertEquals(byDefinition(points), solve(points))
        }
    }
}
