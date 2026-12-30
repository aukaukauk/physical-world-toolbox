package dev.toolbox.feature.scope

import androidx.compose.runtime.Immutable
import dev.toolbox.feature.pitch.PitchDetector
import dev.toolbox.feature.pitch.PitchEstimate
import dev.toolbox.feature.sound.SoundMath
import kotlin.math.min

/**
 * 卡片上的三个读数。按 [ScopeAnalyzer.BLOCK_FRAMES] 帧（约 0.2 秒）汇总一次，每秒更新约 5 次，数字看得清、不闪。
 *
 * @property peakToPeak 时间窗里的峰峰值（FS），这段时间的平均。
 * @property rmsDbfs 均方根（dBFS，满幅方波 = 0 dBFS），这段时间的能量平均。
 * @property frequencyHz 频率。波形简单、一半以上的帧数得出周期时取它们的中值；数不出来（人声、乐器带泛音）时按基频算（[ScopePitch]）；
 *   都没有就是没有固定的频率（环境噪声）。
 * @property triggered 这段时间里一半以上的帧触发了。
 */
data class ScopeMeasurements(
    val peakToPeak: Float,
    val rmsDbfs: Float,
    val frequencyHz: Double?,
    val triggered: Boolean,
)

/**
 * 一帧（20 ms）的结果。
 *
 * @property trace 时间窗里的波形；还没攒够、或者是数字静音时为 null。
 * @property scale 纵向量程（每格 FS）。
 * @property measurements 最近一次汇总的读数；还没有时为 null。
 * @property noSignal 数字静音持续了一会儿。
 */
@Immutable
data class ScopeFrame(
    val trace: ScopeTrace?,
    val triggered: Boolean,
    val scale: Float,
    val timebase: Timebase,
    val measurements: ScopeMeasurements?,
    val noSignal: Boolean,
)

/**
 * 数不清周期的波形的频率：人声、乐器一个周期里有好几个起伏，间隔有长有短，[ScopeMath.frequencyFromCrossings] 不给数。
 * 这里取最后一段采样估计基频（[PitchDetector]），清晰度不到 [MIN_CLARITY] 的当作没有固定频率。
 *
 * 长短两个窗口各算一次，取清晰的那个：低音要长窗口才有几个完整的周期；说话时音高一直在滑，长窗口里前后对不上，
 * 短窗口才看得清。
 * 有状态（复用缓冲），同一时间只能在一个线程里用。
 */
internal class ScopePitch {
    private val detectors = listOf(PitchDetector(), PitchDetector(PitchDetector.DEFAULT_WINDOW / 2))
    private val windows = detectors.map { FloatArray(it.windowSize) }

    /** [x] 的前 [count] 个采样按时间顺序；不够长的窗口不算，都不够时为 null。 */
    fun frequency(x: FloatArray, count: Int, sampleRateHz: Int): Double? {
        var best: PitchEstimate? = null
        for ((i, detector) in detectors.withIndex()) {
            val window = windows[i]
            if (count < window.size) continue
            System.arraycopy(x, count - window.size, window, 0, window.size)
            val estimate = detector.detect(window, sampleRateHz) ?: continue
            if (best == null || estimate.clarity > best.clarity) best = estimate
        }
        return best?.takeIf { it.clarity >= MIN_CLARITY }?.frequencyHz
    }

    companion object {
        /** 比「音高」页放得宽：这里只要一个大概的频率，不用准到音分。 */
        const val MIN_CLARITY = 0.7f
    }
}

/** 冻结时留下的原始采样（按时间顺序），换时基时从这里重新取波形。 */
class ScopeCapture(val samples: FloatArray, val sampleRateHz: Int)

