package dev.toolbox.feature.actimer

import dev.toolbox.feature.sound.Biquad
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 响声（拍手、发令枪、敲桌子）检测，给出每一声 **起点** 的采样序号。纯 Kotlin，单元测试用合成的咔嗒声验证。
 *
 * 1. 高通 [HIGH_PASS_HZ]（二阶巴特沃斯）：去掉直流、手持的低频晃动和空调的轰鸣，拍手的能量主要在 1–4 kHz。
 * 2. 环境声：每 10 ms 一块的均方，按 dB 跟踪（[AmbientTracker]）——往下跟得快（安静下来马上跟上），往上每秒最多
 *    [AMBIENT_RISE_DB_PER_S]（一声拍手只有几十毫秒，抬不动环境声；风扇开了，几秒内跟上）。数字静音的块（麦克风刚打开时的一段 0、
 *    丢数据补的 0）不算。头 [CALIBRATION_SECONDS] 有声的块只听环境声、取中位数，不触发。
 * 3. 触发：最近 1 ms 的均方比环境声高出 [thresholdDb]（页面上的「触发阈值」），且不低于绝对下限 [ABSOLUTE_FLOOR_DBFS]。
 * 4. 起点：触发时刻往前 2 ms 里，第一个幅度达到「触发线幅度的一半，且不低于环境噪声 4 倍标准差」的采样。
 *    陡起的响声，起点误差在零点几毫秒以内；两声用同一种声音时，这点偏差在相减里抵掉。
 * 5. 防抖：触发之后，1 ms 均方连续 [RELEASE_SECONDS] 低于触发线 [RELEASE_DB] dB 以下、并且离起点至少 [MIN_INTERVAL_SECONDS]，
 *    才重新等下一声。一声的余音（房间混响）还没落下去，不会被当成第二声。
 *
 * 有状态、不是线程安全的。
 */
class ClapDetector(val sampleRateHz: Int) {
    /** 触发阈值：比环境声高多少 dB。可以随时改，下一次 [process] 起生效。 */
    var thresholdDb: Double = DEFAULT_THRESHOLD_DB

    private val highPass: Biquad = AudioFilters.highPass(HIGH_PASS_HZ, sampleRateHz)

    /** 1 ms 滑动窗口的平方和。 */
    private val window = max(8, (sampleRateHz * WINDOW_SECONDS).roundToInt())
    /** 确认第二声是否在时限内时，要等可能回溯到该采样的窗口过去。 */
    internal val lookbackSamples: Int get() = 2 * window - 1
    private val squares = DoubleArray(window)
    private var squarePos = 0
    private var windowSum = 0.0
    private var roundSum = 0.0

    /** 足够回看两个窗口的滤波后幅度。长度取 2 的幂，按采样序号的低位循环覆盖。 */
    private val history = FloatArray(Integer.highestOneBit(window * 2) shl 1)
    private val mask = history.lastIndex

    private val blockLength = max(1, sampleRateHz / 100)
    private var blockSum = 0.0
    private var blockCount = 0

    /** 这一块的输入（滤波之前）里有没有不是 0 的采样。 */
    private var blockHeard = false
    private val calibrationBlocks = (CALIBRATION_SECONDS * 100).roundToInt()
    private val ambient = AmbientTracker(AMBIENT_FALL, AMBIENT_RISE_DB_PER_S / 100, warmupBlocks = calibrationBlocks)
    private val ambientDb: Double get() = ambient.db

    private val releaseSamples = (sampleRateHz * RELEASE_SECONDS).roundToInt()
    private val minIntervalSamples = (sampleRateHz * MIN_INTERVAL_SECONDS).roundToInt()

    private var inEvent = false
    private var quietRun = 0
    private var lastOnset = Long.MIN_VALUE / 2

    /** 上次 [reset] 之后收到的第一个采样的序号；找起点不越过它（之前的历史不属于这一段连续采样）。 */
    private var firstIndex = Long.MIN_VALUE

    /** 环境声已经听够了（[CALIBRATION_SECONDS] 的有声的块；数字静音不算），可以触发。 */
    val ready: Boolean get() = ambient.blocks >= calibrationBlocks

    /** 现在正处在一声里（还没落下去）。 */
    val sounding: Boolean get() = inEvent

    /** 环境声的均方（滤波后）；还没听够时为 NaN。 */
    val ambientMeanSquare: Double get() = if (ready) 10.0.pow(ambientDb / 10) else Double.NaN

    /** 触发线的均方：环境声 + [thresholdDb]，不低于绝对下限。还没听够时为 NaN。 */
    val triggerMeanSquare: Double
        get() = if (ready) max(10.0.pow((ambientDb + thresholdDb) / 10), ABSOLUTE_FLOOR) else Double.NaN

    /** 最近一次 [process] 那一帧里 1 ms 均方的最大值，界面的电平条用。 */
    var framePeakMeanSquare: Double = 0.0
        private set

    /** 最近一次 [process] 里检测到的响声起点（采样序号），共 [eventCount] 个。 */
    val events = LongArray(MAX_EVENTS_PER_FRAME)
    var eventCount: Int = 0
        private set

