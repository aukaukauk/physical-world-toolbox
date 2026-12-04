package dev.toolbox.feature.reverb

import dev.toolbox.feature.actimer.AmbientTracker
import dev.toolbox.feature.actimer.AudioFilters
import dev.toolbox.feature.actimer.SampleClock
import dev.toolbox.feature.actimer.SilenceWatch
import dev.toolbox.feature.sound.Biquad
import dev.toolbox.feature.sound.SoundMath
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** 混响测量走到哪一步了。 */
enum class ReverbPhase {
    /** 先听 [ReverbEngine.CALIBRATION_SECONDS] 环境噪声。 */
    CALIBRATING,

    /** 等冲击声（拍手、扎破气球）。 */
    ARMED,

    /** 冲击声响过了，正在录衰减，等它落到噪声里。 */
    CAPTURING,

    /** 算完了（成功或失败），见 [ReverbSnapshot.outcome]。 */
    DONE,
}

/**
 * 处理完一帧之后的样子。
 *
 * @property interrupted 录衰减的途中麦克风断过（退到后台、丢了采样），这次作废，重新听环境噪声。
 */
data class ReverbSnapshot(
    val phase: ReverbPhase,
    val outcome: ReverbOutcome? = null,
    val noSignal: Boolean = false,
    val interrupted: Boolean = false,
)

/**
 * 混响时间的采集：带通（500 Hz 和 1 kHz 两个倍频程合起来，约 354–1414 Hz，各 4 阶巴特沃斯）→ 每 0.5 ms 一格的能量 →
 * 等冲击声 → 录下衰减 → [ReverbMath.analyze]。纯 Kotlin，单元测试直接喂合成的帧。
 *
 * - 环境噪声：开始后先听 [CALIBRATION_SECONDS]（数字静音的块不算，见 [AmbientTracker]）；冲击声之前的 0.5 s 一直留着（环形缓冲），触发时取其中 10 ms 块能量的中位数。
 * - 触发：最近 5 ms 的平均能量比环境噪声高 [TRIGGER_DB]（环境噪声按 10 ms 块跟踪，往下快、往上慢，同声学秒表）。
 * - 录衰减：从触发前 [PRE_TRIGGER_SECONDS] 开始；至少 [MIN_CAPTURE_SECONDS]，之后连续 [QUIET_SECONDS] 都落在
 *   噪声 + [QUIET_ABOVE_NOISE_DB] 以内就停，最长 [MAX_CAPTURE_SECONDS]。途中某个 10 ms 块比前一块高出 [INTERFERENCE_JUMP_DB] 以上
 *   （又拍了一下手、关门），这次作废。
 * - 一次测量只出一个结果（[ReverbPhase.DONE]），之后不再处理，要再测就新建一个。
 *
 * 有状态、不是线程安全的。
 */
class ReverbEngine {
    private val clock = SampleClock()
    private val silence = SilenceWatch()

    private var rate = 0
    private var filters: List<Biquad> = emptyList()
    private var binLength = 1
    private var binSeconds = 0.0
    private var binSum = 0.0
    private var binFill = 0

    private var phase = ReverbPhase.CALIBRATING
    private var outcome: ReverbOutcome? = null

    // 冲击声之前的能量（每格），环形
    private var pre = DoubleArray(0)
    private var prePos = 0
    private var preCount = 0

    // 触发用：最近 5 ms 的能量和、10 ms 块的环境噪声跟踪
    private var shortBins = DoubleArray(0)
    private var shortPos = 0
    private var shortSum = 0.0
    private var blockBins = 1
    private var blockSum = 0.0
    private var blockFill = 0

    /** 环境噪声，按带通后的均方（dBFS）跟踪；数字静音的块不算。 */
    private val ambient = AmbientTracker(AMBIENT_FALL, AMBIENT_RISE_DB_PER_S * BLOCK_SECONDS, warmupBlocks = CALIBRATION_BLOCKS)

    // 录下的衰减
    private var capture = DoubleArray(0)
    private var captureCount = 0
    private var captureBlockSum = 0.0
    private var captureBlockFill = 0
    private var lastBlockDb = Double.NaN
    private var previousBlockDb = Double.NaN
    private var quietBlocks = 0
    private var binsSinceTrigger = 0
    private var noisePerBin = 0.0
    private var clipped = false

