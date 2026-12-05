package dev.toolbox.feature.noiserng

import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 一个窗口每符号有多少最小熵：按 SP 800-90B §6.3 的思路做的简化估计，三种取最小。
 *
 * - 最常见值（§6.3.1）。
 * - 滞后预测（§6.3.8）：只算「全局猜中率」那一部分。
 * - 一阶马尔可夫预测：从 §6.3.10 的 MultiMMC 简化成只看前一个符号。
 *
 * 省掉的：预测类估计里「最长连续猜中」的局部部分（要解方程；连续猜中的长串由重复计数检测和窗口最小值兜着），
 * 以及 §6.3 的其余估计（碰撞、马尔可夫链概率、压缩、t-tuple、LRS）。所以这不是「符合 90B」的估计，只是同一思路，
 * 可能偏高；计入时还要再封顶。
 *
 * 结果是「每符号多少位」；`*Milli` 版本乘 1000 向下取整，计入额一律用整数记账。
 */
object EntropyEstimate {
    /** 一种预测器在一个窗口上的成绩：猜了 [total] 次、猜中 [correct] 次。 */
    data class Prediction(val correct: Int, val total: Int)

    /** 最常见值估计：众数出现 c 次，`p_u = min(1, p̂ + z·√(p̂(1−p̂)/(L−1)))`，`H = −log₂ p_u`。 */
    fun mcvBits(symbols: ByteArray, size: Int, bitsPerSymbol: Int): Double {
        require(size >= 2) { "至少两个符号" }
        val counts = IntArray(1 shl bitsPerSymbol)
        for (i in 0 until size) counts[symbols[i].toInt()]++
        val p = counts.max().toDouble() / size
        val pu = min(1.0, p + NoiseParams.Z_ALPHA * sqrt(p * (1 - p) / (size - 1)))
        return -log2(pu)
    }

    /**
     * 滞后预测：每个符号用当前胜出的滞后 d（初值 1）预测 `s[i − d]`；然后给每个 d ≤ min(D, i) 记分，
     * 记分不低于胜出者时它成为新的胜出者（同分时后面的 d 胜，照 90B）。
     */
    fun lagPrediction(symbols: ByteArray, size: Int): Prediction {
        val depth = NoiseParams.LAG_DEPTH
        val score = IntArray(depth + 1)
        var winner = 1
        var correct = 0
        for (i in 1 until size) {
            val s = symbols[i]
            if (symbols[i - winner] == s) correct++
            val reach = min(depth, i)
            for (d in 1..reach) {
                if (symbols[i - d] == s) {
                    score[d]++
                    if (score[d] >= score[winner]) winner = d
                }
            }
        }
        return Prediction(correct, size - 1)
    }

    /**
     * 一阶马尔可夫预测：按转移计数，预测「前一个符号之后出现最多的那个」（同分取数值小的；
     * 这个前缀还没有计数时不预测、算猜错），然后把这次转移记上。
     */
    fun markovPrediction(symbols: ByteArray, size: Int, bitsPerSymbol: Int): Prediction {
        val n = 1 shl bitsPerSymbol
        val counts = IntArray(n * n)
        var correct = 0
        for (i in 1 until size) {
            val row = symbols[i - 1] * n
            var best = -1
            var bestCount = 0
            for (j in 0 until n) {
                if (counts[row + j] > bestCount) {
                    bestCount = counts[row + j]
                    best = j
                }
            }
            val s = symbols[i].toInt()
            if (best == s) correct++
            counts[row + s]++
        }
        return Prediction(correct, size - 1)
    }

    /**
     * 预测类估计换成每符号的熵：`P = C/N`，`P_u = min(1, P + z·√(P(1−P)/(N−1)))`（C = 0 时 `1 − 0.01^(1/N)`），
     * `H = −log₂ max(P_u, 2^−k)`：不会高于每符号的位数。
     */
    fun predictorBits(prediction: Prediction, bitsPerSymbol: Int): Double {
        val n = prediction.total
        require(n >= 2) { "至少两次预测" }
        val pu = if (prediction.correct == 0) {
            1 - 0.01.pow(1.0 / n)
        } else {
            val p = prediction.correct.toDouble() / n
            min(1.0, p + NoiseParams.Z_ALPHA * sqrt(p * (1 - p) / (n - 1)))
        }
        return -log2(max(pu, 2.0.pow(-bitsPerSymbol)))
    }

    fun mcv(symbols: ByteArray, size: Int, bitsPerSymbol: Int): Int = milli(mcvBits(symbols, size, bitsPerSymbol), bitsPerSymbol)

    fun lag(symbols: ByteArray, size: Int, bitsPerSymbol: Int): Int =
        milli(predictorBits(lagPrediction(symbols, size), bitsPerSymbol), bitsPerSymbol)

    fun markov(symbols: ByteArray, size: Int, bitsPerSymbol: Int): Int =
        milli(predictorBits(markovPrediction(symbols, size, bitsPerSymbol), bitsPerSymbol), bitsPerSymbol)

    /** 三种估计里最小的，千分之一位。 */
    fun minEntropyMilli(symbols: ByteArray, size: Int, bitsPerSymbol: Int): Int = minOf(
        mcv(symbols, size, bitsPerSymbol),
        lag(symbols, size, bitsPerSymbol),
        markov(symbols, size, bitsPerSymbol),
    )

    private fun milli(bits: Double, bitsPerSymbol: Int): Int = floor(bits * 1000).toInt().coerceIn(0, bitsPerSymbol * 1000)

    private fun log2(x: Double): Double = ln(x) / LN2

    private val LN2 = ln(2.0)
}
