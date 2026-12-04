package dev.toolbox.feature.noisegen

import dev.toolbox.core.audio.AudioGenerator
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/** 扫频的设置（页面改，生成器下一个缓冲读到）。 */
data class SweepSettings(val mode: SweepMode = SweepMode.LOG, val seconds: Int = NoiseMath.DEFAULT_SWEEP_SECONDS)

/**
 * 白噪、粉噪、布朗噪和扫频（单声道）。四种信号的均方根都是 [TARGET_RMS]（−12 dBFS），换类型时响度差不多；
 * 总音量由 [dev.toolbox.core.audio.AudioOutput.gain] 乘上去。
 *
 * - 白噪：xorshift 伪随机数，−1..1 均匀分布，每个采样独立，谱是平的。
 * - 粉噪：白噪过 Paul Kellet 的七级一阶滤波器组（[PinkFilter]），每倍频程 −3 dB，10 Hz 以上误差约 ±0.1 dB。
 * - 布朗噪：白噪过截止 [BROWN_CUTOFF_HZ] 的一阶低通（漏积分），每倍频程 −6 dB，没有直流漂移。
 * - 扫频：正弦，瞬时频率按 [SweepPlan] 从 20 Hz 走到 20 kHz，扫完从头再来。相位一直累加、不重置，所以连续；
 *   改模式或时长时从当前帧重新开始一轮。
 *
 * 两个滤波器每个采样都在跑（只是不一定被选上），换类型时用 [CROSSFADE_SECONDS] 交叉淡变，滤波器不用从零「热身」。
 */
class NoiseGenerator(private val sampleRate: Int, seed: Long = 0x5EED_1234L) : AudioGenerator {

    @Volatile
    var kind: NoiseKind = NoiseKind.WHITE

    @Volatile
    var sweep: SweepSettings = SweepSettings()

    /** 当前这一轮扫频的安排（页面用它算「现在扫到哪」）；还没开始扫频时为 null。 */
    @Volatile
    var plan: SweepPlan? = null
        private set

    private val random = XorShift(seed)
    private val pink = PinkFilter()
    private val brown = BrownFilter(NoiseMath.onePole(BROWN_CUTOFF_HZ, sampleRate))
    private val whiteScale = (TARGET_RMS / NoiseMath.UNIFORM_SIGMA).toFloat()
    private val pinkScale = (TARGET_RMS / (NoiseMath.UNIFORM_SIGMA * pink.rmsGain())).toFloat()
    private val brownScale = (TARGET_RMS / (NoiseMath.UNIFORM_SIGMA * brown.rmsGain())).toFloat()
    private val sweepAmplitude = TARGET_RMS * sqrt(2.0)

    private var current: NoiseKind = kind
    private var previous: NoiseKind = kind
    private val crossfadeFrames = (sampleRate * CROSSFADE_SECONDS).toInt().coerceAtLeast(1)
    private var crossfadeLeft = 0
    private var sweepPhase = 0.0
    private var sweepSettings: SweepSettings? = null

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        if (startFrame == 0L) {
            // 新的一次播放：帧号从 0 重新数，上一次播放留下的扫频安排（起点是上次的帧号）作废
            plan = null
            sweepSettings = null
            sweepPhase = 0.0
        }
        val wanted = kind
        if (wanted != current) {
            previous = current
            current = wanted
            // 一次播放的开头（第 0 帧）直接用选好的类型，不从上次的类型淡过来
            crossfadeLeft = if (startFrame == 0L) 0 else crossfadeFrames
        }
        val sweeping = current == NoiseKind.SWEEP || (crossfadeLeft > 0 && previous == NoiseKind.SWEEP)
        val settings = sweep
        var p = plan
        if (sweeping && (p == null || settings != sweepSettings)) {
            // 开始扫频、或改了模式 / 时长：从这一帧起重新扫一轮
            p = SweepPlan(startFrame, settings.seconds.toLong() * sampleRate, settings.mode)
            plan = p
            sweepSettings = settings
        } else if (!sweeping && p != null) {
            plan = null
            sweepSettings = null
            p = null
        }
        for (i in 0 until frames) {
            val w = random.nextUniform()
            val pinkValue = pink.next(w)
            val brownValue = brown.next(w)
            var sweepValue = 0.0
            if (p != null) {
                sweepValue = sin(2 * PI * sweepPhase) * sweepAmplitude
                sweepPhase += p.frequencyAt(startFrame + i) / sampleRate
                if (sweepPhase >= 1.0) sweepPhase -= 1.0
            }
            var v = pick(current, w, pinkValue, brownValue, sweepValue)
            if (crossfadeLeft > 0) {
                val k = crossfadeLeft.toFloat() / crossfadeFrames
                v = v * (1 - k) + pick(previous, w, pinkValue, brownValue, sweepValue) * k
                crossfadeLeft--
            }
            out[i] = v
        }
    }

    private fun pick(kind: NoiseKind, white: Float, pinkValue: Float, brownValue: Float, sweepValue: Double): Float = when (kind) {
        NoiseKind.WHITE -> white * whiteScale
        NoiseKind.PINK -> pinkValue * pinkScale
        NoiseKind.BROWN -> brownValue * brownScale
        NoiseKind.SWEEP -> sweepValue.toFloat()
    }

    companion object {
        /** 四种信号的均方根（满幅 = 1）：−12 dBFS，峰值留出约 12 dB 余量。 */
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
