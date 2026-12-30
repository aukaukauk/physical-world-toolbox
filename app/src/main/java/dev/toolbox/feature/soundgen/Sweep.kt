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

    private val ratio = highHz / lowHz

    /** 这一轮扫频走到了几成（0..1）。[frame] 早于 [startFrame] 时算 0。 */
    fun progressAt(frame: Long): Double {
        val n = (frame - startFrame).coerceAtLeast(0) % durationFrames
        return n.toDouble() / durationFrames
    }

    /** 第 [frame] 帧的瞬时频率。 */
    fun frequencyAt(frame: Long): Double {
        return sweepHz(mode, progressAt(frame), lowHz, highHz, ratio)
    }
}

private fun sweepHz(mode: SweepMode, t: Double, low: Double, high: Double, ratio: Double): Double =
    when (mode) {
        SweepMode.LOG -> low * ratio.pow(t)
        SweepMode.LINEAR -> low + (high - low) * t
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

    // 请求线程准备参数。音频线程只填起点并发布，供界面读取的不可变快照由读者按需构造。
    private class Prepared(val settings: SweepSettings, rate: Int) {
        val duration = settings.seconds.toLong() * rate
        @Volatile var start = 0L
        @Volatile private var cached: SweepPlan? = null

        fun snapshot(): SweepPlan {
            val from = start
            val p = cached
            if (p != null && p.startFrame == from) return p
            return SweepPlan(from, duration, settings.mode).also { cached = it }
        }
    }

    @Volatile private var requested = Prepared(SweepSettings(), sampleRate)
    @Volatile private var playing: Prepared? = null

    var sweep: SweepSettings
        get() = requested.settings
        set(value) {
            if (requested.settings != value) requested = Prepared(value, sampleRate)
        }

    val plan: SweepPlan? get() = playing?.snapshot()
    internal val active: Boolean get() = playing != null

    private var phase = 0.0

    /** 下一次 [render] 从头扫起。只在音频线程上调用。 */
    fun restart() {
        playing = null
    }

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        // 新的一次播放：帧号从 0 重新数，上一次播放留下的安排（起点是上次的帧号）作废
        if (startFrame == 0L) {
            restart()
            phase = 0.0
        }
        val wanted = requested
        var p = playing
        if (p == null || wanted.settings != p.settings) {
            require(wanted.duration > 0)
            wanted.start = startFrame
            p = wanted
            playing = wanted
        }
        val length = p.duration
        val low = SweepMath.SWEEP_LOW_HZ
        val high = SweepMath.SWEEP_HIGH_HZ
        val mode = p.settings.mode
        // 下一帧只需加一，跨周期再回到零。每个缓冲都按帧号重新定位，不累计时间误差。
        var position = (startFrame - p.start).coerceAtLeast(0) % length
        for (i in 0 until frames) {
            out[i] = sin(2 * PI * phase).toFloat()
            phase += sweepHz(mode, position.toDouble() / length, low, high, high / low) / sampleRate
            if (++position == length) position = 0
            if (phase >= 1.0) phase -= 1.0
        }
    }
}
