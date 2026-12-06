package dev.toolbox.feature.pdr

import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.feature.track.LocalPoint
import dev.toolbox.feature.track.TrackMath
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdrMathTest {

    /** 四元数 (x, y, z, w)。 */
    private data class Quat(val x: Double, val y: Double, val z: Double, val w: Double) {
        operator fun times(o: Quat) = Quat(
            w * o.x + x * o.w + y * o.z - z * o.y,
            w * o.y - x * o.z + y * o.w + z * o.x,
            w * o.z + x * o.y - y * o.x + z * o.w,
            w * o.w - x * o.x - y * o.y - z * o.z,
        )

        fun values() = floatArrayOf(x.toFloat(), y.toFloat(), z.toFloat(), w.toFloat())
    }

    /** 平放、顶边朝方位角 [azimuth]：绕竖直轴转 −azimuth。 */
    private fun yaw(azimuth: Double): Quat {
        val half = Math.toRadians(-azimuth) / 2
        return Quat(0.0, 0.0, sin(half), cos(half))
    }

    /** 绕机身横轴把顶边抬起 [degrees]。 */
    private fun pitch(degrees: Double): Quat {
        val half = Math.toRadians(degrees) / 2
        return Quat(sin(half), 0.0, 0.0, cos(half))
    }

    private fun assertAngle(expected: Double, actual: Float?, tolerance: Double) {
        assertNotNull(actual)
        val diff = PdrMath.angleBetween(expected, actual!!.toDouble())
        assertTrue("期望 $expected，实际 $actual", diff <= tolerance)
    }

    @Test
    fun `flat with the top edge north gives zero`() {
        assertAngle(0.0, PdrMath.forwardHeading(floatArrayOf(0f, 0f, 0f, 1f)), 1e-4)
    }

    @Test
    fun `turning to face east gives ninety and matches the compass math`() {
        val values = yaw(90.0).values()
        assertAngle(90.0, PdrMath.forwardHeading(values), 1e-3)
        assertAngle(HeadingMath.fromRotationVector(values)!!.toDouble(), PdrMath.forwardHeading(values), 1e-3)
    }

    @Test
    fun `raising the phone toward north stays north on both branches`() {
        // 30° 只用顶边，60° 上下在两支混着取的一段中间，85° 只用背面
        for (angle in listOf(30.0, 59.9, 60.0, 60.1, 85.0)) {
            assertAngle(0.0, PdrMath.forwardHeading(pitch(angle).values()), 0.1)
        }
    }

    @Test
    fun `raised phone facing east uses the back and still reads east`() {
        // 85° 时顶边几乎朝天（水平分量不到 0.1），走背面那一支
        assertAngle(90.0, PdrMath.forwardHeading((yaw(90.0) * pitch(85.0)).values()), 0.1)
        assertAngle(90.0, PdrMath.forwardHeading((yaw(90.0) * pitch(90.0)).values()), 0.1)
        assertAngle(90.0, PdrMath.forwardHeading((yaw(90.0) * pitch(40.0)).values()), 0.1)
    }

    /** 绕机身 Z 轴（屏幕法线）转 [degrees]：在屏幕平面里歪着拿。 */
    private fun twist(degrees: Double): Quat {
        val half = Math.toRadians(degrees) / 2
        return Quat(0.0, 0.0, sin(half), cos(half))
    }

    /** 绕机身 Y 轴（长边）侧倾 [degrees]。 */
    private fun roll(degrees: Double): Quat {
        val half = Math.toRadians(degrees) / 2
        return Quat(0.0, sin(half), 0.0, cos(half))
    }

    @Test
    fun `raising a phone held askew turns the heading smoothly`() {
        // 歪着拿时顶边和背面两种取法差十几度，抬起的过程中不能在某个角度上一下跳过去
        for (askew in listOf(twist(10.0), roll(10.0), twist(-15.0), roll(-15.0))) {
            var previous: Float? = null
            for (tenths in 0..900) {
                val angle = tenths / 10.0
                val heading = PdrMath.forwardHeading((yaw(30.0) * pitch(angle) * askew).values())
                assertNotNull(heading)
                previous?.let { p ->
                    val step = PdrMath.angleBetween(p.toDouble(), heading!!.toDouble())
                    assertTrue("$askew 抬到 $angle° 时方向变了 $step°", step < 1.0)
                }
                previous = heading
            }
        }
    }

    @Test
    fun `missing w is filled in as a unit quaternion`() {
        val q = yaw(135.0)
        assertAngle(135.0, PdrMath.forwardHeading(floatArrayOf(q.x.toFloat(), q.y.toFloat(), q.z.toFloat())), 1e-2)
    }

    @Test
    fun `short or non finite input gives null`() {
        assertNull(PdrMath.forwardHeading(floatArrayOf(0f, 0f)))
        assertNull(PdrMath.forwardHeading(floatArrayOf(0f, Float.NaN, 0f, 1f)))
        assertNull(PdrMath.forwardHeading(floatArrayOf(0f, 0f, 0f, Float.POSITIVE_INFINITY)))
    }

    @Test
    fun `history mean of a constant heading is that heading`() {
        val h = HeadingHistory()
        for (i in 0 until 30) h.add(i * 16_000_000L, 90f)
        assertAngle(90.0, h.mean(0, 30 * 16_000_000L), 1e-4)
    }

    @Test
    fun `history mean across north is north, not south`() {
        val h = HeadingHistory()
        listOf(350f, 355f, 0f, 5f, 10f).forEachIndexed { i, deg -> h.add(i * 10L, deg) }
        assertAngle(0.0, h.mean(0, 40), 0.01)
    }

    @Test
    fun `history mean only uses samples inside the window`() {
        val h = HeadingHistory()
        h.add(100, 0f)
        h.add(200, 90f)
        h.add(300, 90f)
        assertAngle(90.0, h.mean(150, 300), 1e-4)
    }

    @Test
    fun `history with nothing in the window takes the sample nearest the end`() {
        val h = HeadingHistory()
        h.add(100, 10f)
        h.add(500, 200f)
        assertAngle(200.0, h.mean(600, 700), 1e-4)
        assertAngle(10.0, h.mean(0, 50), 1e-4)
    }

    @Test
    fun `empty history gives null`() {
        assertNull(HeadingHistory().mean(0, 1_000))
        val h = HeadingHistory()
        h.add(1, 45f)
        h.clear()
        assertNull(h.mean(0, 10))
    }

    @Test
    fun `history overwrites the oldest when full`() {
        val h = HeadingHistory(capacity = 3)
        h.add(1, 0f)
        h.add(2, 90f)
        h.add(3, 90f)
        h.add(4, 90f)
        assertEquals(3, h.size)
        // 最旧的 0° 已经被覆盖：整段平均正好 90°
        assertAngle(90.0, h.mean(0, 10), 1e-4)
    }

    @Test
    fun `advance moves along the heading`() {
        val origin = PdrPoint(0.0, 0.0)
        val north = PdrMath.advance(origin, 0.7, 0.0)
        assertEquals(0.0, north.east, 1e-12)
        assertEquals(0.7, north.north, 1e-12)
        val east = PdrMath.advance(origin, 0.7, 90.0)
        assertEquals(0.7, east.east, 1e-12)
        assertEquals(0.0, east.north, 1e-12)
        assertEquals(3, PdrMath.advance(PdrPoint(1.0, 2.0, floor = 3), 1.0, 45.0).floor)
    }

    @Test
    fun `walking a square comes back to the start and encloses its area`() {
        var p = PdrPoint(0.0, 0.0)
        val path = mutableListOf(p)
        for (heading in listOf(0.0, 90.0, 180.0, 270.0)) {
            repeat(10) {
                p = PdrMath.advance(p, 0.7, heading)
                path += p
            }
        }
        assertEquals(0.0, p.east, 1e-9)
        assertEquals(0.0, p.north, 1e-9)
        assertEquals(49.0, TrackMath.shoelaceArea(path.map { LocalPoint(it.east, it.north) }), 1e-9)
    }

    @Test
    fun `angle between wraps around`() {
        assertEquals(20.0, PdrMath.angleBetween(350.0, 10.0), 1e-9)
        assertEquals(180.0, PdrMath.angleBetween(0.0, 180.0), 1e-9)
    }
}
