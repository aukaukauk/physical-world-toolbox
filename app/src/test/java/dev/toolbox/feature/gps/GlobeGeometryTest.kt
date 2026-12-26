package dev.toolbox.feature.gps

import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.hypot
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobeGeometryTest {

    private val land = WorldLand.decode(
        listOf("src/main/res/raw/world_land.bin", "app/src/main/res/raw/world_land.bin").map(::File).first { it.exists() }.readBytes(),
    )

    /** 记下线段，按奇偶规则判断一点在不在里面。 */
    private class Recorder : GlobeSink {
        val segments = ArrayList<FloatArray>()
        private var sx = 0f
        private var sy = 0f
        private var x = 0f
        private var y = 0f
        override fun moveTo(x: Float, y: Float) { sx = x; sy = y; this.x = x; this.y = y }
        override fun lineTo(x: Float, y: Float) { segments += floatArrayOf(this.x, this.y, x, y); this.x = x; this.y = y }
        override fun close() = lineTo(sx, sy)
        fun contains(px: Float, py: Float) = segments.count { (ax, ay, bx, by) ->
            (ay > py) != (by > py) && px < (bx - ax) * (py - ay) / (by - ay) + ax
        } % 2 == 1
    }

    @Test
    fun `well known places are on land or at sea`() {
        assertTrue(land.contains(39.9, 116.4))
        assertTrue(land.contains(23.7, 121.0))
        assertTrue(land.contains(19.2, 109.7))
        assertTrue(land.contains(-25.0, 134.0))
        assertTrue(land.contains(-88.0, 10.0))
        assertTrue(land.contains(67.0, -178.0))
        assertFalse(land.contains(0.0, -140.0))
        assertFalse(land.contains(30.0, -40.0))
        assertFalse(land.contains(89.0, 0.0))
        assertFalse(land.contains(24.5, 119.5))
        assertEquals(land.contains(39.9, 116.4), land.contains(39.9, 476.4))
    }

    @Test
    fun `the projected land agrees with the map from every side`() {
        val random = Random(7)
        val projector = GlobeProjector(land)
        var compared = 0
        var wrong = 0
        repeat(60) {
            val lat0 = Math.toDegrees(asin(random.nextDouble() * 2 - 1))
            val lon0 = random.nextDouble() * 360 - 180
            val view = GlobeView(lat0, lon0)
            val shape = Recorder().also { projector.land(view, it) }
            repeat(120) {
                val lat = Math.toDegrees(asin(random.nextDouble() * 2 - 1))
                val lon = random.nextDouble() * 360 - 180
                view.project(lat, lon).let { (x, y, depth) ->
                    if (depth > 0.15f) {
                        compared++
                        if (shape.contains(x, y) != land.contains(lat, lon)) wrong++
                    }
                }
            }
        }
        // 只允许紧贴海岸线的点因为取整落在另一边
        assertTrue("$wrong / $compared", compared > 2_000 && wrong <= compared / 200)
    }

    @Test
    fun `nothing is drawn outside the globe`() {
        val projector = GlobeProjector(land)
        for (lon in -180 until 180 step 20) {
            val view = GlobeView(24.0, lon.toDouble())
            val r = Recorder()
            projector.land(view, r)
            for (l in -60..60 step 30) GlobeProjector.line(view, GlobeLine.parallel(l.toDouble()), r)
            for (l in -180 until 180 step 30) GlobeProjector.line(view, GlobeLine.meridian(l.toDouble()), r)
            assertTrue(r.segments.all { (_, _, x, y) -> hypot(x, y) <= 1.0005f })
        }
    }

    @Test
    fun `north is up and east is right`() {
        val view = GlobeView(0.0, 100.0)
        view.project(30.0, 100.0).let { (x, y, depth) ->
            assertEquals(0f, x, 1e-5f)
            assertEquals(-0.5f, y, 1e-5f)
            assertEquals(sqrt(0.75f), depth, 1e-5f)
        }
        assertEquals(0.5f, view.project(0.0, 130.0)[0], 1e-5f)
        assertEquals(-1f, view.project(0.0, -80.0)[2], 1e-5f)
    }

    @Test
    fun `the globe turns the short way round`() {
        assertEquals(20.0, GlobeProjector.shortestDegrees(170.0, -170.0), 1e-9)
        assertEquals(-20.0, GlobeProjector.shortestDegrees(-170.0, 170.0), 1e-9)
        assertEquals(-30.0, GlobeProjector.shortestDegrees(750.0, 0.0), 1e-9)
        assertEquals(180.0, abs(GlobeProjector.shortestDegrees(0.0, 180.0)), 1e-9)
    }
}
