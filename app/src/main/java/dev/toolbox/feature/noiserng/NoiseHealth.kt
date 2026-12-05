package dev.toolbox.feature.noiserng

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.pow

/**
 * SP 800-90B §4.4 两种连续健康检测的门限。只负责抓「坏掉」（卡住、大幅偏向），按保守的每符号熵定；
 * 正常但不太好的源由熵估计判成「熵不够」，不算检测没通过。
 *
 * 误报率 α = 2^−[alphaExp]。现在用的值（α = 2^−30）：麦克风 H = 0.5 时 RCT 61、APT 512 / 422；
 * 传感器每轴 H = 0.25 时 RCT 121、APT 1024 / 928。
 */
object HealthCutoffs {
    /** 重复计数检测：`C = 1 + ⌈alphaExp / H⌉`，[hMilli] 是 H 的千分之一位。 */
    fun rct(hMilli: Int, alphaExp: Int): Int {
        require(hMilli > 0) { "H 必须为正" }
        return 1 + (alphaExp * 1000 + hMilli - 1) / hMilli
    }

    /**
     * 适应比例检测：最小的 C 使 `Pr[Binomial(window, 2^−H) ≥ C] ≤ 2^−alphaExp`
     * （即 `1 + CRITBINOM(window, 2^−H, 1 − α)`）。在对数域从上往下累加二项分布的尾概率。
     */
    fun apt(window: Int, hMilli: Int, alphaExp: Int): Int {
        require(hMilli > 0 && window > 0) { "参数必须为正" }
        val p = 2.0.pow(-hMilli / 1000.0)
        val lnP = ln(p)
        val lnQ = ln1p(-p)
        val lnAlpha = -alphaExp * LN2
        val lnN = lnGamma(window + 1.0)
        var tail = Double.NEGATIVE_INFINITY
        for (k in window downTo 0) {
            val term = lnN - lnGamma(k + 1.0) - lnGamma(window - k + 1.0) + k * lnP + (window - k) * lnQ
            val next = logAdd(tail, term)
            if (next > lnAlpha) return k + 1
            tail = next
        }
        return 0
    }

    /** ln Γ(x)，x ≥ 1。Lanczos 近似（g = 7，9 项），相对误差约 1e−15。 */
    internal fun lnGamma(x: Double): Double {
        val z = x - 1.0
        var a = LANCZOS[0]
        val t = z + 7.5
        for (i in 1 until LANCZOS.size) a += LANCZOS[i] / (z + i)
        return HALF_LN_2PI + (z + 0.5) * ln(t) - t + ln(a)
    }

    private fun logAdd(a: Double, b: Double): Double {
        if (a == Double.NEGATIVE_INFINITY) return b
        if (b == Double.NEGATIVE_INFINITY) return a
        val m = max(a, b)
        return m + ln(exp(a - m) + exp(b - m))
    }

    private val LN2 = ln(2.0)
    private val HALF_LN_2PI = 0.5 * ln(2.0 * Math.PI)
    private val LANCZOS = doubleArrayOf(
        0.99999999999980993, 676.5203681218851, -1259.1392167224028, 771.32342877765313,
        -176.61502916214059, 12.507343278686905, -0.13857109526572012, 9.9843695780195716e-6,
        1.5056327351493116e-7,
    )
}

/**
 * 重复计数检测（SP 800-90B §4.4.1）：同一个符号连续出现（含第一个）达到 [cutoff] 次即失败，计数归 1 重来。
 */
class RepetitionCountTest(val cutoff: Int) {
    private var last = -1
    private var run = 0

    /** 送入一个符号；这一个让检测失败时返回 true。 */
    fun add(symbol: Int): Boolean {
        if (symbol == last) {
            run++
        } else {
            last = symbol
            run = 1
        }
        if (run >= cutoff) {
            run = 1
            return true
        }
        return false
    }

    fun reset() {
        last = -1
        run = 0
    }
}

/**
 * 适应比例检测（SP 800-90B §4.4.2）：每 [window] 个符号一个窗口，以窗口第一个符号为参照，
 * 窗口里和它相同的个数（含第一个）达到 [cutoff] 即失败（每个窗口最多报一次）。
 */
class AdaptiveProportionTest(val window: Int, val cutoff: Int) {
    private var reference = 0
    private var position = 0
    private var count = 0

    /** 送入一个符号；这一个让检测失败时返回 true。 */
    fun add(symbol: Int): Boolean {
        val before = count
        if (position == 0) {
            reference = symbol
            count = 1
        } else if (symbol == reference) {
            count++
        }
        val failed = count >= cutoff && (before < cutoff || position == 0)
        position++
        if (position == window) position = 0
        return failed
    }

    fun reset() {
        reference = 0
        position = 0
        count = 0
    }
}