    fun process(samples: FloatArray, sampleRateHz: Int, timestampNanos: Long): ReverbSnapshot? {
        if (phase == ReverbPhase.DONE) return ReverbSnapshot(phase, outcome)
        if (!clock.advance(samples.size, sampleRateHz, timestampNanos)) return null
        var interrupted = false
        if (clock.restartReason != null) {
            interrupted = phase == ReverbPhase.CAPTURING
            restart(sampleRateHz)
        }
        val noSignal = silence.add(samples, sampleRateHz)
        for (s in samples) {
            var y = s.toDouble()
            for (f in filters) y = f.process(y)
            binSum += y * y
            if (phase == ReverbPhase.CAPTURING && (s >= SoundMath.CLIP_THRESHOLD || s <= -SoundMath.CLIP_THRESHOLD)) clipped = true
            if (++binFill == binLength) {
                onBin(binSum)
                binSum = 0.0
                binFill = 0
                if (phase == ReverbPhase.DONE) break
            }
        }
        return ReverbSnapshot(phase, outcome, noSignal, interrupted)
    }

    private fun restart(sampleRateHz: Int) {
        if (sampleRateHz != rate || filters.isEmpty()) {
            rate = sampleRateHz
            filters = AudioFilters.highPass4(BAND_LOW_HZ, rate) + AudioFilters.lowPass4(BAND_HIGH_HZ, rate)
            binLength = max(1, (rate * BIN_SECONDS).roundToInt())
            binSeconds = binLength.toDouble() / rate
            pre = DoubleArray((PRE_RING_SECONDS / binSeconds).roundToInt())
            shortBins = DoubleArray(max(1, (TRIGGER_WINDOW_SECONDS / binSeconds).roundToInt()))
            blockBins = max(1, (BLOCK_SECONDS / binSeconds).roundToInt())
            capture = DoubleArray(((PRE_TRIGGER_SECONDS + MAX_CAPTURE_SECONDS) / binSeconds).roundToInt())
        } else {
            filters.forEach { it.reset() }
        }
        binSum = 0.0
        binFill = 0
        prePos = 0
        preCount = 0
        shortBins.fill(0.0)
        shortPos = 0
        shortSum = 0.0
        blockSum = 0.0
        blockFill = 0
        ambient.reset()
        captureCount = 0
        clipped = false
        silence.reset()
        phase = ReverbPhase.CALIBRATING
    }

    private fun onBin(e: Double) {
        if (phase == ReverbPhase.CAPTURING) {
            captureBin(e)
            return
        }
        pre[prePos] = e
        prePos = (prePos + 1) % pre.size
        if (preCount < pre.size) preCount++
        shortSum += e - shortBins[shortPos]
        shortBins[shortPos] = e
        shortPos = (shortPos + 1) % shortBins.size
        blockSum += e
        if (++blockFill == blockBins) {
            trackAmbient(blockSum / blockBins)
            blockSum = 0.0
            blockFill = 0
        }
        // 有声的环境噪声听够了才开始等冲击声（麦克风刚打开时的一段 0 不算）
        if (ambient.blocks < CALIBRATION_BLOCKS) return
        phase = ReverbPhase.ARMED
        val short = max(0.0, shortSum) / shortBins.size
        val ambientPerBin = 10.0.pow(ambient.db / 10) * binLength
        if (short > ambientPerBin * TRIGGER_FACTOR && short > ABSOLUTE_FLOOR_MEAN_SQUARE * binLength) startCapture()
    }

    private fun trackAmbient(perBin: Double) {
        ambient.add(10.0 * log10(max(perBin / binLength, 1e-30)))
    }

    /** 触发：噪声取触发前（去掉最后 20 ms）10 ms 块的中位数，把触发前 [PRE_TRIGGER_SECONDS] 拷进录音。 */
    private fun startCapture() {
        val ordered = DoubleArray(preCount) { pre[(prePos - preCount + it + pre.size) % pre.size] }
        val exclude = (NOISE_GUARD_SECONDS / binSeconds).roundToInt()
        val usable = (ordered.size - exclude).coerceAtLeast(0)
        val blocks = usable / blockBins
        val means = DoubleArray(blocks) { b ->
            var s = 0.0
            for (i in b * blockBins until (b + 1) * blockBins) s += ordered[i]
            s / blockBins
        }
        // 数字静音的块（丢数据补的 0）不拿来估噪声
        val voiced = means.filter { 10.0 * log10(max(it / binLength, 1e-30)) > AmbientTracker.SILENT_DB }.sorted()
        noisePerBin = if (voiced.isNotEmpty()) voiced[voiced.size / 2] else 10.0.pow(ambient.db / 10) * binLength
        val lead = min(ordered.size, (PRE_TRIGGER_SECONDS / binSeconds).roundToInt())
        captureCount = 0
        for (i in ordered.size - lead until ordered.size) capture[captureCount++] = ordered[i]
        captureBlockSum = 0.0
        captureBlockFill = 0
        lastBlockDb = Double.NaN
        previousBlockDb = Double.NaN
        quietBlocks = 0
        binsSinceTrigger = 0
        clipped = false
        phase = ReverbPhase.CAPTURING
    }

