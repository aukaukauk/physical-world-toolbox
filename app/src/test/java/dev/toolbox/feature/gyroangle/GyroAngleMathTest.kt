package dev.toolbox.feature.gyroangle

import org.junit.Assert.assertEquals
import org.junit.Test

class GyroAngleMathTest {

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

    @Test
    fun `the drawn side only changes well past half a turn`() {
        assertEquals(179f, GyroAngleMath.follow(178f, 179f), 0f)
        // 量直线时在 180° 上下晃：还在原来那一边
        assertEquals(181f, GyroAngleMath.follow(179f, -179f), 0f)
        assertEquals(179f, GyroAngleMath.follow(181f, 179f), 0f)
        assertEquals(-181f, GyroAngleMath.follow(-179f, 179f), 0f)
        // 真的转过去了
        assertEquals(-176f, GyroAngleMath.follow(182f, -176f), 0f)
        // 置零、从头算以后接的是新的角度
        assertEquals(0f, GyroAngleMath.follow(182f, 0f), 0f)
        assertEquals(0f, GyroAngleMath.follow(-95f, 0f), 0f)
    }

    @Test
    fun `the written angle stays within half a turn`() {
        assertEquals(37f, GyroAngleMath.shown(-37f), 0f)
        assertEquals(179f, GyroAngleMath.shown(181f), 0f)
        assertEquals(178f, GyroAngleMath.shown(-182f), 0f)
    }
}