    /**
     * 处理一帧。[start] 是这一帧第一个采样的序号（[SampleClock.frameStart]），必须和上一帧首尾相接；
     * 不连续时先 [reset]。检测到的起点放在 [events]。
     */
    fun process(samples: FloatArray, start: Long) {
        eventCount = 0
        if (firstIndex == Long.MIN_VALUE) firstIndex = start
        var roundSum = this.roundSum
        var windowSum = this.windowSum
        var squarePos = this.squarePos
        var blockSum = this.blockSum
        var blockCount = this.blockCount
        var blockHeard = this.blockHeard
        var inEvent = this.inEvent
        var quietRun = this.quietRun
        var peakSum = 0.0
        // 触发线只跟着环境声走，环境声 10 ms 才更新一次：更新了再算，不用每个采样都求一次幂
        var calibrated = ready
        var trigger = triggerMeanSquare
        var crossing = trigger * window
        for (i in samples.indices) {
            val index = start + i
            val y = highPass.process(samples[i].toDouble())
            val e = y * y
            roundSum += e
            windowSum += e - squares[squarePos]
            squares[squarePos] = e
            squarePos++
            if (squarePos == window) {
                squarePos = 0
                // 从位置 0 顺序累加，与此刻重新遍历完整数组的加法顺序相同。
                windowSum = roundSum
                roundSum = 0.0
            }
            history[index.toInt() and mask] = abs(y).toFloat()

            blockSum += e
            if (samples[i] != 0f) blockHeard = true
            if (++blockCount == blockLength) {
                // 整块输入都是 0（麦克风中途被系统关掉）时不算：滤波后还有一段余响，照算会把环境声一路往下带，
                // 麦克风回来时触发线就压在真实的底噪下面
                if (blockHeard) {
                    updateAmbient(blockSum / blockLength)
                    calibrated = ready
                    trigger = triggerMeanSquare
                    crossing = trigger * window
                }
                blockSum = 0.0
                blockCount = 0
                blockHeard = false
            }
            if (!calibrated) continue

            if (windowSum > peakSum) peakSum = windowSum
            if (!inEvent) {
                // 阈值为正。只在总和严格较小时跳过除法，等于或超过时仍按原式判定，保留舍入边界。
                if (windowSum >= crossing && windowSum / window > trigger && index - lastOnset >= minIntervalSamples) {
                    val onset = findOnset(index, trigger)
                    if (onset - lastOnset >= minIntervalSamples) {
                        if (eventCount < events.size) events[eventCount++] = onset
                        lastOnset = onset
                        inEvent = true
                        quietRun = 0
                    }
                }
            } else {
                quietRun = if (max(0.0, windowSum / window) < trigger * RELEASE_FACTOR) quietRun + 1 else 0
                if (quietRun >= releaseSamples && index - lastOnset >= minIntervalSamples) inEvent = false
            }
        }
        this.roundSum = roundSum
        this.windowSum = windowSum
        this.squarePos = squarePos
        this.blockSum = blockSum
        this.blockCount = blockCount
        this.blockHeard = blockHeard
        this.inEvent = inEvent
        this.quietRun = quietRun
        framePeakMeanSquare = peakSum / window
    }

    /** 采样不连续之后从头起步：滤波器、环境声、防抖都重来。阈值保留。 */
    fun reset() {
        highPass.reset()
        squares.fill(0.0)
        squarePos = 0
        windowSum = 0.0
        roundSum = 0.0
        history.fill(0f)
        blockSum = 0.0
        blockCount = 0
        blockHeard = false
        ambient.reset()
        inEvent = false
        quietRun = 0
        lastOnset = Long.MIN_VALUE / 2
        firstIndex = Long.MIN_VALUE
        eventCount = 0
        framePeakMeanSquare = 0.0
    }

    private fun updateAmbient(meanSquare: Double) {
        ambient.add(powerDb(meanSquare, MIN_AMBIENT_DB))
    }

    /** 触发时刻 [index] 往前找起点：第一个幅度过线的采样。 */
    private fun findOnset(index: Long, trigger: Double): Long {
        val ambient = ambientMeanSquare
        val level = max(0.5 * sqrt(trigger), ONSET_NOISE_SIGMAS * sqrt(ambient)).toFloat()
        val from = max(index - lookbackSamples, max(firstIndex, lastOnset + 1))
        var j = from
        while (j <= index) {
            if (history[j.toInt() and mask] >= level) return j
            j++
        }
        return index - window + 1
    }

    companion object {
        const val DEFAULT_THRESHOLD_DB = 20.0
        const val MIN_THRESHOLD_DB = 6.0
        const val MAX_THRESHOLD_DB = 40.0
        const val THRESHOLD_STEP_DB = 2.0

        const val HIGH_PASS_HZ = 200.0
        const val WINDOW_SECONDS = 0.001
        const val CALIBRATION_SECONDS = 0.3

        /** 环境声往下跟的系数（每 10 ms 一块）：约 0.1 s 跟上。 */
        const val AMBIENT_FALL = 0.1

        /** 环境声往上每秒最多跟多少 dB。 */
        const val AMBIENT_RISE_DB_PER_S = 3.0

        /** 1 ms 均方的绝对下限（−80 dBFS）：环境几乎无声（或者数字静音）时，不让一点点噪声就触发。 */
        const val ABSOLUTE_FLOOR_DBFS = -80.0
        val ABSOLUTE_FLOOR: Double = 10.0.pow(ABSOLUTE_FLOOR_DBFS / 10)

        /** 环境声的下限，避免全 0 时得到 −∞。 */
        const val MIN_AMBIENT_DB = -140.0

        /** 一声落下去：低于触发线这么多 dB，并持续 [RELEASE_SECONDS]。 */
        const val RELEASE_DB = 6.0
        val RELEASE_FACTOR: Double = 10.0.pow(-RELEASE_DB / 10)
        const val RELEASE_SECONDS = 0.01

        /** 两声之间至少隔这么久（20 ms）。 */
        const val MIN_INTERVAL_SECONDS = 0.02

        /** 起点的幅度至少是环境噪声标准差的这么多倍：噪声里的偶然大值不会被当成起点。 */
        const val ONSET_NOISE_SIGMAS = 4.0

        const val MAX_EVENTS_PER_FRAME = 8
    }
}
