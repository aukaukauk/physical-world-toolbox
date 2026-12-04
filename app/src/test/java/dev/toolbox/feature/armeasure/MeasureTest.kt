package dev.toolbox.feature.armeasure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MeasureTest {

    private fun v(x: Float, y: Float, z: Float) = Vec3(x, y, z)

    @Test
    fun `segment lengths and total`() {
        val points = listOf(v(0f, 0f, 0f), v(3f, 0f, 4f), v(3f, 2f, 4f))
        val lengths = Measure.segmentLengths(points)
        assertEquals(2, lengths.size)
        assertEquals(5f, lengths[0], 1e-5f)
        assertEquals(2f, lengths[1], 1e-5f)
        assertEquals(7f, Measure.totalLength(points), 1e-5f)
        assertEquals(0f, Measure.totalLength(listOf(v(1f, 1f, 1f))), 0f)
        assertEquals(0f, Measure.totalLength(emptyList()), 0f)
    }

    @Test
    fun `height ignores horizontal offset`() {
        assertEquals(0.87f, Measure.heightDifference(v(0f, 0.1f, 0f), v(2f, 0.97f, -3f)), 1e-5f)
        assertEquals(0.87f, Measure.heightDifference(v(2f, 0.97f, -3f), v(0f, 0.1f, 0f)), 1e-5f)
        assertEquals(1.5f, Measure.heightSpan(listOf(v(0f, 0.5f, 0f), v(1f, 2f, 0f), v(0f, 1f, 1f))), 1e-5f)
        assertEquals(0f, Measure.heightSpan(listOf(v(0f, 3f, 0f))), 0f)
    }

    @Test
    fun `area of a floor rectangle`() {
        // 地面上 2 m × 1.5 m，y = −1.2（手机拿在离地 1.2 m）
        val y = -1.2f
        val rect = listOf(v(0f, y, 0f), v(2f, y, 0f), v(2f, y, -1.5f), v(0f, y, -1.5f))
        assertEquals(3f, Measure.polygonArea(rect), 1e-4f)
        assertEquals(7f, Measure.perimeter(rect), 1e-4f)
        // 顺序反过来面积不变
        assertEquals(3f, Measure.polygonArea(rect.reversed()), 1e-4f)
    }

    @Test
    fun `area of a wall triangle far from the origin`() {
        // 竖直墙面上的直角三角形，离世界原点很远
        val tri = listOf(v(100f, 1f, 50f), v(100f, 1f, 52f), v(100f, 4f, 50f))
        assertEquals(3f, Measure.polygonArea(tri), 1e-3f)
    }

    @Test
    fun `fewer than three points have no area`() {
        assertEquals(0f, Measure.polygonArea(listOf(v(0f, 0f, 0f), v(1f, 0f, 0f))), 0f)
        assertEquals(1f, Measure.perimeter(listOf(v(0f, 0f, 0f), v(1f, 0f, 0f))), 1e-6f)
    }

    @Test
    fun `distance result uses the crosshair for the headline and placed points for the total`() {
        val points = listOf(v(0f, 0f, 0f), v(1f, 0f, 0f), v(1f, 0f, 2f))
        val live = v(1f, 0f, 2.5f)
        val r = Measure.result(MeasureMode.DISTANCE, points, live)
        assertEquals(0.5f, r.headline!!, 1e-5f)
        assertEquals(3f, r.summary!!, 1e-5f)
        // 准星没有命中：主读数是最后一段
        val noHit = Measure.result(MeasureMode.DISTANCE, points, null)
        assertEquals(2f, noHit.headline!!, 1e-5f)
    }

    @Test
    fun `distance result needs points`() {
        val empty = Measure.result(MeasureMode.DISTANCE, emptyList(), v(1f, 1f, 1f))
        assertNull(empty.headline)
        assertNull(empty.summary)
        val one = Measure.result(MeasureMode.DISTANCE, listOf(v(0f, 0f, 0f)), null)
        assertNull(one.headline)
        assertNull(one.summary)
        val oneLive = Measure.result(MeasureMode.DISTANCE, listOf(v(0f, 0f, 0f)), v(0f, 0f, 1f))
        assertEquals(1f, oneLive.headline!!, 1e-6f)
        assertNull(oneLive.summary)
    }

    @Test
    fun `height result`() {
        val points = listOf(v(0f, -1.2f, 0f), v(0.5f, -0.45f, 0f))
        val r = Measure.result(MeasureMode.HEIGHT, points, v(3f, 0.8f, 1f))
        assertEquals(1.25f, r.headline!!, 1e-5f)
        assertEquals(0.75f, r.summary!!, 1e-5f)
        assertEquals(0.75f, Measure.result(MeasureMode.HEIGHT, points, null).headline!!, 1e-5f)
        assertEquals(0.75f, Measure.segmentValue(MeasureMode.HEIGHT, points[0], points[1]), 1e-5f)
    }

    @Test
    fun `area result includes the crosshair as the next corner`() {
        val points = listOf(v(0f, 0f, 0f), v(1f, 0f, 0f))
        val r = Measure.result(MeasureMode.AREA, points, v(1f, 0f, -1f))
        assertEquals(0.5f, r.headline!!, 1e-5f)
        assertEquals(2f + kotlin.math.sqrt(2f), r.summary!!, 1e-5f)
        assertNull(Measure.result(MeasureMode.AREA, points, null).headline)
    }
}