/**
 * 示波器的分析：最近 [ScopeMath.BUFFER_SECONDS] 的采样放在环形缓冲里，每来一帧（20 ms）找一次触发点、取一段波形
 * （[ScopeMath.analyze]），纵向量程自动（[ScaleTracker]）。
 *
 * - 数字静音的帧不进缓冲，并清空缓冲；持续 [NO_SIGNAL_HOLD_SECONDS] 报「没有收到声音信号」。
 * - 时间戳不比上一帧新（重新订阅时重放的旧帧）返回 null；隔了 [MAX_FRAME_GAP_NANOS] 以上清空缓冲。
 * - [timebase] 每帧处理前设置；换了时基，读数的汇总重新开始。
 *
 * [process] 和 [capture] 都加锁：分析在后台线程上，冻结时页面线程要拷一份缓冲。
 * 每次订阅麦克风用一个新的分析器，冻结后继续时不和冻结前的采样接在一起。
 */
class ScopeAnalyzer {
    @Volatile
    var timebase: Timebase = Timebase.MS_5

    private var sampleRate = 0
    private var ring = FloatArray(0)
    private var linear = FloatArray(0)
    private var crossings = DoubleArray(0)
    private var ringPos = 0
    private var ringFilled = 0
    private var silentSamples = 0L
    private var lastTimestampNanos = NO_TIMESTAMP
    private val scaleTracker = ScaleTracker()
    private val pitch = ScopePitch()

    // 读数的汇总
    private var blockTimebase: Timebase? = null
    private var blockFrames = 0
    private var blockPeakToPeak = 0.0
    private var blockMeanSquare = 0.0
    private var blockTriggered = 0
    private val blockFrequencies = DoubleArray(BLOCK_FRAMES)
    private var blockFrequencyCount = 0
    private var measurements: ScopeMeasurements? = null

    @Synchronized
    fun process(samples: FloatArray, sampleRateHz: Int, timestampNanos: Long = NO_TIMESTAMP): ScopeFrame? {
        if (samples.isEmpty() || sampleRateHz <= 0) return null
        if (timestampNanos != NO_TIMESTAMP) {
            val last = lastTimestampNanos
            if (last != NO_TIMESTAMP) {
                if (timestampNanos <= last) return null
                if (timestampNanos - last > MAX_FRAME_GAP_NANOS) clear()
            }
            lastTimestampNanos = timestampNanos
        }
        if (sampleRateHz != sampleRate) configure(sampleRateHz)
        val tb = timebase
        if (tb != blockTimebase) {
            // 峰峰值按时间窗算：换了时基重新汇总；新的出来之前先留着上一次的读数，卡片不闪成「—」
            blockTimebase = tb
            resetBlock()
        }
        val n = samples.size
        var sum = 0.0
        var squares = 0.0
        for (s in samples) {
            sum += s
            squares += s.toDouble() * s
        }
        val mean = sum / n
        val variance = (squares / n - mean * mean).coerceAtLeast(0.0)
        if (!SoundMath.hasSignal(variance)) {
            clear()
            silentSamples = min(silentSamples + n, Long.MAX_VALUE / 2)
            val noSignal = silentSamples >= NO_SIGNAL_HOLD_SECONDS * sampleRateHz
            if (noSignal) measurements = null
            return ScopeFrame(null, false, scaleTracker.scale, tb, measurements, noSignal)
        }
        silentSamples = 0L
        push(samples)
        val count = copyLinear()
        val snapshot = ScopeMath.analyze(linear, count, sampleRateHz, tb, crossings)
            ?: return ScopeFrame(null, false, scaleTracker.scale, tb, measurements, false)
        val scale = scaleTracker.update(snapshot.trace.peakAbs(), n.toDouble() / sampleRateHz)
        accumulate(snapshot, count)
        return ScopeFrame(snapshot.trace, snapshot.triggered, scale, tb, measurements, false)
    }

    /** 拷一份当前缓冲（按时间顺序），冻结用；缓冲是空的时为 null。 */
    @Synchronized
    fun capture(): ScopeCapture? {
        if (ringFilled == 0 || sampleRate <= 0) return null
        val out = FloatArray(ringFilled)
        val size = ring.size
        val start = if (ringFilled < size) 0 else ringPos
        for (i in 0 until ringFilled) out[i] = ring[(start + i) % size]
        return ScopeCapture(out, sampleRate)
    }

