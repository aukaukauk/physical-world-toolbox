package dev.toolbox.feature.taptest

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** 一个模态：频率、幅度、时间常数（秒）。 */
data class Mode(val hz: Double, val amplitude: Double, val tau: Double)

/** 合成的敲击信号：几个衰减正弦从 [startSample] 起叠在高斯白噪声（标准差 [sigma]）上，最后截到 ±1。 */
fun tapSignal(
    rate: Int,
    seconds: Double,
    startSample: Int,
    modes: List<Mode>,
    sigma: Double = 1e-4,
    seed: Int = 11,
): FloatArray {
    val r = Random(seed)
    return FloatArray((seconds * rate).toInt()) { n ->
        var x = r.nextGaussian() * sigma
        val t = (n - startSample).toDouble() / rate
        if (t >= 0) for (m in modes) x += m.amplitude * sin(2 * PI * m.hz * t) * exp(-t / m.tau)
        x.coerceIn(-1.0, 1.0).toFloat()
    }
}

/** Box–Muller。 */
fun Random.nextGaussian(): Double {
    var u = nextDouble()
    while (u <= 1e-300) u = nextDouble()
    val v = nextDouble()
    return kotlin.math.sqrt(-2.0 * kotlin.math.ln(u)) * kotlin.math.cos(2 * PI * v)
}

/** 高斯白噪声，标准差 [sigma]。 */
fun whiteNoise(count: Int, sigma: Double, seed: Int): DoubleArray {
    val r = Random(seed)
    return DoubleArray(count) { r.nextGaussian() * sigma }
}

/** 粉红噪声（每倍频程低 3 dB，Paul Kellet 的三极点近似），去均值后缩放到标准差 [sigma]。 */
fun pinkNoise(count: Int, sigma: Double, seed: Int): DoubleArray {
    val r = Random(seed)
    var b0 = 0.0
    var b1 = 0.0
    var b2 = 0.0
    val out = DoubleArray(count) {
        val v = r.nextGaussian()
        b0 = 0.99765 * b0 + v * 0.0990460
        b1 = 0.96300 * b1 + v * 0.2965164
        b2 = 0.57000 * b2 + v * 1.0526913
        b0 + b1 + b2 + v * 0.1848
    }
    val mean = out.average()
    var sumOfSquares = 0.0
    for (x in out) sumOfSquares += (x - mean) * (x - mean)
    val scale = sigma / sqrt(sumOfSquares / count)
    for (i in out.indices) out[i] = (out[i] - mean) * scale
    return out
}

/** 敲之前的那段环境声 [noise] 和截下来的这一下 [capture]，背景是连着的同一段噪声。 */
class NoisyTap(val noise: FloatArray, val capture: FloatArray) {
    /** 环境声去均值后的均方（和引擎的算法一样）。 */
    val noiseMeanSquare: Double = run {
        val mean = noise.average()
        noise.sumOf { (it - mean) * (it - mean) } / noise.size
    }
}

/**
 * [background] 的前 [noiseSamples] 个是敲之前的环境声，其余是截取：[modes] 从截取的第 [startSample] 个采样起
 * 叠上去（幅度都乘 [scale]），最后截到 ±1。
 */
fun noisyTap(background: DoubleArray, noiseSamples: Int, rate: Int, startSample: Int, modes: List<Mode>, scale: Double = 1.0): NoisyTap {
    val noise = FloatArray(noiseSamples) { background[it].toFloat() }
    val capture = FloatArray(background.size - noiseSamples) { n ->
        var x = background[noiseSamples + n]
        val t = (n - startSample).toDouble() / rate
        if (t >= 0) for (m in modes) x += scale * m.amplitude * sin(2 * PI * m.hz * t) * exp(-t / m.tau)
        x.coerceIn(-1.0, 1.0).toFloat()
    }
    return NoisyTap(noise, capture)
}
