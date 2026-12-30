package dev.toolbox.feature.gps

import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 正在转的地球用的三角形：和停着时描的轮廓是同一块陆地，没有缝，不画到地球外面。 */
class GlobeMeshTest {

    private val land = WorldLand.decode(
        listOf("src/main/res/raw/world_land.bin", "app/src/main/res/raw/world_land.bin").map(::File).first { it.exists() }.readBytes(),
    )
    private val mesh = LandMesh.of(land)

    @Test
    fun aLineCanDisappearCompletelyThenReturnWithoutOldCorners() {
        val grid = GridTriangles(listOf(GlobeLine.parallel(30.0)))
        repeat(4) {
            grid.place(GlobeView(90.0, 0.0), OX, OY, R, WIDTH)
            assertEquals(grid.vertexCount, grid.used)
            assertEquals(120 * 18, grid.count)
            grid.place(GlobeView(-90.0, 0.0), OX, OY, R, WIDTH)
            assertEquals(0, grid.used)
            assertEquals(0, grid.count)
        }
    }

    /** 这一点涂得多实：所在的三角形按三个顶点的不透明度插值，几个叠在一起时取最实的。 */
    private fun GlobeTriangles.coverage(x: Float, y: Float): Float {
        var most = 0f
        for (k in 0 until count step 3) {
            val a = indices[k].toInt() and 0xFFFF
            val b = indices[k + 1].toInt() and 0xFFFF
            val c = indices[k + 2].toInt() and 0xFFFF
            val abx = positions[b * 2] - positions[a * 2]
            val aby = positions[b * 2 + 1] - positions[a * 2 + 1]
            val acx = positions[c * 2] - positions[a * 2]
            val acy = positions[c * 2 + 1] - positions[a * 2 + 1]
            val area = abx * acy - acx * aby
            if (area == 0f) continue
            val px = x - positions[a * 2]
            val py = y - positions[a * 2 + 1]
            val v = (px * acy - acx * py) / area
            val w = (abx * py - px * aby) / area
            val u = 1f - v - w
            if (u < 0f || v < 0f || w < 0f) continue
            most = maxOf(most, u * solid(a) + v * solid(b) + w * solid(c))
        }
        return most
    }

    private fun GlobeTriangles.solid(vertex: Int): Float = if (isSolid(vertex)) 1f else 0f

    /** 真正要画的那些顶点离地球中心最远多少。 */
    private fun GlobeTriangles.reach(ox: Float, oy: Float): Float = (0 until count).maxOf {
        val v = indices[it].toInt() and 0xFFFF
        hypot(positions[v * 2] - ox, positions[v * 2 + 1] - oy)
    }

    private fun randomView(random: Random) =
        GlobeView(Math.toDegrees(asin(random.nextDouble() * 2 - 1)), random.nextDouble() * 360 - 180)

    @Test
    fun `the turning land agrees with the map from every side`() {
        val random = Random(11)
        val shape = LandTriangles(mesh)
        var compared = 0
        var missing = 0
        var extra = 0
        repeat(60) {
            val view = randomView(random)
            shape.place(view, OX, OY, R)
            repeat(120) {
                val lat = Math.toDegrees(asin(random.nextDouble() * 2 - 1))
                val lon = random.nextDouble() * 360 - 180
                val (x, y, depth) = view.project(lat, lon)
                if (depth > 0.15f) {
                    compared++
                    val painted = shape.coverage(OX + x * R, OY + y * R) > 0.5f
                    val expected = land.contains(lat, lon)
                    if (expected && !painted) missing++
                    if (painted && !expected) extra++
                }
            }
        }
        // 只允许紧贴海岸线的点因为取整落在另一边
        assertTrue("missing $missing, extra $extra / $compared", compared > 2_000 && missing + extra <= compared / 200)
    }

