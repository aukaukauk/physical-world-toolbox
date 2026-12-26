package dev.toolbox.feature.csranging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RangeFormatTest {

    @Test
    fun `rate meter`() {
        val meter = RateMeter(windowNanos = 2_000_000_000L)
        assertNull(meter.hz(0L))
        for (i in 0..10) meter.add(i * 100_000_000L) // 10 Hz，1 秒
        assertEquals(10.0, meter.hz(1_000_000_000L)!!, 1e-9)
        // 断了 3 秒：窗口里没有读数了
        assertNull(meter.hz(4_000_000_000L))
        meter.add(5_000_000_000L)
        assertNull(meter.hz(5_000_000_000L))
        meter.reset()
        assertNull(meter.hz(5_000_000_000L))
    }

    @Test
    fun `number formats`() {
        assertEquals("1.86", RangeFormat.distance(1.856f))
        assertEquals("−0.03", RangeFormat.distance(-0.03f))
        assertEquals("0.00", RangeFormat.distance(-0.001f))
        assertNull(RangeFormat.distance(null))
        assertNull(RangeFormat.distance(Float.NaN))

        assertEquals("9.6", RangeFormat.rate(9.58))
        assertEquals("10", RangeFormat.rate(10.2))
        assertNull(RangeFormat.rate(0.0))
        assertNull(RangeFormat.rate(null))

        assertEquals("0.3", RangeFormat.age(250_000_000L))
        assertEquals("12", RangeFormat.age(12_400_000_000L))
        assertNull(RangeFormat.age(4_000_000_000_000L))
        assertNull(RangeFormat.age(null))
    }
}
