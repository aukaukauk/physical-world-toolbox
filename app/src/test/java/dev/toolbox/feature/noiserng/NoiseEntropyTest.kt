package dev.toolbox.feature.noiserng

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.ln
import kotlin.math.pow

class NoiseEntropyTest {

    private fun symbols(values: IntArray) = ByteArray(values.size) { values[it].toByte() }

    /** [count] 个 0，其余按 1、2、3… 轮流填满 [size] 个。 */
    private fun withMode(size: Int, count: Int, bitsPerSymbol: Int): ByteArray {
        val others = (1 shl bitsPerSymbol) - 1
        return ByteArray(size) { i -> if (i < count) 0 else (1 + (i - count) % others).toByte() }
    }

    @Test
    fun `most common value formula`() {
        assertEquals(0.8882, EntropyEstimate.mcvBits(withMode(1024, 512, 1), 1024, 1), 1e-3)
        assertEquals(0.6767, EntropyEstimate.mcvBits(withMode(1024, 600, 1), 1024, 1), 1e-3)
        assertEquals(1.9028, EntropyEstimate.mcvBits(withMode(4096, 1024, 2), 4096, 2), 1e-3)
        assertEquals(1.5730, EntropyEstimate.mcvBits(withMode(4096, 1300, 2), 4096, 2), 1e-3)
    }

    @Test
    fun `all zeros has no entropy`() {
        val s = ByteArray(1024)
        assertEquals(EntropyEstimate.Prediction(1023, 1023), EntropyEstimate.lagPrediction(s, 1024))
        assertEquals(EntropyEstimate.Prediction(1022, 1023), EntropyEstimate.markovPrediction(s, 1024, 1))
        assertEquals(0, EntropyEstimate.mcv(s, 1024, 1))
        assertEquals(0, EntropyEstimate.lag(s, 1024, 1))
        assertEquals(0, EntropyEstimate.markov(s, 1024, 1))
        assertEquals(0, EntropyEstimate.minEntropyMilli(s, 1024, 1))
    }

    @Test
    fun `alternating bits are fully predictable`() {
        val s = symbols(IntArray(1024) { it % 2 })
        assertEquals(0.8882, EntropyEstimate.mcvBits(s, 1024, 1), 1e-3)
        assertEquals(1021, EntropyEstimate.lagPrediction(s, 1024).correct)
        assertEquals(1021, EntropyEstimate.markovPrediction(s, 1024, 1).correct)
        assertEquals(0, EntropyEstimate.minEntropyMilli(s, 1024, 1))
    }

    @Test
    fun `period three is caught by the lag predictor`() {
        val s = symbols(IntArray(1024) { if (it % 3 == 2) 1 else 0 })
        assertEquals(0.5044, EntropyEstimate.mcvBits(s, 1024, 1), 1e-3)
        assertEquals(1021, EntropyEstimate.lagPrediction(s, 1024).correct)
        val markov = EntropyEstimate.markovPrediction(s, 1024, 1)
        assertEquals(680, markov.correct)
        assertEquals(0.5089, EntropyEstimate.predictorBits(markov, 1), 1e-3)
        assertEquals(0, EntropyEstimate.minEntropyMilli(s, 1024, 1))
    }

    @Test
    fun `test bits as one bit symbols`() {
        val s = symbols(TestBits.bits(1024))
        assertEquals(526, s.count { it.toInt() == 0 }.coerceAtLeast(s.count { it.toInt() == 1 }))
        assertEquals(0.8522, EntropyEstimate.mcvBits(s, 1024, 1), 1e-3)
        val lag = EntropyEstimate.lagPrediction(s, 1024)
        assertEquals(507, lag.correct)
        assertEquals(0.9000, EntropyEstimate.predictorBits(lag, 1), 1e-3)
        val markov = EntropyEstimate.markovPrediction(s, 1024, 1)
        assertEquals(520, markov.correct)
        assertEquals(0.8662, EntropyEstimate.predictorBits(markov, 1), 1e-3)
        assertEquals(852, EntropyEstimate.minEntropyMilli(s, 1024, 1))
    }

    @Test
    fun `test bits as two bit symbols`() {
        val bits = TestBits.bits(8192)
        val s = ByteArray(4096) { ((bits[2 * it] shl 1) or bits[2 * it + 1]).toByte() }
        assertEquals(1.8447, EntropyEstimate.mcvBits(s, 4096, 2), 1e-3)
        val lag = EntropyEstimate.lagPrediction(s, 4096)
        assertEquals(1016, lag.correct)
        assertEquals(1.9132, EntropyEstimate.predictorBits(lag, 2), 1e-3)
        val markov = EntropyEstimate.markovPrediction(s, 4096, 2)
        assertEquals(1021, markov.correct)
        assertEquals(1.9065, EntropyEstimate.predictorBits(markov, 2), 1e-3)
        assertEquals(1844, EntropyEstimate.minEntropyMilli(s, 4096, 2))
    }

    @Test
    fun `a counting cycle looks uniform but is predictable`() {
        val s = symbols(IntArray(4096) { it % 4 })
        assertEquals(1.9028, EntropyEstimate.mcvBits(s, 4096, 2), 1e-3)
        assertEquals(4091, EntropyEstimate.lagPrediction(s, 4096).correct)
        assertEquals(4091, EntropyEstimate.markovPrediction(s, 4096, 2).correct)
        assertEquals(0, EntropyEstimate.minEntropyMilli(s, 4096, 2))
    }

    @Test
    fun `no correct guesses uses the one sided bound and the floor`() {
        // 1 − 0.01^(1/N) 比 2^−k 小：按 2^−k 封底，不会高于每符号的位数
        assertEquals(1.0, EntropyEstimate.predictorBits(EntropyEstimate.Prediction(0, 1023), 1), 1e-12)
        assertEquals(2.0, EntropyEstimate.predictorBits(EntropyEstimate.Prediction(0, 1023), 2), 1e-12)
        val pu = 1 - 0.01.pow(1.0 / 1023)
        assertEquals(-ln(pu) / ln(2.0), EntropyEstimate.predictorBits(EntropyEstimate.Prediction(0, 1023), 10), 1e-9)
    }
}
