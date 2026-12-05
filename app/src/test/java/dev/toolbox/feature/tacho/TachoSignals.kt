package dev.toolbox.feature.tacho

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** 一个正弦分量：频率、幅度。 */
data class Tone(val hz: Double, val amplitude: Double)

/** 几个正弦叠在高斯白噪声（标准差 [sigma]）上，从第 [offset] 个采样算起。 */
fun toneSignal(rate: Int, samples: Int, tones: List<Tone>, sigma: Double, seed: Int = 7, offset: Long = 0): FloatArray {
    val r = Random(seed)
    return FloatArray(samples) { i ->
        val t = (offset + i).toDouble() / rate
        var x = gaussian(r) * sigma
        for (tone in tones) x += tone.amplitude * sin(2 * PI * tone.hz * t)
        x.toFloat()
    }
}

/** Box–Muller。 */
fun gaussian(r: Random): Double {
    var u = r.nextDouble()
    while (u <= 1e-300) u = r.nextDouble()
    return sqrt(-2.0 * ln(u)) * cos(2 * PI * r.nextDouble())
}

/** 风扇样的信号：105 Hz 和它的 2、3 倍。 */
val fanTones = listOf(Tone(105.0, 0.05), Tone(210.0, 0.03), Tone(315.0, 0.02))
