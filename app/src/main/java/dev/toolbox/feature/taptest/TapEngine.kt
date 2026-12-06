package dev.toolbox.feature.taptest

import dev.toolbox.feature.actimer.ClapDetector
import dev.toolbox.feature.actimer.SampleClock
import dev.toolbox.feature.actimer.SilenceWatch
import dev.toolbox.feature.actimer.powerDb
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/** 敲击听诊现在在哪一步。 */
enum class TapPhase {
    /** 刚开始监听（或断过之后）：先听环境声，不触发。 */
    CALIBRATING,

    /** 等下一下敲击。 */
    ARMED,

    /** 听到了一下，正在截取它的余音。 */
    CAPTURING,
}

/** 这一下为什么作废了。 */
enum class TapNotice {
    /** 截取途中麦克风断过（退到后台、丢了采样），前后接不上。 */
    INTERRUPTED,

    /** 余音还没落下去又来了一下，两下叠在一起。 */
    OVERLAP,
}

/**
 * 处理完一帧之后的样子（不可变，可以跨线程交给界面）。
 *
 * @property result 这一帧里截取完、分析出来的一下；大多数帧为 null。
 * @property notice 这一帧里有一下作废了，原因；没有为 null。
 * @property levelDbfs 这一帧里 1 ms 均方的最大值（dBFS，高通之后），电平条用；还没听够环境声、或者数字静音时为 null。
 * @property ambientDbfs 环境声（dBFS）；还没听够时为 null。
 * @property triggerDbfs 触发线（dBFS）；还没听够时为 null。
 */
data class TapSnapshot(
    val phase: TapPhase,
    val result: TapResult? = null,
    val notice: TapNotice? = null,
    val noSignal: Boolean = false,
    val levelDbfs: Float? = null,
    val ambientDbfs: Float? = null,
    val triggerDbfs: Float? = null,
)

/**
 * 敲击听诊：采样序号轴（[SampleClock]）+ 响声检测（[ClapDetector]）+ 原始采样的环形缓冲 + 截取 + 分析（[TapAnalyzer]）。
 * 纯 Kotlin，单元测试直接喂合成的帧。一直听，听到一下就截取、分析，再等下一下。
 *
 * - 触发：检测器报的起点。截取从起点前 [TapAnalyzer.PRE_SECONDS] 开始；敲之前那段（[NOISE_FROM_SECONDS] 到
 *   [NOISE_TO_SECONDS]）去均值后的均方当作环境声，这段采样也交给分析估计环境声的频谱；
 *   不够 [MIN_NOISE_SECONDS] 时用检测器跟踪的环境声，频谱按白噪声算。
 * - 结束：按 10 ms 一块的均方，截够 [TapAnalyzer.FFT_SIZE] 个采样并且最近 [QUIET_BLOCKS] 块都不到环境声的 4 倍（+6 dB），
 *   或者截到 [MAX_CAPTURE_SECONDS]。
 * - 作废：起点 [OVERLAP_AFTER_SECONDS] 之后某一块比前一块高出 [OVERLAP_JUMP_DB] 以上（又敲了一下）；途中采样不连续。
 *   检测器在一声没落下去之前不会报新的起点，所以第二下多半只能靠电平突跳看出来。
 * - 截取期间检测器报的起点一律不要；结束以后只接受起点在截取末尾之后的。
 *
 * 麦克风帧的数组是各订阅者共享的，这里只读、拷进自己的缓冲。有状态、不是线程安全的：同一时间只能在一个线程里调用 [process]。
 *
 * @param thresholdDb 每帧开始时读一次触发阈值（页面上可以随时改）。
 */
class TapEngine(private val thresholdDb: () -> Double = { ClapDetector.DEFAULT_THRESHOLD_DB }) {
    private val clock = SampleClock()
    private val silence = SilenceWatch()
    private var detector: ClapDetector? = null
    private var analyzer: TapAnalyzer? = null

    /** 最近 [RING_SIZE] 个原始采样，下标按采样序号取模。 */
    private val ring = FloatArray(RING_SIZE)

    /** 这一段连续采样的第一个序号：更早的缓冲内容不属于这一段。 */
    private var validFrom = 0L

    private var phase = TapPhase.CALIBRATING

    /** 只接受起点不早于它的响声。 */
    private var armedFrom = 0L

    // 正在截取的这一下
    private var captureStart = 0L
    private var onset = 0L
    private var noiseMean = 0.0
    private var noiseMeanSquare = 0.0

