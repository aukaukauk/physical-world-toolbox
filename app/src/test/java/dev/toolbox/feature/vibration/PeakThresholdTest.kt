package dev.toolbox.feature.vibration

import dev.toolbox.feature.sound.SoundMath
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class PeakThresholdTest {
    @Test fun `sorting and counting match with repeated values even bands and tied peaks`() {
        val random = Random(6544)
        for (n in 1..120) {
            for (factor in listOf(0.0, 1.0, 1.25, 2.0, 12.0, 123.0)) {
                repeat(12) { i ->
                    val power = DoubleArray(n + 2) { random.nextInt(0, 13).toDouble() }
                    if (i == 0) power[n] = Double.NaN
                    val best = (1..n).reduce { a, b -> if (power[b] > power[a]) b else a }
                    val median = power.copyOfRange(1, n + 1).sortedArray()[n / 2]
                    val expected = if (power[best] <= 0 || power[best] < median * factor) null
                        else SoundMath.interpolatedPeakHz(power, best, 0.5f).toDouble()
                    assertEquals(expected, VibrationMath.dominantFrequency(power, 0.5, minHz = 0.0, prominence = factor))
                }
            }
        }
    }

    @Test fun `a long wrapped recording has the same spectrum as rebuilding from the tail`() {
        val rng = Random(329)
        val stream = VibrationAnalyzer(capacity = 2021)
        val tail = VibrationAnalyzer(capacity = 1024)
        val v = FloatArray(3)
        var now = 0L
        repeat(9250) { i ->
            now += rng.nextLong(4_500_000, 6_100_000)
            for (j in v.indices) v[j] = rng.nextFloat() * 9.8f
            stream.add(now, v)
            tail.add(now, v)
            if (i % 67 == 0 && i > 1000) {
                val a = stream.analyze()!!
                val b = tail.analyze()!!
                assertEquals(b.dominantHz, a.dominantHz)
                assertEquals(b.rmsG.toRawBits(), a.rmsG.toRawBits())
                assertEquals(b.peakG.toRawBits(), a.peakG.toRawBits())
                assertEquals(b.bars.toList(), a.bars.toList())
            }
        }
    }
}
