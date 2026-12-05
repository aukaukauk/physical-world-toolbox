package dev.toolbox.feature.mains

import androidx.compose.runtime.Immutable
import dev.toolbox.feature.actimer.RestartReason
import dev.toolbox.feature.actimer.SampleClock
import dev.toolbox.feature.actimer.SilenceWatch
import kotlin.math.min

/**
 * 电网频率分析的一次输出。
 *
 * @property outcome 最近一次估计的结论；还没攒够 [MainsMath.MIN_SECONDS] 秒、或正处在数字静音里时为 null。
 * @property secondsCollected 从上一次清空起连续攒了几秒（整秒）。
 * @property noSignal 数字静音持续了 [SilenceWatch.HOLD_SECONDS] 以上。
 * @property restarted 采样断过（断档、丢采样、采样率变了），正在从头重攒；出了新的结论后变回 false。
 * @property fresh 这一帧带着刚算的结论（每秒一次）；false 时 [outcome] 是上一次的，只是状态变了才发出来。
 * @property timestampNanos 触发这一帧的麦克风帧的时间戳（`elapsedRealtimeNanos`）。
 */
@Immutable
data class MainsFrame(
    val outcome: MainsOutcome?,
    val secondsCollected: Int,
    val noSignal: Boolean,
    val restarted: Boolean,
    val fresh: Boolean,
    val timestampNanos: Long,
) {
    /** 有读数时的估计。 */
    val estimate: MainsEstimate? get() = (outcome as? MainsOutcome.Reading)?.estimate
}

/**
 * 电网频率表的分析：[SampleClock] 管采样是否连续，[SilenceWatch] 管数字静音，[MainsDemodulator] 把各条谐波搬到基带，
 * 每秒对每条谐波最近最多 [MainsMath.MAX_SECONDS] 秒的基带点做一次细化 FFT（[MainsMath.zoomPeak]），合成结论（[MainsMath.combine]）。
 *
 * - 重放的旧帧丢掉（返回 null）。
 * - 断档、丢采样、采样率变了：基带的相位接不上，全部清空从头攒，帧上带 [MainsFrame.restarted]。
 * - 数字静音满 0.5 秒：清空，静音期间不攒；声音回来后从头攒。
 * - 每过一秒（按采样数算）出一个 [MainsFrame.fresh] 的帧，静音、攒数据期间也照样出（结论为 null），录制靠它每秒一行；
 *   其余时候只有状态变了（开始或结束静音、从头重攒）才出一帧，别的帧返回 null。
 *
 * 有状态、不是线程安全的：每次订阅新建一个，只在分析线程上用。
 */
class MainsAnalyzer(val nominalHz: Int) {
    private val clock = SampleClock()
    private val silence = SilenceWatch()
    private val workspace = ZoomWorkspace()
    private val bufRe = DoubleArray(MainsMath.ZOOM_FFT)
    private val bufIm = DoubleArray(MainsMath.ZOOM_FFT)
    private var demodulator: MainsDemodulator? = null

    private var sampleRate = 0
    private var samplesSinceReset = 0L
    private var samplesSinceUpdate = 0L
    private var outcome: MainsOutcome? = null
    private var restarted = false
    private var noSignal = false

    /** 处理一帧麦克风采样；返回 null 表示没有要告诉界面的（见类注释）。 */
    fun process(samples: FloatArray, sampleRateHz: Int, timestampNanos: Long): MainsFrame? {
        if (!clock.advance(samples.size, sampleRateHz, timestampNanos)) return null
        var changed = false
        when (val reason = clock.restartReason) {
            null -> Unit
            RestartReason.FIRST, RestartReason.RATE_CHANGED -> {
                sampleRate = sampleRateHz
                demodulator = if (MainsDemodulator.supports(sampleRateHz, nominalHz)) {
                    MainsDemodulator(sampleRateHz, nominalHz)
                } else {
                    null
                }
                clearData()
                samplesSinceUpdate = 0L
                restarted = reason == RestartReason.RATE_CHANGED
                changed = restarted
            }
            // 断档或丢了采样：基带点的相位前后接不上，拼在一起做 FFT 会把谱线展宽、读偏
            RestartReason.GAP, RestartReason.LOST_SAMPLES -> {
                demodulator?.reset()
                clearData()
                samplesSinceUpdate = 0L
                restarted = true
                changed = true
            }
        }

        val wasSilent = noSignal
        noSignal = silence.add(samples, sampleRateHz)
        if (noSignal) {
            if (!wasSilent) {
                // 静音时的全 0 不是嗡声，丢掉之前攒的，声音回来后从头攒；原因由「没有信号」说明，不算重攒
                demodulator?.reset()
                clearData()
                restarted = false
            }
        } else {
            demodulator?.process(samples)
            samplesSinceReset = min(samplesSinceReset + samples.size, Long.MAX_VALUE / 2)
        }
        if (noSignal != wasSilent) changed = true

        samplesSinceUpdate += samples.size
        if (samplesSinceUpdate >= sampleRate) {
            samplesSinceUpdate -= sampleRate
            outcome = evaluate()
            if (outcome != null) restarted = false
            return frame(fresh = true, timestampNanos)
        }
        return if (changed) frame(fresh = false, timestampNanos) else null
    }

    private val secondsCollected: Int
        get() = if (sampleRate > 0) min(samplesSinceReset / sampleRate, Int.MAX_VALUE.toLong()).toInt() else 0

    private fun clearData() {
        samplesSinceReset = 0L
        outcome = null
    }

    private fun evaluate(): MainsOutcome? {
        if (noSignal) return null
        val seconds = secondsCollected
        if (seconds < MainsMath.MIN_SECONDS) return null
        // 采样率和标称频率配不上（本应用的麦克风只用 48 / 44.1 kHz，不会发生）：当作没听到
        val d = demodulator ?: return MainsOutcome.None
        val lines = (1..MainsMath.HARMONICS).mapNotNull { m ->
            val n = d.copyLatest(m, d.capacity, bufRe, bufIm)
            MainsMath.zoomPeak(bufRe, bufIm, n, m, nominalHz, workspace)
        }
        return MainsMath.combine(lines, nominalHz, seconds)
    }

    private fun frame(fresh: Boolean, timestampNanos: Long) = MainsFrame(
        outcome = outcome,
        secondsCollected = secondsCollected,
        noSignal = noSignal,
        restarted = restarted,
        fresh = fresh,
        timestampNanos = timestampNanos,
    )
}
