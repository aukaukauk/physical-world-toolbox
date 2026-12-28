package dev.toolbox.feature.soundgen

import dev.toolbox.core.audio.AudioGenerator
import kotlin.math.sqrt

/**
 * 白噪、粉噪、布朗噪（单声道）。三种的均方根都是 [TARGET_RMS]（−12 dBFS，峰值大约到满幅），换种类时响度差不多；
 * 总音量由 [dev.toolbox.core.audio.AudioOutput.gain] 乘上去。
 *
 * - 白噪：xorshift 伪随机数，−1..1 均匀分布，每个采样独立，谱是平的。
 * - 粉噪：白噪过 Paul Kellet 的七级一阶滤波器组（[PinkFilter]），每倍频程 −3 dB，10 Hz 以上误差约 ±0.1 dB。
 * - 布朗噪：白噪过截止 [BROWN_CUTOFF_HZ] 的一阶低通（漏积分），每倍频程 −6 dB，没有直流漂移。
 *
 * 两个滤波器每个采样都在跑（只是不一定被选上），换种类时用 [CROSSFADE_SECONDS] 交叉淡变，滤波器不用从零「热身」。
 */
class NoiseGenerator(sampleRate: Int, seed: Long = 0x5EED_1234L) : AudioGenerator {

    @Volatile
    var kind: NoiseKind = NoiseKind.WHITE

    private val random = XorShift(seed)
    private val pink = PinkFilter()
    private val brown = BrownFilter(NoiseMath.onePole(BROWN_CUTOFF_HZ, sampleRate))
    private val whiteScale = (TARGET_RMS / NoiseMath.UNIFORM_SIGMA).toFloat()
    private val pinkScale = (TARGET_RMS / (NoiseMath.UNIFORM_SIGMA * pink.rmsGain())).toFloat()
    private val brownScale = (TARGET_RMS / (NoiseMath.UNIFORM_SIGMA * brown.rmsGain())).toFloat()

    private var current: NoiseKind = kind
    private var previous: NoiseKind = kind
    private val crossfadeFrames = (sampleRate * CROSSFADE_SECONDS).toInt().coerceAtLeast(1)
    private var crossfadeLeft = 0

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        val wanted = kind
        if (wanted != current) {
            previous = current
            current = wanted
            // 一次播放的开头（第 0 帧）直接用选好的种类，不从上次的种类淡过来
            crossfadeLeft = if (startFrame == 0L) 0 else crossfadeFrames
        }
        for (i in 0 until frames) {
            val w = random.nextUniform()
            val pinkValue = pink.next(w)
            val brownValue = brown.next(w)
            var v = pick(current, w, pinkValue, brownValue)
            if (crossfadeLeft > 0) {
                val k = crossfadeLeft.toFloat() / crossfadeFrames
                v = v * (1 - k) + pick(previous, w, pinkValue, brownValue) * k
                crossfadeLeft--
            }
            out[i] = v
        }
    }

    private fun pick(kind: NoiseKind, white: Float, pinkValue: Float, brownValue: Float): Float = when (kind) {
        NoiseKind.WHITE -> white * whiteScale
        NoiseKind.PINK -> pinkValue * pinkScale
        NoiseKind.BROWN -> brownValue * brownScale
    }

    companion object {
        /** 三种噪声的均方根（满幅 = 1）：−12 dBFS，峰值留出约 12 dB 余量。 */
        const val TARGET_RMS = 0.25
        const val CROSSFADE_SECONDS = 0.02

        /** 布朗噪积分器的截止频率：这以上每倍频程 −6 dB。 */
        const val BROWN_CUTOFF_HZ = 10.0
    }
}

/** xorshift64* 伪随机数：快、不分配内存，同一个种子出同一串数（测试可重复）。 */
internal class XorShift(seed: Long) {
    private var state = if (seed == 0L) 0x9E3779B97F4A7C15uL.toLong() else seed

    /** −1..1 均匀分布。 */
    fun nextUniform(): Float {
        var x = state
        x = x xor (x ushr 12)
        x = x xor (x shl 25)
        x = x xor (x ushr 27)
        state = x
        val r = x * 0x2545F4914F6CDD1DL
        // 取高 24 位，映射到 −1..1
        return ((r ushr 40).toFloat() / (1 shl 24).toFloat()) * 2f - 1f
    }
}

/**
 * Paul Kellet 的粉噪滤波器（「refined」版，七个一阶支路相加）：白噪进、每倍频程 −3 dB 的粉噪出。
 * 系数按 44.1 kHz 设计；在 48 kHz 下整条曲线在频率轴上平移不到 9%，斜率不变。
 */
internal class PinkFilter {
    private var b0 = 0f
    private var b1 = 0f
    private var b2 = 0f
    private var b3 = 0f
    private var b4 = 0f
    private var b5 = 0f
    private var b6 = 0f

    fun next(white: Float): Float {
        b0 = 0.99886f * b0 + white * 0.0555179f
        b1 = 0.99332f * b1 + white * 0.0750759f
        b2 = 0.96900f * b2 + white * 0.1538520f
        b3 = 0.86650f * b3 + white * 0.3104856f
        b4 = 0.55000f * b4 + white * 0.5329522f
        b5 = -0.7616f * b5 - white * 0.0168980f
        val out = b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362f
        b6 = white * 0.115926f
        return out
    }

    /** 单位方差白噪输入时输出的均方根：冲激响应能量开方。用一个新的实例算，不动自己的状态。 */
    fun rmsGain(): Double {
        val probe = PinkFilter()
        var energy = 0.0
        for (i in 0 until IMPULSE_FRAMES) {
            val h = probe.next(if (i == 0) 1f else 0f).toDouble()
            energy += h * h
        }
        return sqrt(energy)
    }

    private companion object {
        /** 最慢的支路时间常数约 880 个采样，2^16 个采样后已经衰减到可以忽略。 */
        const val IMPULSE_FRAMES = 1 shl 16
    }
}

/** 漏积分（一阶低通）：y = a·y + x。[a] 由截止频率算（[NoiseMath.onePole]）。 */
internal class BrownFilter(private val a: Double) {
    private var y = 0.0

    fun next(white: Float): Float {
        y = a * y + white
        return y.toFloat()
    }

    /** 单位方差白噪输入时输出的均方根：√(1 / (1 − a²))。 */
    fun rmsGain(): Double = sqrt(1.0 / (1.0 - a * a))
}