    @Test
    fun `there are no seams inside a continent`() {
        // 正对亚洲内陆、非洲、南极：正中一大块全是陆地，每个像素都要涂满，格线上也一样
        val shape = LandTriangles(mesh)
        for ((lat, lon) in listOf(50.0 to 90.0, 20.0 to 15.0, -88.0 to 40.0)) {
            shape.place(GlobeView(lat, lon), OX, OY, R)
            for (dx in -12..12) for (dy in -12..12) {
                assertEquals("$lat $lon $dx $dy", 1f, shape.coverage(OX + dx + 0.37f, OY + dy + 0.13f), 1e-3f)
            }
        }
    }

    @Test
    fun `nothing is drawn outside the globe`() {
        val random = Random(5)
        val shape = LandTriangles(mesh)
        val grid = GridTriangles(lines)
        repeat(40) {
            val view = randomView(random)
            shape.place(view, OX, OY, R)
            assertTrue(shape.used in mesh.size until shape.vertexCount)
            for (k in 0 until shape.count) {
                val v = shape.indices[k].toInt() and 0xffff
                assertTrue(v < shape.used)
            }
            assertTrue(shape.reach(OX, OY) <= R + 1.01f)
            grid.place(view, OX, OY, R, WIDTH)
            assertTrue(grid.used in 1 until grid.vertexCount)
            assertEquals(0, grid.used % 4)
            for (k in 0 until grid.count) {
                val v = grid.indices[k].toInt() and 0xffff
                assertTrue(v < grid.used)
            }
            assertTrue(grid.reach(OX, OY) <= R + WIDTH / 2 + 1.01f)
        }
    }

    @Test
    fun `the coast can be followed both ways`() {
        for (i in 0 until mesh.coast) {
            val n = mesh.next[i]
            val p = mesh.previous[i]
            assertTrue(n >= 0 || p >= 0)
            if (n >= 0) assertEquals(i, mesh.previous[n])
            if (p >= 0) assertEquals(i, mesh.next[p])
        }
    }

    @Test
    fun `vertices and triangles fit the drawing call`() {
        // 顶点编号是 16 位的
        for (shape in listOf(LandTriangles(mesh), GridTriangles(lines))) {
            assertTrue("${shape.vertexCount}", shape.vertexCount <= 0xFFFF)
            shape.place(GlobeView(10.0, 20.0))
            assertTrue(shape.count > 0 && shape.count % 3 == 0 && shape.count <= shape.indices.size)
            assertTrue((0 until shape.count).all { (shape.indices[it].toInt() and 0xFFFF) < shape.vertexCount })
        }
    }

    private fun GlobeTriangles.place(view: GlobeView) = when (this) {
        is LandTriangles -> place(view, OX, OY, R)
        is GridTriangles -> place(view, OX, OY, R, WIDTH)
        else -> error("没有别的")
    }

    @Test
    fun `a grid line is as wide as asked`() {
        // 正对赤道上的一点：经过它的经线是正中一条竖线
        val grid = GridTriangles(listOf(GlobeLine.meridian(0.0)))
        grid.place(GlobeView(0.0, 0.0), OX, OY, R, WIDTH)
        val y = OY + 7.3f
        assertEquals(1f, grid.coverage(OX, y), 1e-3f)
        assertEquals(1f, grid.coverage(OX + WIDTH / 2 - 0.5f - 0.01f, y), 1e-2f)
        assertEquals(0.5f, grid.coverage(OX + WIDTH / 2, y), 1e-2f)
        assertEquals(0.5f, grid.coverage(OX - WIDTH / 2, y), 1e-2f)
        assertEquals(0f, grid.coverage(OX + WIDTH / 2 + 0.51f, y), 1e-3f)
        // 一头在南边、一头在北边，正好到地球边缘
        val used = (0 until grid.count).map { grid.positions[(grid.indices[it].toInt() and 0xFFFF) * 2 + 1] - OY }
        assertTrue(abs(used.max() - R) <= 0.51f && abs(used.min() + R) <= 0.51f)
    }

    private companion object {
        // 地球中心不在原点上，半径和页面上的差不多大
        const val OX = 211.5f
        const val OY = 340.25f
        const val R = 290f
        const val WIDTH = 3f

        val lines = (-60..60 step 30).map { GlobeLine.parallel(it.toDouble()) } +
            (-180 until 180 step 30).map { GlobeLine.meridian(it.toDouble()) }
    }
}