    private fun captureBin(e: Double) {
        capture[captureCount++] = e
        binsSinceTrigger++
        captureBlockSum += e
        if (++captureBlockFill == blockBins) {
            val mean = captureBlockSum / blockBins
            captureBlockSum = 0.0
            captureBlockFill = 0
            val db = 10.0 * log10(max(mean, 1e-30))
            val noiseDb = 10.0 * log10(max(noisePerBin, 1e-30))
            val since = binsSinceTrigger * binSeconds
            // 衰减途中突然又响起来：又拍了一下手。和前两块里低的那块比：第二声刚好落在块尾时，跳变分在两块里
            val before = min(lastBlockDb, previousBlockDb)
            if (since > INTERFERENCE_AFTER_SECONDS && !before.isNaN() &&
                db - before > INTERFERENCE_JUMP_DB && db - noiseDb > INTERFERENCE_ABOVE_NOISE_DB
            ) {
                finish(ReverbOutcome.Failure(ReverbFailure.INTERFERED))
                return
            }
            previousBlockDb = lastBlockDb
            lastBlockDb = db
            quietBlocks = if (db - noiseDb < QUIET_ABOVE_NOISE_DB) quietBlocks + 1 else 0
            if (since >= MIN_CAPTURE_SECONDS && quietBlocks * BLOCK_SECONDS >= QUIET_SECONDS) {
                finish(ReverbMath.analyze(capture, captureCount, binSeconds, noisePerBin, clipped))
                return
            }
        }
        if (captureCount >= capture.size) finish(ReverbMath.analyze(capture, captureCount, binSeconds, noisePerBin, clipped))
    }

    private fun finish(result: ReverbOutcome) {
        outcome = result
        phase = ReverbPhase.DONE
    }

    companion object {
        /** 500 Hz、1 kHz 两个倍频程合起来的上下沿。 */
        const val BAND_LOW_HZ = 353.6
        const val BAND_HIGH_HZ = 1414.2

        const val BIN_SECONDS = 0.0005
        const val BLOCK_SECONDS = 0.010
        const val CALIBRATION_SECONDS = 0.5
        private val CALIBRATION_BLOCKS = (CALIBRATION_SECONDS / BLOCK_SECONDS).roundToInt()
        const val PRE_RING_SECONDS = 0.5
        const val PRE_TRIGGER_SECONDS = 0.05

        /** 触发前这么久的能量不拿来估噪声（冲击声可能已经开始了）。 */
        const val NOISE_GUARD_SECONDS = 0.02

        const val TRIGGER_WINDOW_SECONDS = 0.005
        const val TRIGGER_DB = 20.0
        val TRIGGER_FACTOR: Double = 10.0.pow(TRIGGER_DB / 10)

        /** 绝对下限：带通后的均方 1e-7（−70 dBFS）。环境几乎无声（或数字静音）时，一点点噪声不触发。 */
        const val ABSOLUTE_FLOOR_MEAN_SQUARE = 1e-7

        const val AMBIENT_FALL = 0.1
        const val AMBIENT_RISE_DB_PER_S = 3.0

        const val MIN_CAPTURE_SECONDS = 0.3
        const val MAX_CAPTURE_SECONDS = 6.0
        const val QUIET_SECONDS = 0.25
        /** 10 ms 块的能量在噪声 + 4 dB 以内算「落到噪声里」（噪声本身的块平均上下跳一两 dB）。 */
        const val QUIET_ABOVE_NOISE_DB = 4.0

        const val INTERFERENCE_AFTER_SECONDS = 0.1
        const val INTERFERENCE_JUMP_DB = 15.0
        const val INTERFERENCE_ABOVE_NOISE_DB = 20.0
    }
}
