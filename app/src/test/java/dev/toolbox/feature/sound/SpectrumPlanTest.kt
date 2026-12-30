package dev.toolbox.feature.sound

import java.util.concurrent.Executors
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class SpectrumPlanTest {
    @Test fun `precomputed bands use the same edges interpolation and addition order`() {
        val rng = Random(72521)
        for (rate in listOf(8_000, 16_000, 44_100, 48_000, 96_000)) {
            for (n in listOf(4, 64, 128, 4096, 8192)) {
                val bins = DoubleArray(n / 2) { if (it % 3 == 0) rng.nextDouble() else rng.nextDouble() * 1e-20 }
                val hz = rate.toFloat() / n
                val edges = listOf(
                    SoundMath.logBandEdges(),
                    FloatArray(41) { it * (rate / 2f) / 40 },
                    FloatArray(57) { (it / 3 + 1) * hz + when (it % 3) { 0 -> -0.001f; 1 -> 0f; else -> 0.001f } },
                )
                for (edge in edges) {
                    val a = SoundMath.aggregateBands(bins, hz, edge)
                    val b = SoundMath.BandPlan(bins.size, hz, edge).read(bins)
                    for (i in a.indices) assertEquals(a[i].toRawBits(), b[i].toRawBits())
                }
            }
        }
    }

    @Test fun `independent analyzers can use the same tables while processing different frames`() {
        val inputs = Array(4) { s -> val random = Random(706 + s); FloatArray(4096) { random.nextFloat() - 0.5f } }
        val results = inputs.map { PowerSpectrum().compute(it) }
        val workers = Executors.newFixedThreadPool(4)
        try {
            val tasks = (0..3).map { k ->
                workers.submit<Unit> {
                    val analyzer = PowerSpectrum()
                    val out = DoubleArray(2048)
                    repeat(40) { j ->
                        val i = (j + k) % 4
                        analyzer.compute(inputs[i], out)
                        out.indices.forEach { b -> assertEquals(results[i][b].toRawBits(), out[b].toRawBits()) }
                    }
                }
            }
            tasks.forEach { it.get() }
        } finally {
            workers.shutdownNow()
        }
    }
}
