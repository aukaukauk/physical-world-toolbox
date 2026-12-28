package dev.toolbox.feature.soundgen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

class SoundGeneratorTest {
    private val rate = 48_000

    private fun SoundGenerator.play(frames: Int, startFrame: Long, block: Int = 1_500): FloatArray {
        val out = FloatArray(frames)
        val buf = FloatArray(block)
        var done = 0
        while (done < frames) {
            val n = minOf(block, frames - done)
            render(buf, n, startFrame + done)
            buf.copyInto(out, done, 0, n)
            done += n
        }
        return out
    }

    private fun peak(x: FloatArray) = x.maxOf { abs(it) }

    @Test
    fun `tone and sweep have the same peak`() {
        for (mode in listOf(SoundMode.TONE, SoundMode.SWEEP)) {
            val gen = SoundGenerator(rate).apply { apply(SoundSettings(mode = mode)) }
            assertEquals("$mode", 1f, peak(gen.play(rate, 0)), 0.001f)
        }
    }

    @Test
    fun `switching from tone to sweep has no jump and starts at 20 Hz`() {
        val gen = SoundGenerator(rate).apply { apply(SoundSettings(hz = 200.0)) }
        val before = gen.play(rate, 0)
        gen.apply(SoundSettings(mode = SoundMode.SWEEP, hz = 200.0))
        val after = gen.play(4_800, rate.toLong())
        assertEquals(rate.toLong(), gen.sweepPlan!!.startFrame)
        val joined = before + after
        // 200 Hz 正弦每个采样最多走这么多，加上淡变自己的一点
        val bound = 2 * PI * 200.0 / rate + 2.0 / (rate * SoundGenerator.CROSSFADE_SECONDS)
        for (k in 1 until joined.size) assertTrue("跳变在 $k", abs(joined[k] - joined[k - 1]) <= bound)
    }

    @Test
    fun `leaving the sweep drops its plan, coming back starts over`() {
        val sweep = SoundSettings(mode = SoundMode.SWEEP)
        val gen = SoundGenerator(rate).apply { apply(sweep) }
        gen.play(rate, 0)
        assertEquals(0L, gen.sweepPlan!!.startFrame)
        gen.apply(sweep.copy(mode = SoundMode.NOISE))
        gen.play(rate, rate.toLong())
        assertNull(gen.sweepPlan)
        gen.apply(sweep)
        gen.play(rate, 2L * rate)
        assertEquals(2L * rate, gen.sweepPlan!!.startFrame)
    }

    @Test
    fun `a new playback starts straight in the chosen mode`() {
        val gen = SoundGenerator(rate).apply { apply(SoundSettings()) }
        gen.play(rate, 0)
        gen.apply(SoundSettings(mode = SoundMode.SWEEP))
        // 第一块就是扫频的开头：20 Hz，前 64 个采样还在 0 附近；从 440 Hz 淡过来的话早就上去了
        val start = gen.play(64, 0, block = 64)
        assertNotNull(gen.sweepPlan)
        assertTrue(peak(start) < 0.2f)
    }

    @Test
    fun `pictures stay in range and loop`() {
        for (picture in SoundPicture.entries) {
            var top = 0.0
            for (i in 0..600) {
                val v = picture.level(i / 600.0, shift = 0.0)
                top = maxOf(top, abs(v))
                assertTrue("$picture $i", abs(v) <= 1.0 + 1e-9)
                // 走满一轮和没走一样，循环接得上
                assertEquals("$picture $i", v, picture.level(i / 600.0, SoundPicture.SHIFT_CYCLE.toDouble()), 1e-6)
            }
            assertTrue("$picture", top > 0.5)
        }
        assertNotEquals(SoundPicture.WHITE.level(0.3, 0.0), SoundPicture.WHITE.level(0.3, 0.5), 1e-3)
    }

    @Test
    fun `noise pictures fill the height wherever the loop is`() {
        for (picture in listOf(SoundPicture.WHITE, SoundPicture.PINK, SoundPicture.BROWN)) {
            for (k in 0 until 60) {
                val shift = k * SoundPicture.SHIFT_CYCLE / 60.0
                val shown = (0..600).map { picture.level(it / 600.0, shift) }
                assertTrue("$picture $shift", shown.max() > 0.75 && shown.min() < -0.75)
            }
        }
    }

    @Test
    fun `picture follows the settings`() {
        assertEquals(SoundPicture.SQUARE, SoundPicture.of(SoundSettings(waveform = Waveform.SQUARE)))
        assertEquals(SoundPicture.SWEEP_LINEAR, SoundPicture.of(SoundSettings(mode = SoundMode.SWEEP, sweep = SweepSettings(SweepMode.LINEAR))))
        assertEquals(SoundPicture.BROWN, SoundPicture.of(SoundSettings(mode = SoundMode.NOISE, noise = NoiseKind.BROWN)))
    }
}