    private fun configure(rate: Int) {
        sampleRate = rate
        val size = (ScopeMath.BUFFER_SECONDS * rate).toInt().coerceAtLeast(2)
        ring = FloatArray(size)
        linear = FloatArray(size)
        crossings = DoubleArray(size / 2 + 1)
        clear()
        scaleTracker.reset()
        resetBlock()
        measurements = null
    }

    /** 采样不连续或静音：缓冲清空。读数的汇总也从头开始。 */
    private fun clear() {
        ringPos = 0
        ringFilled = 0
        resetBlock()
    }

    private fun push(samples: FloatArray) {
        val size = ring.size
        var from = (samples.size - size).coerceAtLeast(0)
        var remaining = samples.size - from
        while (remaining > 0) {
            val chunk = min(remaining, size - ringPos)
            System.arraycopy(samples, from, ring, ringPos, chunk)
            ringPos = (ringPos + chunk) % size
            ringFilled = min(size, ringFilled + chunk)
            from += chunk
            remaining -= chunk
        }
    }

    /** 环形缓冲按时间顺序展开到 [linear]，返回有效采样数。 */
    private fun copyLinear(): Int {
        val size = ring.size
        if (ringFilled < size) {
            System.arraycopy(ring, 0, linear, 0, ringFilled)
            return ringFilled
        }
        System.arraycopy(ring, ringPos, linear, 0, size - ringPos)
        System.arraycopy(ring, 0, linear, size - ringPos, ringPos)
        return size
    }

    /** [count] 是 [linear] 里的有效采样数。基频只在汇总时算一次，不用每帧都算。 */
    private fun accumulate(s: ScopeSnapshot, count: Int) {
        blockFrames++
        blockPeakToPeak += s.peakToPeak
        blockMeanSquare += s.meanSquare
        if (s.triggered) blockTriggered++
        s.frequencyHz?.let { if (blockFrequencyCount < blockFrequencies.size) blockFrequencies[blockFrequencyCount++] = it }
        if (blockFrames >= BLOCK_FRAMES) {
            val frequency = if (blockFrequencyCount * 2 > blockFrames) {
                blockFrequencies.copyOf(blockFrequencyCount).sorted()[blockFrequencyCount / 2]
            } else {
                pitch.frequency(linear, count, sampleRate)
            }
            measurements = ScopeMeasurements(
                peakToPeak = (blockPeakToPeak / blockFrames).toFloat(),
                rmsDbfs = ScopeMath.meanSquareToDbfs(blockMeanSquare / blockFrames),
                frequencyHz = frequency,
                triggered = blockTriggered * 2 > blockFrames,
            )
            resetBlock()
        }
    }

    private fun resetBlock() {
        blockFrames = 0
        blockPeakToPeak = 0.0
        blockMeanSquare = 0.0
        blockTriggered = 0
        blockFrequencyCount = 0
    }

    companion object {
        /** 读数每这么多帧（20 ms 一帧）汇总一次。 */
        const val BLOCK_FRAMES = 10

        const val NO_SIGNAL_HOLD_SECONDS = 0.5
        const val MAX_FRAME_GAP_NANOS = 300_000_000L
        const val NO_TIMESTAMP = Long.MIN_VALUE

        /** 冻结后换时基：从留下的采样重新取波形，量程直接按波形取（不用回差）。 */
        fun render(capture: ScopeCapture, timebase: Timebase): ScopeFrame? {
            val s = ScopeMath.analyze(capture.samples, capture.samples.size, capture.sampleRateHz, timebase) ?: return null
            return ScopeFrame(
                trace = s.trace,
                triggered = s.triggered,
                scale = ScopeMath.fitScale(s.trace.peakAbs()),
                timebase = timebase,
                measurements = ScopeMeasurements(
                    peakToPeak = s.peakToPeak,
                    rmsDbfs = ScopeMath.meanSquareToDbfs(s.meanSquare),
                    frequencyHz = s.frequencyHz ?: ScopePitch().frequency(capture.samples, capture.samples.size, capture.sampleRateHz),
                    triggered = s.triggered,
                ),
                noSignal = false,
            )
        }
    }
}
