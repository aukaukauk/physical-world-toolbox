package dev.toolbox.feature.light

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LightMathTest {

    @Test
    fun `references follow the prototype thresholds`() {
        assertEquals(LightReference.DARKER_THAN_MOONLIGHT, LightMath.reference(0f))
        assertEquals(LightReference.DARKER_THAN_MOONLIGHT, LightMath.reference(0.09f))
        assertEquals(LightReference.MOON_TO_CANDLE, LightMath.reference(0.1f))
        assertEquals(LightReference.MOON_TO_CANDLE, LightMath.reference(9.9f))
        assertEquals(LightReference.DIM_CORRIDOR, LightMath.reference(10f))
        assertEquals(LightReference.DIM_CORRIDOR, LightMath.reference(99f))
        assertEquals(LightReference.INDOOR, LightMath.reference(100f))
        assertEquals(LightReference.INDOOR, LightMath.reference(318f))
        assertEquals(LightReference.OVERCAST, LightMath.reference(1_000f))
        assertEquals(LightReference.OVERCAST, LightMath.reference(9_999f))
        assertEquals(LightReference.SUNLIGHT, LightMath.reference(10_000f))
        assertEquals(LightReference.SUNLIGHT, LightMath.reference(120_000f))
    }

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
    fun `ev at iso 100`() {
        assertEquals(0.0, LightMath.ev(2.5f)!!, 1e-9)
        // 318 lux（原型）→ EV 约 7.0
        assertEquals(6.99, LightMath.ev(318f)!!, 0.01)
        assertEquals(15.29, LightMath.ev(100_000f)!!, 0.01)
        assertNull(LightMath.ev(0f))
        assertNull(LightMath.ev(-1f))
    }

    @Test
    fun `shutter at f 2 8`() {
        // EV 0：7.84 s；EV 7：1/16 s 附近
        assertEquals(7.84, LightMath.shutterSeconds(0.0), 1e-9)
        assertEquals(7.84 / 128, LightMath.shutterSeconds(7.0), 1e-9)
        assertEquals(ShutterDisplay.Fraction(16), LightMath.shutterDisplay(LightMath.shutterSeconds(7.0)))
        assertEquals(ShutterDisplay.Seconds("7.8"), LightMath.shutterDisplay(7.84))
        assertEquals(ShutterDisplay.Seconds("20"), LightMath.shutterDisplay(19.6))
        assertEquals(ShutterDisplay.Seconds("0.8"), LightMath.shutterDisplay(0.8))
        assertEquals(ShutterDisplay.Fraction(2), LightMath.shutterDisplay(0.5))
        // 100 k lux
        assertEquals(
            ShutterDisplay.Fraction(5102),
            LightMath.shutterDisplay(LightMath.shutterSeconds(LightMath.ev(100_000f)!!)),
        )
    }

    @Test
    fun `ev text uses a true minus`() {
        assertEquals("7.0", LightMath.formatEv(6.99))
        assertEquals("−1.3", LightMath.formatEv(-1.32))
        assertEquals("0.0", LightMath.formatEv(-0.01))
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
