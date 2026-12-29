package dev.toolbox.feature.soundgen

import dev.toolbox.core.audio.AudioGenerator
import dev.toolbox.core.fixed
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/** 扫频的设置（页面改，生成器下一个缓冲读到）。 */
data class SweepSettings(val mode: SweepMode = SweepMode.LOG, val seconds: Int = SweepMath.DEFAULT_SECONDS)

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
    val lowHz: Double = SweepMath.SWEEP_LOW_HZ,
    val highHz: Double = SweepMath.SWEEP_HIGH_HZ,
) {
    init {
        require(durationFrames > 0 && lowHz > 0 && highHz > lowHz)
    }

    internal val ratio = highHz / lowHz

    /** 对数扫频每步乘子 ratio^(1 / durationFrames)，热循环用乘法替代逐样本 pow。 */
    internal val logStep = ratio.pow(1.0 / durationFrames)

    /** 线性扫频每步增量。 */
    internal val linearStep = (highHz - lowHz) / durationFrames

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

/** 扫频的纯计算：范围、时长、频率的写法。单元测试覆盖。 */
object SweepMath {
    const val SWEEP_LOW_HZ = 20.0
    const val SWEEP_HIGH_HZ = 20_000.0
    const val MIN_SECONDS = 1
    const val MAX_SECONDS = 60
    const val DEFAULT_SECONDS = 10

    /** 主读数的数字和单位：「345」「Hz」，1 kHz 起「1.2」「kHz」。 */
    fun reading(hz: Double): Pair<String, String> =
        if (hz >= 999.5) fixed(hz / 1000, 1) to "kHz" else hz.roundToInt().toString() to "Hz"
}

/**
 * 扫频（单声道，峰值 ±1，和单音一样；总音量由 [dev.toolbox.core.audio.AudioOutput.gain] 乘上去）：正弦，瞬时频率按 [SweepPlan]
 * 从 20 Hz 走到 20 kHz，扫完从头再来。相位一直累加、不重置，所以连续；改模式或时长时从当前帧重新开始一轮。
 */
class SweepGenerator(private val sampleRate: Int) : AudioGenerator {

    @Volatile
    var sweep: SweepSettings = SweepSettings()

    /** 当前这一轮的安排（页面用它算「现在扫到哪」）；还没开始时为 null。 */
    @Volatile
    var plan: SweepPlan? = null
        private set

    private var phase = 0.0
    private var planned: SweepSettings? = null
    private val invRate = 1.0 / sampleRate
    private var lastN = -1L
    private var lastFreq = 0.0

    /** 下一次 [render] 从头扫起。只在音频线程上调用。 */
    fun restart() {
        plan = null
        planned = null
        lastN = -1L
    }

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        // 新的一次播放：帧号从 0 重新数，上一次播放留下的安排（起点是上次的帧号）作废
        if (startFrame == 0L) {
            restart()
            phase = 0.0
        }
        val settings = sweep
        var p = plan
        if (p == null || settings != planned) {
            p = SweepPlan(startFrame, settings.seconds.toLong() * sampleRate, settings.mode)
            plan = p
            planned = settings
            lastN = -1L
        }
        val duration = p.durationFrames
        val lowHz = p.lowHz
        val twoPi = 2.0 * PI
        var ph = phase
        var rel = startFrame - p.startFrame
        var n = if (rel >= 0L) rel % duration else 0L
        var freq = lastFreq
        var prevN = lastN
        if (p.mode == SweepMode.LOG) {
            val step = p.logStep
            val ratio = p.ratio
            val invDur = 1.0 / duration
            for (i in 0 until frames) {
                out[i] = sin(twoPi * ph).toFloat()
                if (rel < 0L) {
                    freq = lowHz
                    prevN = 0L
                } else {
                    // 每 256 帧用精确 pow 重锚，其余帧用递推乘法：误差 < 3e-14，同时减少 99.6% 的 pow 调用
                    if (n == 0L) {
                        freq = lowHz
                    } else if (n == prevN + 1L && (n and 255L) != 0L) {
                        freq *= step
                    } else {
                        freq = lowHz * ratio.pow(n * invDur)
                    }
                    prevN = n
                    n++
                    if (n == duration) n = 0L
                }
                rel++
                ph += freq * invRate
                if (ph >= 1.0) ph -= 1.0
            }
        } else {
            val step = p.linearStep
            for (i in 0 until frames) {
                out[i] = sin(twoPi * ph).toFloat()
                if (rel < 0L) {
                    freq = lowHz
                    prevN = 0L
                } else {
                    freq = lowHz + step * n
                    prevN = n
                    n++
                    if (n == duration) n = 0L
                }
                rel++
                ph += freq * invRate
                if (ph >= 1.0) ph -= 1.0
            }
        }
        phase = ph
        lastFreq = freq
        lastN = prevN
    }
}