    /** 敲之前那段环境声的原始采样，前 [noiseCount] 个有效。 */
    private var noiseSamples = FloatArray(0)
    private var noiseCount = 0

    private var blockLength = 1
    private var blocksDone = 0
    private var quietRun = 0
    private var previousBlock = Double.NaN
    private var scratch = FloatArray(0)

    /** 处理一帧麦克风采样。返回 null 表示这一帧是重放的旧帧，丢掉了（界面保持原样）。 */
    fun process(samples: FloatArray, sampleRateHz: Int, timestampNanos: Long): TapSnapshot? {
        if (!clock.advance(samples.size, sampleRateHz, timestampNanos)) return null
        var notice: TapNotice? = null
        if (clock.restartReason != null) {
            val d = detector
            if (d == null || d.sampleRateHz != sampleRateHz) detector = ClapDetector(sampleRateHz) else d.reset()
            if (analyzer?.sampleRateHz != sampleRateHz) analyzer = null
            silence.reset()
            if (phase == TapPhase.CAPTURING) notice = TapNotice.INTERRUPTED
            phase = TapPhase.CALIBRATING
            validFrom = clock.frameStart
        }
        val d = detector ?: return null
        d.thresholdDb = thresholdDb().coerceIn(ClapDetector.MIN_THRESHOLD_DB, ClapDetector.MAX_THRESHOLD_DB)
        val start = clock.frameStart
        for (i in samples.indices) ring[((start + i) and RING_MASK).toInt()] = samples[i]
        val noSignal = silence.add(samples, sampleRateHz)
        d.process(samples, start)

        if (phase == TapPhase.CALIBRATING && d.ready) {
            phase = TapPhase.ARMED
            armedFrom = validFrom
        }
        var result: TapResult? = null
        // 一帧里最多：接着截取上一下 → 截完 → 这一帧后面又来了一下，开始截取它
        var rounds = 0
        while (rounds++ < 2) {
            if (phase == TapPhase.ARMED) arm(d, sampleRateHz)
            if (phase != TapPhase.CAPTURING) break
            when (val step = advanceCapture(sampleRateHz)) {
                CaptureStep.Continue -> break
                CaptureStep.Overlap -> {
                    notice = TapNotice.OVERLAP
                    phase = TapPhase.ARMED
                    // 叠上来的那一下还在响，不拿它当新的一下
                    armedFrom = clock.position
                    break
                }
                is CaptureStep.Done -> {
                    val a = analyzer ?: TapAnalyzer(sampleRateHz).also { analyzer = it }
                    if (scratch.size < step.count) scratch = FloatArray(step.count)
                    for (i in 0 until step.count) scratch[i] = ring[((captureStart + i) and RING_MASK).toInt()]
                    a.analyze(scratch, step.count, noiseMeanSquare, noiseSamples, noiseCount)?.let { result = it }
                    phase = TapPhase.ARMED
                    armedFrom = captureStart + step.count
                }
            }
        }

        val ready = d.ready
        return TapSnapshot(
            phase = phase,
            result = result,
            notice = notice,
            noSignal = noSignal,
            levelDbfs = if (ready && d.framePeakMeanSquare > MIN_DISPLAY_POWER) {
                powerDb(d.framePeakMeanSquare, MIN_DISPLAY_DB).toFloat()
            } else {
                null
            },
            ambientDbfs = if (ready) powerDb(d.ambientMeanSquare, MIN_DISPLAY_DB).toFloat() else null,
            triggerDbfs = if (ready) powerDb(d.triggerMeanSquare, MIN_DISPLAY_DB).toFloat() else null,
        )
    }

    /** 这一帧里第一个起点不早于 [armedFrom] 的响声：开始截取它。 */
    private fun arm(d: ClapDetector, rate: Int) {
        for (i in 0 until d.eventCount) {
            val at = d.events[i]
            if (at < armedFrom) continue
            startCapture(at, rate, d)
            return
        }
    }

