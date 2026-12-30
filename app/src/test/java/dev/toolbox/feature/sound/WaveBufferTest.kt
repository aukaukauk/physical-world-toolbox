package dev.toolbox.feature.sound

import dev.toolbox.feature.scope.ScopeAnalyzer
import dev.toolbox.feature.scope.ScopeMath
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class WaveBufferTest {
    @Test
    fun `ring with any alignment matches chronological window including float dc removal`() {
        val rng = Random(79)
        for (size in listOf(4, 8, 32, 64, 4096)) {
            val spectrum = PowerSpectrum(size)
            val a = FloatArray(size) { rng.nextFloat() - 0.75f }
            for (start in (0 until minOf(size, 64)) + listOf(size - 2, size - 1)) {
                val b = FloatArray(size) { a[(it + start) % size] }
                for (dc in listOf(0f, b.average().toFloat())) {
                    val expected = spectrum.compute(FloatArray(size) { b[it] - dc })
                    val actual = DoubleArray(size / 2)
                    spectrum.computeRing(a, start, dc, actual)
                    assertArrayEquals(expected, actual, 0.0)
                }
            }
        }
    }

    @Test
    fun `capture keeps the newest samples across partial full and oversized input`() {
        val rng = Random(785)
        val scope = ScopeAnalyzer()
        val rate = 48000
        val size = (rate * ScopeMath.BUFFER_SECONDS).toInt()
        var expected = FloatArray(0)
        val old = mutableListOf<Pair<FloatArray, FloatArray>>()
        for (n in listOf(33, 41, size - 75, 5, 7, size, size + 11, 71, size * 2 + 1)) {
            val a = FloatArray(n) { rng.nextFloat() - .5f }
            expected += a
            if (expected.size > size) expected = expected.copyOfRange(expected.size - size, expected.size)
            scope.process(a, rate)
            old += expected to checkNotNull(scope.capture()).samples
        }
        for ((before, captured) in old) assertArrayEquals(before, captured, 0f)
    }

    @Test
    fun `settling fast and continuous frames count exactly the original energy`() {
        val rng = Random(9242)
        val meter = SoundAnalyzer()
        val filter = AWeightingFilter(48000)
        for (size in listOf(951, 2, 1455, 819, 14336)) {
            meter.process(FloatArray(960), 48000)
            for ((i, n) in listOf(size, 81, 1734).withIndex()) {
                val a = FloatArray(n) { rng.nextFloat() - .5f }
                if (i == 0) filter.settle(a[0].toDouble())
                val expected = a.sumOf {
                    val y = filter.process(it.toDouble())
                    y * y
                }
                meter.process(a, 48000)
                assertEquals(n, meter.lastFrameSamples)
                assertEquals(expected, meter.lastFrameSumOfSquares, 0.0)
            }
        }
    }
}
