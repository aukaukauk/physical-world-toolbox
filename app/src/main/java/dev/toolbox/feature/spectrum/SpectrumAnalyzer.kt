package dev.toolbox.feature.spectrum

import androidx.compose.runtime.Immutable
import dev.toolbox.feature.sound.PowerSpectrum
import dev.toolbox.feature.sound.SoundMath
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 频谱图：最近 [SpectrumMath.SPECTROGRAM_ROWS] 行，**最新的在前**。每行 [SpectrumMath.BANDS] 个频段（按 [axis] 划分）的电平（dB），
 * 那 0.2 秒里没有声音信号的行全是 NaN。
 */
@Immutable
class Spectrogram(val axis: FrequencyAxis, val rows: List<FloatArray>)

/**
 * 一帧（20 ms）的结果。
 *
 * @property bandDb 当前频率轴上每个频段的电平（dB，已加音源偏移）；还没攒够一个 FFT 窗口、没有信号时为 null。
 *   「实时」「峰值保持」时是实时的频谱，「平均」时是约 1 秒的平均。
 * @property holdDb 峰值保持的每个频段的电平；不是峰值保持时为 null。
 * @property peak 最强的频率和它的电平（dB），每秒更新约 5 次；没有时为 null。
 * @property peakBand [peak] 落在当前频率轴的哪个频段，没有为 −1。
 * @property binHz FFT 一个 bin 多宽，即频率分辨率；还不知道采样率时为 0。
 * @property noSignal 数字静音持续了一会儿。
 * @property clipping 最近 1 秒里有采样接近满幅（削波）。
 */
@Immutable
class SpectrumFrame(
    val axis: FrequencyAxis,
    val averaging: Averaging,
    val bandDb: FloatArray?,
    val holdDb: FloatArray?,
    val peak: SpectrumPeak?,
    val peakBand: Int,
    val spectrogram: Spectrogram?,
    val binHz: Float,
    val nyquistHz: Float,
    val noSignal: Boolean,
    val clipping: Boolean,
)

/** 显示用的峰值：频率（Hz）和电平（dB，已加音源偏移）。 */
data class SpectrumPeak(val frequencyHz: Float, val levelDb: Float)

/**
 * 频谱分析：最近 [SpectrumMath.FFT_SIZE] 个采样放在环形缓冲里，每来一帧（20 ms）去掉直流、加 Hann 窗做一次 FFT
 * （相邻两次重叠约 3/4），得到单边功率谱，再做：
 *
 * - 「实时」（约 0.1 秒）和「平均」（约 1 秒）两路逐 bin 的指数平均，两路一直都在算，切换时不用重新等；
 * - 峰值保持：切到峰值保持时从「实时」的当前值开始，之后每个 bin 只升不降；
 * - 频谱图：每 0.2 秒一行，是这 0.2 秒里每帧频段功率的平均，对数、线性两种频段都记，换坐标时历史还在；
 * - 峰值：每 [BLOCK_FRAMES] 帧（约 0.2 秒）从当前方式的频谱里找一次，数字看得清、不乱跳。
 *
 * 数字静音的帧不做 FFT（缓冲清空），持续 [NO_SIGNAL_HOLD_SECONDS] 报「没有收到声音信号」。时间戳处理同示波器：
 * 不比上一帧新的跳过，隔了 [MAX_FRAME_GAP_NANOS] 以上缓冲清空。不是线程安全的，只在分析线程上用。
 */
class SpectrumAnalyzer {
    private val spectrum = PowerSpectrum(SpectrumMath.FFT_SIZE)
    private val size = SpectrumMath.FFT_SIZE
    private val ring = FloatArray(size)
    private val window = FloatArray(size)
    private var ringPos = 0
    private var ringFilled = 0

    private var sampleRate = 0
    private var binHz = 0f
    private var nyquist = 0f
    private var logEdges = FloatArray(0)
    private var linearEdges = FloatArray(0)

    private val bins = DoubleArray(size / 2)
    private val live = DoubleArray(size / 2)
    private val average = DoubleArray(size / 2)
    private val hold = DoubleArray(size / 2)
    private var hasSpectrum = false
    private var holding = false
    private var lastAveraging: Averaging? = null

    private val bandScratch = DoubleArray(SpectrumMath.BANDS)

    // 频谱图这一行的累计（两种频段）
    private val rowLog = DoubleArray(SpectrumMath.BANDS)
    private val rowLinear = DoubleArray(SpectrumMath.BANDS)
    private var rowValidFrames = 0
    private var rowSamples = 0
    private val historyLog = ArrayDeque<FloatArray>()
    private val historyLinear = ArrayDeque<FloatArray>()
    private var snapshotLog: Spectrogram? = null
    private var snapshotLinear: Spectrogram? = null

    private var silentSamples = 0L
    private var clipSamplesLeft = 0L
    private var lastTimestampNanos = NO_TIMESTAMP
    private var blockFrames = 0
    private var peak: PeakEstimate? = null

