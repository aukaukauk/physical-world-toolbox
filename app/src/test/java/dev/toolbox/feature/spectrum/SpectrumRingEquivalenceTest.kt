package dev.toolbox.feature.spectrum

import dev.toolbox.feature.sound.PowerSpectrum
import dev.toolbox.feature.sound.SoundMath
import kotlin.random.Random
import org.junit.Assert.assertTrue
import org.junit.Test

class SpectrumRingEquivalenceTest {
    @Test
    fun `wrapped windows keep the raw bins and both display resolutions across rate changes`() {
        val size = SpectrumMath.FFT_SIZE
        val ref = PowerSpectrum(size)
        val analyzer = SpectrumAnalyzer()
        val random = Random(76113)
        val offset = 98.5f
        for (rate in listOf(48_000, 8_000, 44_100, 96_000, 48_000)) {
            var previous = FloatArray(size)
            val live = DoubleArray(size / 2)
            fun levels(power: DoubleArray, count: Int): FloatArray {
                val edges = SpectrumMath.bandEdges(rate / 2f, count)
                val bands = SoundMath.aggregateBands(power, SpectrumMath.binHz(rate), edges)
                return FloatArray(count) { SpectrumMath.levelDb(bands[it], offset) }
            }
            // 首帧把环填满，后续帧每次走不同的距离。每帧足够单独形成一行频谱图。
            repeat(12) { index ->
                val length = if (index == 0) size + 23 else random.nextInt(3860, size)
                val samples = FloatArray(length) { random.nextFloat() * 1.72f - 0.8f }
                val window = (previous + samples).takeLast(size).toFloatArray()
                previous = window.copyOf()
                val mean = window.average().toFloat()
                for (i in window.indices) window[i] -= mean
                val power = ref.compute(window)
                val a = SpectrumMath.smoothing(length.toDouble() / rate, SpectrumMath.LIVE_TAU_SECONDS)
                if (index == 0) power.copyInto(live)
                else for (i in power.indices) live[i] += a * (power[i] - live[i])

                val frame = checkNotNull(analyzer.process(samples, rate, offset))
                assertTrue(power.contentEquals(analyzer.lastFramePower))
                assertTrue(levels(live, SpectrumMath.BANDS).contentEquals(frame.bandDb))
                val row = checkNotNull(frame.spectrogram).rows.first()
                assertTrue(levels(power, SpectrumMath.SPECTROGRAM_COLUMNS).contentEquals(row))
            }
        }
    }
}
