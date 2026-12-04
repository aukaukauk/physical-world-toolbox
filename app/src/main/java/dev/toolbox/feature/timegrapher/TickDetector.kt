package dev.toolbox.feature.timegrapher

import dev.toolbox.feature.actimer.AmbientTracker
import dev.toolbox.feature.actimer.AudioFilters
import dev.toolbox.feature.sound.Biquad
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * 听到的一声嘀嗒。
 *
 * @property sample 起点在输入采样序号轴上的位置（带小数，[dev.toolbox.feature.actimer.SampleClock] 的序号）。
 * @property peak 这一声包络的峰值（滤波后的幅度）。
 * @property snippet 包络的一段：起点前 [TickDetector.SNIPPET_LEAD_SECONDS] 到起点后 [TickDetector.SNIPPET_LENGTH_SECONDS]，
 *   采样率 [TickDetector.envelopeRate]。算摆幅时按奇偶分别平均。
 */
class Beat(val sample: Double, val peak: Float, val snippet: FloatArray)

/**
 * 机械表嘀嗒声的检测。纯 Kotlin，单元测试用已知摆频和偏振的合成嘀嗒序列验证。
 *
 * 1. 高通 [HIGH_PASS_HZ]（4 阶巴特沃斯）：嘀嗒声是很短的金属撞击，能量大多在几 kHz 以上；人声、空调、车流在低频。
 * 2. 包络：|y| 每 [DECIMATION] 个采样取平均（48 kHz 时包络是 12 kHz，一格约 83 µs）。
 * 3. 噪声：包络按 5 ms 一块的平均，往下跟得快、往上慢（[AmbientTracker]，同声学秒表）；数字静音的块不算，
 *    头 [WARMUP_BLOCKS] 块取中位数、不检测。
 * 4. 一声：包络超过噪声的 [DETECT_FACTOR] 倍开始，之后 [PEAK_WINDOW_SECONDS] 里找峰值；峰值不到噪声的 [PEAK_FACTOR] 倍的不算。
 *    起点取「噪声 + [ONSET_FRACTION] ×（峰值 − 噪声）」第一次被越过的时刻，在两个包络格之间线性插值。
 *    一声里有好几下（擒纵叉解锁、冲击、落下），起点一般落在第一下；同一只表每一声的样子几乎一样，起点的定义前后一致就行。
 * 5. 起点之后 [REFRACTORY_SECONDS] 内不再算新的一声（36000 次/时也有 100 ms 一声）。
 *
 * 有状态、不是线程安全的。
 */
class TickDetector(val sampleRateHz: Int) {
    private val filters: List<Biquad> = AudioFilters.highPass4(HIGH_PASS_HZ, sampleRateHz)

    /** 包络的采样率。 */
    val envelopeRate: Double = sampleRateHz.toDouble() / DECIMATION

    private fun envSamples(seconds: Double) = max(1, (seconds * envelopeRate).roundToInt())

    private val ring = FloatArray(envSamples(RING_SECONDS))
    private val noiseBlock = envSamples(NOISE_BLOCK_SECONDS)
    private val peakWindow = envSamples(PEAK_WINDOW_SECONDS)
    private val onsetLookback = envSamples(ONSET_LOOKBACK_SECONDS)
    private val refractory = envSamples(REFRACTORY_SECONDS)
    private val snippetLead = envSamples(SNIPPET_LEAD_SECONDS)
    private val snippetLength = snippetLead + envSamples(SNIPPET_LENGTH_SECONDS)

    private var acc = 0.0
    private var accCount = 0

    /** 下一个包络格的序号（从 [reset] 起算）和它对应的第一个输入采样。 */
    private var envIndex = 0L
    private var origin = Long.MIN_VALUE

    private var blockSum = 0.0
    private var blockFill = 0
    private val noiseTracker = AmbientTracker(NOISE_FALL, NOISE_RISE_DB_PER_S * NOISE_BLOCK_SECONDS, warmupBlocks = WARMUP_BLOCKS)
    private val noiseDb: Double get() = noiseTracker.db

    private enum class State { IDLE, PEAK, SNIPPET }

    private var state = State.IDLE
    private var crossIndex = 0L
    private var peak = 0f
    private var peakIndex = 0L
    private var onset = 0.0
    private var snippetEnd = 0L
    private var lastOnset = Long.MIN_VALUE / 2

    /** 现在的包络噪声（滤波后幅度的平均）；还没有数据时为 NaN。 */
    val noise: Double get() = if (noiseDb.isNaN()) Double.NaN else 10.0.pow(noiseDb / 20)

    /** 最近一次 [process] 里完成的嘀嗒声。 */
    val beats = ArrayList<Beat>()

