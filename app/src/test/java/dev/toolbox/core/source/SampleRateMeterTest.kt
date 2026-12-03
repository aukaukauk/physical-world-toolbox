package dev.toolbox.core.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SampleRateMeterTest {

    private val ms = 1_000_000L

    @Test
    fun `single sample has no rate`() {
        assertNull(SampleRateMeter().onSample(0))
    }

    @Test
    fun `steady 50 Hz`() {
        val meter = SampleRateMeter()
        var rate: Float? = null
        for (i in 0 until 200) rate = meter.onSample(i * 20 * ms)
        assertEquals(50f, rate!!, 0.01f)
    }

    @Test
    fun `steady 200 Hz with jitter`() {
        val meter = SampleRateMeter()
        var rate: Float? = null
        for (i in 0 until 1000) {
            val jitter = if (i % 2 == 0) 300_000L else -300_000L
            rate = meter.onSample(i * 5 * ms + jitter)
        }
        assertEquals(200f, rate!!, 1f)
    }

    @Test
    fun `follows a rate change within the window`() {
        val meter = SampleRateMeter()
        var t = 0L
        repeat(100) { t += 20 * ms; meter.onSample(t) } // 50 Hz
        var rate: Float? = null
        repeat(300) { t += 10 * ms; rate = meter.onSample(t) } // 100 Hz，超过 1 s 窗口
        assertEquals(100f, rate!!, 0.5f)
    }

    @Test
    fun `sparse on-change events give no rate`() {
        val meter = SampleRateMeter()
        meter.onSample(0)
        assertNull(meter.onSample(3_000 * ms))
    }

    @Test
    fun `time going backwards restarts measurement`() {
        val meter = SampleRateMeter()
        for (i in 0 until 50) meter.onSample(1_000_000 * ms + i * 20 * ms)
        assertNull(meter.onSample(5 * ms))
        assertEquals(100f, meter.onSample(15 * ms)!!, 0.01f)
    }

    @Test
    fun `capacity bounds memory at very high rates`() {
        val meter = SampleRateMeter(capacity = 16)
        var rate: Float? = null
        for (i in 0 until 1000) rate = meter.onSample(i * 1 * ms) // 1 kHz
        assertEquals(1000f, rate!!, 0.01f)
    }
}