    /**
     * 上一次 [process] 这一帧的原始单边功率谱（没有平滑，各 bin 之和 = 均方，满幅 = 1）；这一帧没有做 FFT
     * （静音、缓冲还没攒满、重放的旧帧）时为 null。数组是分析器自己的，下一帧会被改写：只读、不要留着。录制用。
     */
    var lastFramePower: DoubleArray? = null
        private set

    /** 上一次 [process] 这一帧里有没有采样接近满幅（不是 [SpectrumFrame.clipping] 那样保持 1 秒）。 */
    var lastFrameClipped: Boolean = false
        private set

    /** 当前的 bin 宽（Hz），还不知道采样率时为 0。 */
    val currentBinHz: Float get() = binHz

    /**
     * 处理一帧。
     *
     * @param offsetDb dBFS → dB 的偏移（音源的标称灵敏度加用户校准）；为 0 时电平就是 dBFS。
     * @return 这一帧的结果；时间戳不比上一帧新（重放的旧帧）时为 null。
     */
    fun process(
        samples: FloatArray,
        sampleRateHz: Int,
        offsetDb: Float,
        axis: FrequencyAxis,
        averaging: Averaging,
        timestampNanos: Long = NO_TIMESTAMP,
    ): SpectrumFrame? {
        lastFramePower = null
        lastFrameClipped = false
        if (samples.isEmpty() || sampleRateHz <= 0) return null
        if (timestampNanos != NO_TIMESTAMP) {
            val last = lastTimestampNanos
            if (last != NO_TIMESTAMP) {
                if (timestampNanos <= last) return null
                if (timestampNanos - last > MAX_FRAME_GAP_NANOS) clearBuffer()
            }
            lastTimestampNanos = timestampNanos
        }
        if (sampleRateHz != sampleRate) configure(sampleRateHz)
        val n = samples.size
        val frameSeconds = n.toDouble() / sampleRateHz

        var sum = 0.0
        var squares = 0.0
        var clipped = false
        for (s in samples) {
            sum += s
            squares += s.toDouble() * s
            if (abs(s) >= SoundMath.CLIP_THRESHOLD) clipped = true
        }
        lastFrameClipped = clipped
        clipSamplesLeft = if (clipped) (CLIP_HOLD_SECONDS * sampleRateHz).toLong() else max(0L, clipSamplesLeft - n)
        val mean = sum / n
        val signal = SoundMath.hasSignal((squares / n - mean * mean).coerceAtLeast(0.0))

        if (!signal) {
            clearBuffer()
            silentSamples = min(silentSamples + n, Long.MAX_VALUE / 2)
            if (silentSamples >= NO_SIGNAL_HOLD_SECONDS * sampleRateHz) peak = null
            addRowFrame(valid = false, n, offsetDb)
        } else {
            silentSamples = 0L
            push(samples)
            if (ringFilled >= size) {
                transform()
                lastFramePower = bins
                updateSpectra(frameSeconds, averaging)
                addRowFrame(valid = true, n, offsetDb)
            } else {
                addRowFrame(valid = false, n, offsetDb)
            }
        }

        val modeChanged = averaging != lastAveraging
        lastAveraging = averaging
        blockFrames++
        if (hasSpectrum && (modeChanged || peak == null || blockFrames >= BLOCK_FRAMES)) {
            peak = SpectrumMath.findPeak(selected(averaging), binHz)
            blockFrames = 0
        }

        val edges = if (axis == FrequencyAxis.LOG) logEdges else linearEdges
        val bandDb = if (hasSpectrum) bandLevels(if (averaging == Averaging.AVERAGE) average else live, edges, offsetDb) else null
        val holdDb = if (hasSpectrum && averaging == Averaging.PEAK_HOLD) bandLevels(hold, edges, offsetDb) else null
        val p = peak?.let { SpectrumPeak(it.frequencyHz, SpectrumMath.levelDb(it.meanSquare, offsetDb)) }
        return SpectrumFrame(
            axis = axis,
            averaging = averaging,
            bandDb = bandDb,
            holdDb = holdDb,
            peak = p,
            peakBand = p?.let { SpectrumMath.bandOf(it.frequencyHz, edges) } ?: -1,
            spectrogram = spectrogram(axis),
            binHz = binHz,
            nyquistHz = nyquist,
            noSignal = silentSamples >= NO_SIGNAL_HOLD_SECONDS * sampleRateHz,
            clipping = clipSamplesLeft > 0,
        )
    }

    private fun configure(rate: Int) {
        sampleRate = rate
        binHz = SpectrumMath.binHz(rate)
        nyquist = rate / 2f
        logEdges = SpectrumMath.bandEdges(FrequencyAxis.LOG, nyquist)
        linearEdges = SpectrumMath.bandEdges(FrequencyAxis.LINEAR, nyquist)
        clearBuffer()
        historyLog.clear()
        historyLinear.clear()
        snapshotLog = null
        snapshotLinear = null
        resetRow()
        peak = null
    }

