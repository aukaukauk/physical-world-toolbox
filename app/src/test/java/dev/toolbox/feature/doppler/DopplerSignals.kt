package dev.toolbox.feature.doppler

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.random.Random

/** 测试用的合成录音：相位连续的单频声，频率可以随时换；可加固定种子的高斯白噪。 */
internal class ToneSource(private val rate: Int, private val noise: Double = 0.0, seed: Int = 11) {
    private var phase = 0.0
    private val random = Random(seed)

    /** 下 [count] 个采样：频率 [hz]、幅度 [amplitude]（0 就是静音，只剩噪声）。 */
    fun next(count: Int, hz: Double, amplitude: Double): FloatArray = FloatArray(count) {
        val x = amplitude * cos(phase) + if (noise > 0) noise * gaussian() else 0.0
        phase += 2 * PI * hz / rate
        if (phase >= 2 * PI) phase -= 2 * PI
        x.toFloat()
    }

    private fun gaussian(): Double {
        // Box–Muller
        val u = random.nextDouble().coerceAtLeast(1e-12)
        val v = random.nextDouble()
        return sqrt(-2 * ln(u)) * cos(2 * PI * v)
    }
}

/** 一帧录音的采样数：和麦克风一样每帧 20 ms。 */
internal fun frameSize(rate: Int): Int = rate / 50