    /** 处理一帧，[start] 是这一帧第一个采样的序号，必须和上一帧首尾相接；不连续时先 [reset]。 */
    fun process(samples: FloatArray, start: Long) {
        beats.clear()
        if (origin == Long.MIN_VALUE) origin = start
        for (s in samples) {
            var y = s.toDouble()
            for (f in filters) y = f.process(y)
            acc += abs(y)
            if (++accCount == DECIMATION) {
                onEnvelope((acc / DECIMATION).toFloat())
                acc = 0.0
                accCount = 0
            }
        }
    }

    fun reset() {
        filters.forEach { it.reset() }
        ring.fill(0f)
        acc = 0.0
        accCount = 0
        envIndex = 0L
        origin = Long.MIN_VALUE
        blockSum = 0.0
        blockFill = 0
        noiseTracker.reset()
        state = State.IDLE
        lastOnset = Long.MIN_VALUE / 2
        beats.clear()
    }

    private fun onEnvelope(v: Float) {
        val m = envIndex++
        ring[(m % ring.size).toInt()] = v
        blockSum += v
        if (++blockFill == noiseBlock) {
            trackNoise(blockSum / noiseBlock)
            blockSum = 0.0
            blockFill = 0
        }
        if (noiseTracker.blocks < WARMUP_BLOCKS || m < ring.size / 4) return
        val n = noise
        when (state) {
            State.IDLE -> if (m - lastOnset >= refractory && v > max(n * DETECT_FACTOR, ABSOLUTE_FLOOR)) {
                state = State.PEAK
                crossIndex = m
                peak = v
                peakIndex = m
            }
            State.PEAK -> {
                if (v > peak) {
                    peak = v
                    peakIndex = m
                }
                if (m >= crossIndex + peakWindow) {
                    if (peak < n * PEAK_FACTOR) {
                        // 噪声里偶然冒出来的一下，不算；也不占不应期
                        state = State.IDLE
                    } else {
                        onset = findOnset(n)
                        lastOnset = onset.toLong()
                        snippetEnd = onset.roundToLong() - snippetLead + snippetLength
                        state = State.SNIPPET
                    }
                }
            }
            State.SNIPPET -> if (m >= snippetEnd) {
                emit()
                state = State.IDLE
            }
        }
    }

    private fun trackNoise(mean: Double) {
        noiseTracker.add(20.0 * log10(max(mean, 1e-12)))
    }

    /** 从越过检测线之前一点到峰值，找第一次越过起点电平的位置（包络格序号，带小数）。 */
    private fun findOnset(n: Double): Double {
        val level = (n + ONSET_FRACTION * (peak - n)).toFloat()
        val from = max(crossIndex - onsetLookback, max(lastOnset + 1, envIndex - ring.size + 1))
        var m = from
        while (m <= peakIndex) {
            val v = at(m)
            if (v >= level) {
                if (m == from) return m.toDouble()
                val prev = at(m - 1)
                val frac = if (v > prev) ((level - prev) / (v - prev)).toDouble() else 1.0
                return m - 1 + frac.coerceIn(0.0, 1.0)
            }
            m++
        }
        return peakIndex.toDouble()
    }

    private fun at(m: Long): Float = ring[(m % ring.size).toInt()]

    private fun emit() {
        val first = onset.roundToLong() - snippetLead
        val snippet = FloatArray(snippetLength) { at(first + it) }
        // 包络格 m 是输入采样 [origin + m·D, origin + (m+1)·D) 的平均，它的时刻取中点
        val sample = origin + onset * DECIMATION + (DECIMATION - 1) / 2.0
        beats += Beat(sample, peak, snippet)
    }

    companion object {
        const val HIGH_PASS_HZ = 2_500.0
        const val DECIMATION = 4
        const val RING_SECONDS = 0.25
        const val NOISE_BLOCK_SECONDS = 0.005
        const val NOISE_FALL = 0.1
        const val NOISE_RISE_DB_PER_S = 3.0
        const val WARMUP_BLOCKS = 20

        const val DETECT_FACTOR = 3.0
        const val PEAK_FACTOR = 6.0
        const val ONSET_FRACTION = 0.3
        const val PEAK_WINDOW_SECONDS = 0.020
        const val ONSET_LOOKBACK_SECONDS = 0.005
        const val REFRACTORY_SECONDS = 0.045

        const val SNIPPET_LEAD_SECONDS = 0.003
        const val SNIPPET_LENGTH_SECONDS = 0.032

        /** 包络的绝对下限：数字静音时一点点舍入误差不算一声。 */
        const val ABSOLUTE_FLOOR = 1e-5
    }
}
