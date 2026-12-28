package dev.toolbox.feature.soundgen

import kotlin.math.exp
import kotlin.math.sqrt

/** 噪声的种类。顺序即页面上选项的顺序。 */
enum class NoiseKind { WHITE, PINK, BROWN }

/** 噪声的纯计算。 */
object NoiseMath {
    /** 一阶低通（布朗噪的积分器）的极点：截止 [cutoffHz]。 */
    fun onePole(cutoffHz: Double, sampleRate: Int): Double = exp(-2.0 * Math.PI * cutoffHz / sampleRate)

    /** 均匀分布 −1..1 的标准差。 */
    val UNIFORM_SIGMA: Double = 1.0 / sqrt(3.0)
}
