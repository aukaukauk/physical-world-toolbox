package dev.toolbox.feature.dtmf

import kotlin.math.PI
import kotlin.math.cos

/**
 * 把听到的声音解成按键。不依赖 Android，单元测试覆盖。
 *
 * 每 [HOP_SECONDS] 看一次最近 [WINDOW_SECONDS] 的采样（加汉宁窗）：用 Goertzel 算八个频率上的能量，
 * 低频组、高频组各挑最强的一个。这一次算「听到某个键」要同时满足：
 * - 两个音都够响（幅度 ≥ [MIN_AMPLITUDE]）；
 * - 各自比同组里第二强的高出 [GROUP_RATIO] 倍（能量）；
 * - 两个音的能量相差不超过 [MAX_TWIST] 倍（扬声器、麦克风的频响不平，放得比电话线上宽）；
 * - 两个音加起来占这一段总能量的 [MIN_PURITY] 以上（说话、音乐的能量散在很多频率上，过不了这一条）。
 *
 * 同一个键连着 [CONFIRM_HOPS] 次才算数，报一次；之后直到它停下（连着 [RELEASE_HOPS] 次没听到，
 * 或者能量掉到这次最响时的 [RELEASE_RATIO] 以下）才能报下一个，所以按住不放只算一下，连按两下同一个键算两下。
 * 停下以后还拖着尾音（回声）的，要重新响起来（比尾音里最弱的一次高出 [REARM_RATIO] 倍）才算又按了一下。
 *
 * 用法：一个麦克风会话一个实例，每来一帧调 [process]。里面的缓冲都在构造时分配好。
 */
class DtmfDecoder(private val sampleRate: Int) {

    private val window = (sampleRate * WINDOW_SECONDS).toInt()
    private val hop = (sampleRate * HOP_SECONDS).toInt()
    private val hann = FloatArray(window) { (0.5 - 0.5 * cos(2 * PI * it / window)).toFloat() }
    private val ring = FloatArray(window)
    private var writeAt = 0
    private var filled = 0
    private var sinceHop = 0

    private val coefficients = DoubleArray(TONES) { 2 * cos(2 * PI * hz(it) / sampleRate) }
    private val s1 = DoubleArray(TONES)
    private val s2 = DoubleArray(TONES)
    private val power = DoubleArray(TONES)

    private var candidate = -1
    private var run = 0
    private var confirmed = -1
    private var offRun = 0
    private var peak = 0.0

    /** 刚停下的键还拖着尾音（回声）时记着它，[trough] 是尾音里最弱的一次：要比它响出 [REARM_RATIO] 倍才算又按了一下。 */
    private var tail = -1
    private var trough = 0.0

    /** 最近一次分析里两个音的能量和（没听到键时是 0）。 */
    private var tonePower = 0.0

    /** 正在响的键（已经确认的）；没有为 null。 */
    val current: DtmfKey? get() = if (confirmed >= 0) DtmfKey.entries[confirmed] else null

    /**
     * 喂一段采样（−1..1）。每确认一个新的键调用一次 [onKey]。
     */
    fun process(samples: FloatArray, onKey: (DtmfKey) -> Unit) {
        for (sample in samples) {
            ring[writeAt] = sample
            writeAt = if (writeAt + 1 == window) 0 else writeAt + 1
            if (filled < window) filled++
            if (++sinceHop >= hop && filled == window) {
                sinceHop = 0
                step(analyze(), onKey)
            }
        }
    }

    /** 这一段里听到的键的序号；没有为 −1。 */
    private fun analyze(): Int {
        s1.fill(0.0)
        s2.fill(0.0)
        var total = 0.0
        var at = writeAt
        for (n in 0 until window) {
            val x = (ring[at] * hann[n]).toDouble()
            at = if (at + 1 == window) 0 else at + 1
            total += x * x
            for (t in 0 until TONES) {
                val s0 = x + coefficients[t] * s1[t] - s2[t]
                s2[t] = s1[t]
                s1[t] = s0
            }
        }
        for (t in 0 until TONES) power[t] = s1[t] * s1[t] + s2[t] * s2[t] - coefficients[t] * s1[t] * s2[t]
        tonePower = 0.0
        val low = strongest(0)
        val high = strongest(GROUP)
        if (low < 0 || high < 0) return -1
        val pl = power[low]
        val ph = power[high]
        // 汉宁窗的相干增益是 0.5：幅度 A 的正弦给出 |X| = A·N/4
        val floor = MIN_AMPLITUDE * window / 4
        if (pl < floor * floor || ph < floor * floor) return -1
        if (pl > ph * MAX_TWIST || ph > pl * MAX_TWIST) return -1
        // 只有这两个音时，(pl + ph)·3 / (N·Σ(wx)²) = 1
        if ((pl + ph) * 3 < MIN_PURITY * window * total) return -1
        tonePower = pl + ph
        return low * GROUP + (high - GROUP)
    }

    /** 一组四个里最强的那个的下标；没有比第二强的高出 [GROUP_RATIO] 倍时为 −1。 */
    private fun strongest(from: Int): Int {
        var best = from
        for (t in from + 1 until from + GROUP) if (power[t] > power[best]) best = t
        for (t in from until from + GROUP) if (t != best && power[t] * GROUP_RATIO > power[best]) return -1
        return best
    }

    private fun step(heard: Int, onKey: (DtmfKey) -> Unit) {
        if (heard == candidate) run++ else {
            candidate = heard
            run = 1
        }
        if (confirmed >= 0) {
            if (heard == confirmed && tonePower > peak) peak = tonePower
            val stillOn = heard == confirmed && tonePower >= peak * RELEASE_RATIO
            if (stillOn) {
                offRun = 0
                return
            }
            if (++offRun < RELEASE_HOPS) return
            tail = if (heard == confirmed) confirmed else -1
            trough = tonePower
            confirmed = -1
        }
        if (heard != tail) {
            tail = -1
        } else if (tail >= 0) {
            if (tonePower < trough) trough = tonePower
            if (tonePower < trough * REARM_RATIO) return
            tail = -1
        }
        if (heard >= 0 && run >= CONFIRM_HOPS) {
            confirmed = heard
            peak = tonePower
            offRun = 0
            onKey(DtmfKey.entries[heard])
        }
    }

    companion object {
        const val WINDOW_SECONDS = 0.03
        const val HOP_SECONDS = 0.01
        const val MIN_AMPLITUDE = 0.0005
        const val GROUP_RATIO = 6.3
        const val MAX_TWIST = 16.0
        const val MIN_PURITY = 0.3
        const val CONFIRM_HOPS = 2
        const val RELEASE_HOPS = 2
        const val RELEASE_RATIO = 0.25
        const val REARM_RATIO = 4.0

        private const val GROUP = 4
        private const val TONES = 8

        private fun hz(tone: Int): Double =
            (if (tone < GROUP) DtmfMath.LOW_HZ[tone] else DtmfMath.HIGH_HZ[tone - GROUP]).toDouble()
    }
}