    /** 采样不连续或静音：缓冲清空，频谱从头攒（不和断开前的接在一起平均）。 */
    private fun clearBuffer() {
        ringPos = 0
        ringFilled = 0
        hasSpectrum = false
    }

    private fun push(samples: FloatArray) {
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

    /** 缓冲按时间顺序展开、去掉直流（直流经窗函数会漏到最低的几个 bin），做 FFT。 */
    private fun transform() {
        System.arraycopy(ring, ringPos, window, 0, size - ringPos)
        System.arraycopy(ring, 0, window, size - ringPos, ringPos)
        var sum = 0.0
        for (v in window) sum += v
        val mean = (sum / size).toFloat()
        for (i in window.indices) window[i] -= mean
        spectrum.compute(window, bins)
    }

    private fun updateSpectra(frameSeconds: Double, averaging: Averaging) {
        val wantHold = averaging == Averaging.PEAK_HOLD
        if (!hasSpectrum) {
            bins.copyInto(live)
            bins.copyInto(average)
            bins.copyInto(hold)
            hasSpectrum = true
            holding = wantHold
            return
        }
        val a = SpectrumMath.smoothing(frameSeconds, SpectrumMath.LIVE_TAU_SECONDS)
        val b = SpectrumMath.smoothing(frameSeconds, SpectrumMath.AVERAGE_TAU_SECONDS)
        // 刚切到峰值保持：从现在的实时频谱开始记
        val restartHold = wantHold && !holding
        for (k in bins.indices) {
            live[k] += a * (bins[k] - live[k])
            average[k] += b * (bins[k] - average[k])
            if (wantHold) hold[k] = if (restartHold) live[k] else max(hold[k], live[k])
        }
        holding = wantHold
    }

    private fun selected(averaging: Averaging): DoubleArray = when (averaging) {
        Averaging.LIVE -> live
        Averaging.AVERAGE -> average
        Averaging.PEAK_HOLD -> hold
    }

    private fun bandLevels(power: DoubleArray, edges: FloatArray, offsetDb: Float): FloatArray {
        SoundMath.aggregateBands(power, binHz, edges, bandScratch)
        return FloatArray(SpectrumMath.BANDS) { SpectrumMath.levelDb(bandScratch[it], offsetDb) }
    }

    /** 频谱图：这一帧计入当前行；满 [SpectrumMath.ROW_SECONDS] 就收成一行。用的是每帧的原始频谱，不是平滑过的。 */
    private fun addRowFrame(valid: Boolean, frameSamples: Int, offsetDb: Float) {
        if (valid) {
            SoundMath.aggregateBands(bins, binHz, logEdges, bandScratch)
            for (b in 0 until SpectrumMath.BANDS) rowLog[b] += bandScratch[b]
            SoundMath.aggregateBands(bins, binHz, linearEdges, bandScratch)
            for (b in 0 until SpectrumMath.BANDS) rowLinear[b] += bandScratch[b]
            rowValidFrames++
        }
        rowSamples += frameSamples
        if (rowSamples < SpectrumMath.ROW_SECONDS * sampleRate) return
        pushRow(historyLog, rowLog, offsetDb)
        pushRow(historyLinear, rowLinear, offsetDb)
        snapshotLog = null
        snapshotLinear = null
        resetRow()
    }

    private fun pushRow(history: ArrayDeque<FloatArray>, row: DoubleArray, offsetDb: Float) {
        val valid = rowValidFrames
        val out = FloatArray(SpectrumMath.BANDS) { b ->
            if (valid == 0) Float.NaN else SpectrumMath.levelDb(row[b] / valid, offsetDb)
        }
        history.addFirst(out)
        while (history.size > SpectrumMath.SPECTROGRAM_ROWS) history.removeLast()
    }

    private fun resetRow() {
        rowLog.fill(0.0)
        rowLinear.fill(0.0)
        rowValidFrames = 0
        rowSamples = 0
    }

    /**
     * 当前坐标的频谱图；只在收了新的一行之后重新生成，其余时候给同一个对象（界面不用重画）。
     * 每行的数组收进来以后不再改，列表拷一份就够。
     */
    private fun spectrogram(axis: FrequencyAxis): Spectrogram? {
        val history = if (axis == FrequencyAxis.LOG) historyLog else historyLinear
        if (history.isEmpty()) return null
        return if (axis == FrequencyAxis.LOG) {
            snapshotLog ?: Spectrogram(axis, history.toList()).also { snapshotLog = it }
        } else {
            snapshotLinear ?: Spectrogram(axis, history.toList()).also { snapshotLinear = it }
        }
    }

    companion object {
        /** 峰值每这么多帧（20 ms 一帧）找一次。 */
        const val BLOCK_FRAMES = 10

        const val NO_SIGNAL_HOLD_SECONDS = 0.5
        const val CLIP_HOLD_SECONDS = 1.0
        const val MAX_FRAME_GAP_NANOS = 300_000_000L
        const val NO_TIMESTAMP = Long.MIN_VALUE
    }
}
