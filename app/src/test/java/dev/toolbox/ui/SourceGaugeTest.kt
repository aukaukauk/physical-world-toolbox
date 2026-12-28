package dev.toolbox.ui

import dev.toolbox.core.catalog.DataSourceId
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class SourceGaugeTest {

    @Test
    fun `every source has a gauge and uncalibrated types share the calibrated one`() {
        DataSourceId.entries.forEach { SourceGauge.of(it) }
        assertEquals(SourceGauge.of(1), SourceGauge.of(35))
        assertEquals(SourceGauge.of(4), SourceGauge.of(16))
        assertEquals(SourceGauge.of(2), SourceGauge.of(14))
        assertEquals(SourceGauge.EVENT, SourceGauge.of(17))
    }

    @Test
    fun `gravity pulls down when upright and to the lower side when tilted`() {
        val upright = GaugeMath.fall(0f, 9.81f, 10f)
        assertEquals(0f, upright.x, 1e-4f)
        assertEquals(10f, upright.y, 1e-4f)
        // 左边抬高时读数 x 为负，重力往右
        assertTrue(GaugeMath.fall(-5f, 8f, 10f).x > 0f)
        // 平放在桌上时在中间；甩动时不会跑出去
        assertEquals(0f, GaugeMath.fall(0f, 0f, 10f).getDistance(), 1e-4f)
        assertEquals(10f, GaugeMath.fall(40f, 40f, 10f).getDistance(), 1e-3f)
    }

    @Test
    fun `faster turns draw longer arcs in the turning direction`() {
        val slow = GaugeMath.spin(floatArrayOf(0f, 0f, -0.5f))
        val fast = GaugeMath.spin(floatArrayOf(0f, 0f, -4f))
        assertTrue(slow in 8f..fast)
        assertEquals(-fast, GaugeMath.spin(floatArrayOf(0f, 0f, 4f)), 1e-3f)
        assertTrue(GaugeMath.spin(floatArrayOf(0f, 0f, -90f)) <= 330f)
    }

    @Test
    fun `rays light up with brightness`() {
        assertEquals(0f, GaugeMath.lightRays(0f), 0f)
        assertEquals(8f, GaugeMath.lightRays(50_000f), 0f)
        assertTrue(GaugeMath.lightRays(300f) in 4.5f..5.5f)
        assertEquals(0f, GaugeMath.lightRays(-3f), 0f)
    }

    @Test
    fun `yaw comes from the quaternion, with or without w`() {
        val half = Math.toRadians(15.0)
        val z = sin(half).toFloat()
        val w = cos(half).toFloat()
        assertEquals(-30f, GaugeMath.yaw(floatArrayOf(0f, 0f, z, w)), 1e-2f)
        assertEquals(-30f, GaugeMath.yaw(floatArrayOf(0f, 0f, z)), 1e-2f)
    }

    @Test
    fun `gauges glide to the reading and then rest`() {
        val glide = GaugeGlide<String>()
        assertNull(glide.at("a"))
        assertTrue(glide.step(mapOf("a" to floatArrayOf(0f)), 0.016f))
        assertArrayEquals(floatArrayOf(0f), glide.at("a"), 0f)
        assertTrue(glide.step(mapOf("a" to floatArrayOf(10f)), 0.016f))
        assertTrue(glide.at("a")!![0] in 0.1f..9.9f)
        var frames = 0
        while (glide.step(mapOf("a" to floatArrayOf(10f)), 0.016f)) assertTrue(++frames < 300)
        assertEquals(10f, glide.at("a")!![0], 0.05f)
        assertFalse(glide.step(mapOf("a" to floatArrayOf(10f)), 0.016f))
        // 读数没了就去掉；数组长度变了直接换
        assertTrue(glide.step(emptyMap(), 0.016f))
        assertNull(glide.at("a"))
        glide.step(mapOf("b" to floatArrayOf(1f)), 0.016f)
        glide.step(mapOf("b" to floatArrayOf(5f, 6f)), 0.016f)
        assertArrayEquals(floatArrayOf(5f, 6f), glide.at("b"), 0f)
    }

    @Test
    fun `a flipped quaternion does not take the long way round`() {
        val glide = GaugeGlide<String>()
        glide.step(mapOf("q" to floatArrayOf(0f, 0f, 0.6f, 0.8f)), 0.016f)
        glide.step(mapOf("q" to floatArrayOf(0f, 0f, -0.6f, -0.8f)), 0.016f)
        assertArrayEquals(floatArrayOf(0f, 0f, -0.6f, -0.8f), glide.at("q"), 1e-5f)
    }

    @Test
    fun `the colour temperature column spreads out the warm end`() {
        assertEquals(0f, GaugeMath.kelvinLevel(1_800f), 0f)
        assertEquals(1f, GaugeMath.kelvinLevel(10_000f), 1e-5f)
        val warm = GaugeMath.kelvinLevel(4_000f) - GaugeMath.kelvinLevel(2_700f)
        val cool = GaugeMath.kelvinLevel(7_800f) - GaugeMath.kelvinLevel(6_500f)
        assertTrue(warm > 3 * cool)
    }
}
