package dev.toolbox.feature.taptest

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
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
