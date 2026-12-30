package dev.toolbox.feature.light

import dev.toolbox.core.source.SensorUnavailable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LightMathTest {

    @Test
    fun `log scale position`() {
        assertEquals(0f, LightMath.scalePosition(0f), 0f)
        assertEquals(0f, LightMath.scalePosition(1f), 0f)
        assertEquals(0.2f, LightMath.scalePosition(10f), 1e-5f)
        assertEquals(0.5f, LightMath.scalePosition(316.2278f), 1e-4f)
        assertEquals(0.8f, LightMath.scalePosition(10_000f), 1e-5f)
        assertEquals(1f, LightMath.scalePosition(100_000f), 1e-6f)
        assertEquals(1f, LightMath.scalePosition(250_000f), 0f)
    }

    @Test
    fun `non-finite input gives no reading instead of crashing`() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals("—", LightMath.formatLux(bad))
        }
        assertEquals(0f, LightMath.scalePosition(Float.NaN), 0f)
        val s = LightStats()
        s.add(100f, 0L)
        s.add(Float.NaN, 1_000_000_000L)
        s.add(Float.POSITIVE_INFINITY, 1_500_000_000L)
        assertEquals(100f, s.min!!, 0f)
        assertEquals(100f, s.max!!, 0f)
        assertEquals(100f, s.average(2_000_000_000L)!!, 1e-3f)
    }

    @Test
    fun `lux text`() {
        assertEquals("0", LightMath.formatLux(0f))
        assertEquals("0.4", LightMath.formatLux(0.42f))
        assertEquals("9.9", LightMath.formatLux(9.94f))
        assertEquals("318", LightMath.formatLux(318.4f))
        assertEquals("9999", LightMath.formatLux(9_999f))
        assertEquals("12.3k", LightMath.formatLux(12_345f))
        assertEquals("100.0k", LightMath.formatLux(100_000f))
    }

    @Test
    fun `a smoothed reading decaying towards zero shows 0`() {
        // 平滑后的照度在读数归零后会逼近 0：不能写成「0.0」
        assertEquals("0", LightMath.formatLux(1e-12f))
        assertEquals("0", LightMath.formatLux(0.049f))
        assertEquals("0.1", LightMath.formatLux(0.05f))
    }

    @Test
    fun `stats min max and time weighted average`() {
        val s = LightStats()
        assertNull(s.average(0L))
        s.add(100f, 0L)
        assertEquals(100f, s.average(0L)!!, 0f)
        // 100 lux 持续 3 秒，然后 500 lux 持续 1 秒
        s.add(500f, 3_000_000_000L)
        assertEquals(200f, s.average(4_000_000_000L)!!, 1e-3f)
        assertEquals(100f, s.min!!, 0f)
        assertEquals(500f, s.max!!, 0f)
        // 没有新读数时，平均继续向当前值靠近（变了才报的传感器）
        // (100 × 3 + 500 × 6) / 9
        assertEquals(366.667f, s.average(9_000_000_000L)!!, 1e-2f)
    }

    @Test
    fun `two states look alike only when every number is written the same`() {
        val a = LightMeterUiState(lux = 318.1f, min = 41f, average = 296.2f, max = 1_204f)
        assertTrue(a.looksLike(a.copy(lux = 318.2f, average = 296.4f)))
        assertFalse(a.looksLike(a.copy(lux = 319f)))
        assertFalse(a.looksLike(a.copy(average = 296.6f)))
        assertFalse(a.looksLike(a.copy(min = 40f)))
        assertFalse(a.looksLike(a.copy(max = 1_205f)))
        assertFalse(a.looksLike(a.copy(lux = null)))
        assertFalse(a.looksLike(a.copy(side = LightSide.BACK)))
        assertFalse(a.looksLike(a.copy(trouble = SensorUnavailable.REGISTER_FAILED)))
    }

    @Test
    fun `the cursor distance is measured along the scale`() {
        assertEquals(0f, LightMath.pixelsBetween(318f, 318f), 0f)
        // 相邻两个十倍差五分之一条刻度
        val decade = LightMath.pixelsBetween(100f, 1_000f)
        assertEquals(decade, LightMath.pixelsBetween(1_000f, 10_000f), 0.01f)
        assertTrue("$decade px", decade > 200f)
        // 两头以外的都停在边上
        assertEquals(0f, LightMath.pixelsBetween(0.1f, 0.9f), 0f)
    }

    @Test
    fun `stats ignore the gap while paused`() {
        val s = LightStats()
        s.add(100f, 0L)
        s.pause(1_000_000_000L) // 100 lux × 1 s
        // 中断 100 秒后回来，读数 300 lux 持续 1 秒
        s.add(300f, 101_000_000_000L)
        assertEquals(200f, s.average(102_000_000_000L)!!, 1e-3f)
        assertEquals(0f, LightStats().apply { add(0f, 5L) }.min!!, 0f)
    }
}
