package dev.toolbox.feature.pairrange

import dev.toolbox.feature.sonar.MatchedFilter
import dev.toolbox.feature.sonar.SonarMath
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * 录音里听到的一声 chirp。
 *
 * @property timeSeconds chirp 第一个采样到达的时刻（从上次重置起，按录音采样数 ÷ 采样率算）。
 * @property amplitude 相关峰相对模板能量的值，约等于录到的 chirp 的幅度（满幅为 1）。
 * @property snrDb 相关峰比这一块包络中位数高多少 dB。
 */
data class ChirpEvent(val timeSeconds: Double, val amplitude: Double, val snrDb: Double)

/**
 * 连续录音里逐块找 chirp（纯计算，不碰 Android，单元测试覆盖）。
 *
 * 录音按 [PairMath.HOP] 一块往前走，第 n 块从绝对采样 n·HOP 开始做 [PairMath.FFT_SIZE] 点匹配滤波，
 * 只看包络下标 [back, back + HOP)，所以每个绝对位置恰好被检查一次。一块里最强的峰够高、又是局部极大时算听到一声；
 * 再往回 [PairMath.BACK_SECONDS] 内找够强的更早的峰当首达路径（墙面、桌面的反射可能比直达声还强）。
 * 一声正好在两块交界时两边可能各报一次，相差不到 [PairMath.DEDUPE_SECONDS] 的只留前一个。
 *
 * 不是线程安全的；每次测量新建一个，只在同一个协程里用。
 */
class ChirpDetector(private val sampleRate: Int) {
    private val template = PairMath.chirp(sampleRate, amplitude = 1.0)
    private val templateEnergy = template.sumOf { it.toDouble() * it }
    private val filter = MatchedFilter(template, PairMath.FFT_SIZE)
    private val size = filter.size
    private val hop = PairMath.HOP
    private val back = (PairMath.BACK_SECONDS * sampleRate).roundToInt()
    private val gap = (PairMath.PATH_GAP_SECONDS * sampleRate).roundToInt()
    private val dedupe = PairMath.DEDUPE_SECONDS
    private val envelope = DoubleArray(size)

    /** 录音缓冲：`buffer[0]` 是第 [bufferStart] 个采样（从上次重置起算）。 */
    private var buffer = FloatArray(size * 2)
    private var count = 0
    private var bufferStart = 0L

    /** 下一块的起点（绝对采样号）。 */
    private var blockStart = 0L

    private var lastEventTime = Double.NEGATIVE_INFINITY

    /** 从上次重置起收到的采样数。 */
    val receivedSamples: Long get() = bufferStart + count

    /** 收进一段录音，返回这段录音让哪些块凑齐了、里面听到的 chirp（按时间先后）。 */
    fun push(samples: FloatArray): List<ChirpEvent> {
        append(samples)
        val events = mutableListOf<ChirpEvent>()
        while (bufferStart + count >= blockStart + size) {
            analyze()?.let(events::add)
            blockStart += hop
            discardBefore(blockStart)
        }
        return events
    }

    /** 录音断了（丢了数据）或换了采样率以外的从头再来：采样号从 0 重新数。 */
    fun reset() {
        count = 0
        bufferStart = 0L
        blockStart = 0L
        lastEventTime = Double.NEGATIVE_INFINITY
    }

    private fun append(samples: FloatArray) {
        if (count + samples.size > buffer.size) buffer = buffer.copyOf(maxOf(buffer.size * 2, count + samples.size))
        samples.copyInto(buffer, count)
        count += samples.size
    }

    private fun analyze(): ChirpEvent? {
        filter.envelope(buffer, (blockStart - bufferStart).toInt(), envelope)
        val from = back
        val to = back + hop
        var kmax = from
        for (k in from + 1 until to) if (envelope[k] > envelope[kmax]) kmax = k
        val peak = envelope[kmax]
        // 最大值要是局部极大：峰正好在两块交界上时，前一块的最大值落在主瓣的上升沿，留给下一块报
        if (!(peak >= envelope[kmax - 1] && peak > envelope[kmax + 1])) return null
        val floor = SonarMath.median(envelope, from, to)
        if (peak < floor * PairMath.DETECT_RATIO || peak < templateEnergy * PairMath.MIN_AMPLITUDE) return null
        val first = firstPath(kmax, peak)
        val position = first + SonarMath.parabolicOffset(envelope[first - 1], envelope[first], envelope[first + 1])
        val time = (blockStart + position) / sampleRate
        if (time - lastEventTime < dedupe) return null
        lastEventTime = time
        val value = envelope[first]
        return ChirpEvent(
            timeSeconds = time,
            amplitude = value / templateEnergy,
            snrDb = if (floor > 0.0) 20 * log10(value / floor) else Double.POSITIVE_INFINITY,
        )
    }

    /** 比最强峰早 [back] 以内、早于 [gap] 以上、够强的第一个局部极大；没有就是最强峰自己。 */
    private fun firstPath(kmax: Int, peak: Double): Int {
        val min = peak * PairMath.FIRST_PATH_RATIO
        for (k in maxOf(1, kmax - back)..kmax - gap) {
            val v = envelope[k]
            if (v >= envelope[k - 1] && v > envelope[k + 1] && v >= min) return k
        }
        return kmax
    }

    private fun discardBefore(absolute: Long) {
        val drop = (absolute - bufferStart).coerceIn(0L, count.toLong()).toInt()
        if (drop == 0) return
        buffer.copyInto(buffer, 0, drop, count)
        count -= drop
        bufferStart += drop
    }
}
