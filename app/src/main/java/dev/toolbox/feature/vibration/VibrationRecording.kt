package dev.toolbox.feature.vibration

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.tr

/**
 * 振动频谱录什么：每分析一次（[VibrationViewModel.ANALYSIS_INTERVAL_MILLIS]，每秒 4 行，和页面刷新频谱的节奏一样）
 * 记一行摘要，不逐样本录原始加速度（高采样档每秒几百条）。
 *
 * 采样率档位录制中不能切换（页面上禁用）；实测采样率每行都记，上限（奈奎斯特频率）是它的一半。
 * 窗口长度跟着实测采样率自动选（约 [VibrationMath.WINDOW_SECONDS] 秒），不是用户设置。
 */
internal object VibrationRecording {
    val SOURCE_KEY: String = SourceKey.Builtin(DataSourceId.ACCELEROMETER).encode()

    val COLUMNS: List<RecordColumn> get() = listOf(
        RecordColumn("dominant_hz", tr("主频（没有明显主频时留空）", "Dominant frequency (blank when there is no clear one)"), "Hz"),
        RecordColumn("dominant_rms_g", tr("主频分量幅值（RMS，三轴合计，靠近上限时偏低）", "Dominant component amplitude (RMS, three axes combined, reads low near the upper limit)"), "g"),
        RecordColumn("rms_g", tr("振动总量 RMS（三轴合成，去掉重力和静态偏置，最近约 2.5 秒）", "Total vibration RMS (three axes combined, gravity and static offset removed, last 2.5 s or so)"), "g"),
        RecordColumn("peak_g", tr("振动峰值（同一段，去掉重力和静态偏置）", "Vibration peak (same span, gravity and static offset removed)"), "g"),
        RecordColumn("sample_rate_hz", tr("实测采样率", "Measured sample rate"), "Hz"),
    )

    /** 一次分析 → 一行，写进 [out]。还在攒第一段数据（[spectrum] 为 null）时整行留空；没有主频时主频两格留空。 */
    fun fill(spectrum: VibrationSpectrum?, out: DoubleArray) {
        if (spectrum == null) {
            out.fill(Double.NaN)
            return
        }
        out[0] = spectrum.dominantHz ?: Double.NaN
        out[1] = spectrum.dominantRmsG ?: Double.NaN
        out[2] = spectrum.rmsG
        out[3] = spectrum.peakG
        out[4] = spectrum.sampleRateHz
    }
}
