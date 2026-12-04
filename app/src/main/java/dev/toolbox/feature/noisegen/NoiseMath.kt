package dev.toolbox.feature.noisegen

import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 信号类型。顺序即页面上选项组的顺序。 */
enum class NoiseKind { WHITE, PINK, BROWN, SWEEP }

/** 扫频的频率怎么随时间走。 */
enum class SweepMode {
    /** 对数：每个倍频程用的时间一样（20→40 Hz 和 10→20 kHz 一样长），找共振常用。 */
    LOG,

    /** 线性：每秒走过的赫兹数一样，大部分时间花在高频。 */
    LINEAR,
}

/**
 * 一次扫频的安排：从第 [startFrame] 帧开始，每 [durationFrames] 帧从 [lowHz] 扫到 [highHz]，扫完从头再来。
 * 生成器在音频线程上按它算瞬时频率，页面按此刻放到的帧号用同一个函数算「现在扫到哪」。纯数据，单元测试覆盖。
 */
data class SweepPlan(
    val startFrame: Long,
    val durationFrames: Long,
    val mode: SweepMode,
    val lowHz: Double = NoiseMath.SWEEP_LOW_HZ,
    val highHz: Double = NoiseMath.SWEEP_HIGH_HZ,
) {
    init {
        require(durationFrames > 0 && lowHz > 0 && highHz > lowHz)
    }

    private val ratio = highHz / lowHz

    /** 这一轮扫频走到了几成（0..1）。[frame] 早于 [startFrame] 时算 0。 */
    fun progressAt(frame: Long): Double {
        val n = (frame - startFrame).coerceAtLeast(0) % durationFrames
        return n.toDouble() / durationFrames
    }

    /** 第 [frame] 帧的瞬时频率。 */
    fun frequencyAt(frame: Long): Double {
        val t = progressAt(frame)
        return when (mode) {
            SweepMode.LOG -> lowHz * ratio.pow(t)
            SweepMode.LINEAR -> lowHz + (highHz - lowHz) * t
        }
    }
}

/** 噪声 / 扫频的纯计算：理论频谱、格式化、扫频时长。单元测试覆盖。 */
object NoiseMath {
    const val SWEEP_LOW_HZ = 20.0
    const val SWEEP_HIGH_HZ = 20_000.0
    const val MIN_SWEEP_SECONDS = 1
    const val MAX_SWEEP_SECONDS = 60
    const val DEFAULT_SWEEP_SECONDS = 10

    /** 主读数区的柱子数：20 Hz–20 kHz 按对数等分。 */
    const val BARS = 32

    /** 柱高对应的分贝范围：顶端 +30 dB，底端 −40 dB（相对同样总功率的白噪的谱密度）。 */
    private const val TOP_DB = 30.0
    private const val BOTTOM_DB = -40.0
    private const val MIN_BAR = 0.04f

    fun stepSweepSeconds(seconds: Int, up: Boolean): Int =
        (seconds + if (up) 1 else -1).coerceIn(MIN_SWEEP_SECONDS, MAX_SWEEP_SECONDS)

    /** 第 [index] 根柱子的中心频率（对数等分 20 Hz–20 kHz）。 */
    fun barCenterHz(index: Int, bars: Int = BARS): Double =
        SWEEP_LOW_HZ * (SWEEP_HIGH_HZ / SWEEP_LOW_HZ).pow((index + 0.5) / bars)

    /** [hz] 落在第几根柱子；范围外为 −1。 */
    fun barIndex(hz: Double, bars: Int = BARS): Int {
        if (!hz.isFinite() || hz < SWEEP_LOW_HZ || hz > SWEEP_HIGH_HZ) return -1
        val t = ln(hz / SWEEP_LOW_HZ) / ln(SWEEP_HIGH_HZ / SWEEP_LOW_HZ)
        return (t * bars).toInt().coerceIn(0, bars - 1)
    }

    /**
     * 理论上的功率谱密度（每赫兹），dB，相对「同样总功率（20 Hz–20 kHz）的白噪」：
     * 白噪 0 dB 一条平线；粉噪每倍频程 −3 dB；布朗噪每倍频程 −6 dB。扫频没有固定的谱，返回 null。
     */
    fun densityDb(kind: NoiseKind, hz: Double): Double? {
        val f0 = SWEEP_LOW_HZ
        val f1 = SWEEP_HIGH_HZ
        val white = 1.0 / (f1 - f0)
        val density = when (kind) {
            NoiseKind.WHITE -> white
            NoiseKind.PINK -> 1.0 / (hz * ln(f1 / f0))
            NoiseKind.BROWN -> 1.0 / (hz * hz * (1.0 / f0 - 1.0 / f1))
            NoiseKind.SWEEP -> return null
        }
        return 10.0 * log10(density / white)
    }

    /** 主读数区每根柱子的高度（0..1），按 [densityDb] 画：这是生成器设计的谱形，不是实测的。扫频返回全低的柱子。 */
    fun barHeights(kind: NoiseKind, bars: Int = BARS): FloatArray = FloatArray(bars) { i ->
        val db = densityDb(kind, barCenterHz(i, bars)) ?: return@FloatArray MIN_BAR
        ((db - BOTTOM_DB) / (TOP_DB - BOTTOM_DB)).toFloat().coerceIn(MIN_BAR, 1f)
    }

    /** 「345 Hz」「1.2 kHz」。 */
    fun formatHz(hz: Double): String =
        if (hz >= 1000) String.format(Locale.ROOT, "%.1f kHz", hz / 1000) else "${hz.roundToInt()} Hz"

    /** 「10 s」。 */
    fun formatSeconds(seconds: Int): String = "$seconds s"

    /** 一阶低通（布朗噪的积分器）的极点：截止 [cutoffHz]。 */
    fun onePole(cutoffHz: Double, sampleRate: Int): Double = exp(-2.0 * Math.PI * cutoffHz / sampleRate)

    /** 均匀分布 −1..1 的标准差。 */
    val UNIFORM_SIGMA: Double = 1.0 / sqrt(3.0)
}