    private fun startCapture(at: Long, rate: Int, d: ClapDetector) {
        val oldest = max(validFrom, clock.position - RING_SIZE)
        onset = at
        captureStart = max(at - (TapAnalyzer.PRE_SECONDS * rate).roundToInt(), oldest)
        blockLength = max(1, (BLOCK_SECONDS * rate).roundToInt())
        blocksDone = 0
        quietRun = 0
        previousBlock = Double.NaN

        val from = max(at - (NOISE_FROM_SECONDS * rate).roundToInt(), oldest)
        val to = at - (NOISE_TO_SECONDS * rate).roundToInt()
        if (to - from >= (MIN_NOISE_SECONDS * rate).roundToInt()) {
            noiseCount = (to - from).toInt()
            if (noiseSamples.size < noiseCount) noiseSamples = FloatArray(noiseCount)
            var sum = 0.0
            var sumOfSquares = 0.0
            for (j in from until to) {
                val x = ring[(j and RING_MASK).toInt()]
                noiseSamples[(j - from).toInt()] = x
                sum += x
                sumOfSquares += x.toDouble() * x
            }
            val n = noiseCount.toDouble()
            noiseMean = sum / n
            noiseMeanSquare = (sumOfSquares / n - noiseMean * noiseMean).coerceAtLeast(0.0)
        } else {
            noiseCount = 0
            noiseMean = 0.0
            noiseMeanSquare = d.ambientMeanSquare
        }
        if (noiseMeanSquare.isNaN() || noiseMeanSquare < MIN_NOISE_POWER) noiseMeanSquare = MIN_NOISE_POWER
        phase = TapPhase.CAPTURING
    }

    /** 把这一帧里已经完整的 10 ms 块逐块看一遍：叠上了第二下、截够了、还要继续。 */
    private fun advanceCapture(rate: Int): CaptureStep {
        val maxCapture = (MAX_CAPTURE_SECONDS * rate).roundToInt()
        val overlapFrom = onset + (OVERLAP_AFTER_SECONDS * rate).roundToInt()
        val quietLine = noiseMeanSquare * QUIET_FACTOR
        while (true) {
            val blockStart = captureStart + blocksDone.toLong() * blockLength
            val blockEnd = blockStart + blockLength
            if (blockEnd > clock.position) return CaptureStep.Continue
            var sum = 0.0
            for (j in blockStart until blockEnd) {
                val x = ring[(j and RING_MASK).toInt()] - noiseMean
                sum += x * x
            }
            val ms = sum / blockLength
            val prev = previousBlock
            if (blockStart >= overlapFrom && !prev.isNaN() && ms > prev * OVERLAP_FACTOR && ms > quietLine) {
                return CaptureStep.Overlap
            }
            previousBlock = ms
            blocksDone++
            quietRun = if (ms < quietLine) quietRun + 1 else 0
            val captured = (blockEnd - captureStart).toInt()
            if (captured >= maxCapture) return CaptureStep.Done(maxCapture)
            if (captured >= TapAnalyzer.FFT_SIZE && quietRun >= QUIET_BLOCKS) return CaptureStep.Done(captured)
        }
    }

    private sealed interface CaptureStep {
        data object Continue : CaptureStep
        data object Overlap : CaptureStep
        data class Done(val count: Int) : CaptureStep
    }

    companion object {
        /** 2^17 个采样，48 kHz 时约 2.7 s：放得下最长的截取加上敲之前的那段环境声。 */
        const val RING_SIZE = 131_072
        private const val RING_MASK = RING_SIZE - 1L

        const val BLOCK_SECONDS = 0.01
        const val MAX_CAPTURE_SECONDS = 1.5

        /** 最近这么多块（60 ms）都安静了才算余音落下去。 */
        const val QUIET_BLOCKS = 6

        /** 比环境声高不到 6 dB（均方 4 倍）算安静。 */
        const val QUIET_FACTOR = 4.0

        /** 起点这么久之后，某一块比前一块高出 [OVERLAP_JUMP_DB] 就是又敲了一下。 */
        const val OVERLAP_AFTER_SECONDS = 0.06
        const val OVERLAP_JUMP_DB = 10.0
        private val OVERLAP_FACTOR = 10.0.pow(OVERLAP_JUMP_DB / 10)

        /** 环境声取起点前这一段：0.25 s 到 0.01 s。 */
        const val NOISE_FROM_SECONDS = 0.25
        const val NOISE_TO_SECONDS = 0.01
        const val MIN_NOISE_SECONDS = 0.1

        /** 环境声均方的下限：数字静音时不让「比环境声高多少」变成无穷大。 */
        private const val MIN_NOISE_POWER = 1e-14

        private const val MIN_DISPLAY_DB = -120.0

        /** [MIN_DISPLAY_DB] 对应的均方。到不了这里的只有数字静音和滤波器的余响。 */
        private const val MIN_DISPLAY_POWER = 1e-12
    }
}
