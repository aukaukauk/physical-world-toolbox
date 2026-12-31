package dev.toolbox.feature.datasource

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.tr
import kotlin.math.log10

/**
 * 麦克风数据源页的录制：录电平，不录声音。每个音频帧（20 ms）一行，每秒约 50 行。纯逻辑，单元测试覆盖。
 *
 * - 电平是页面上显示的那个量：一帧的均方根，换成 dBFS（满幅方波为 0），未校准、不计权。另录这一帧的峰值。
 * - **全零的帧**（数字静音，模拟器一直是这样）没有电平：均方根为 0，分贝是负无穷。这一行的两个电平格子留空，
 *   「全零帧」一列写 1，不写成某个下限值（−120 dBFS 之类看起来像真的测到了很小的声音）。
 *   有声音但很小时照实写（16 位采样能到约 −130 dBFS），不截到下限。
 * - 每一帧都写音源（两种音源的灵敏度不同），中途换了也看得出来。
 */
object MicRecording {

    /** 音源一列的编码，写进列名。 */
    const val SOURCE_UNPROCESSED = 0.0
    const val SOURCE_VOICE_RECOGNITION = 1.0

    val COLUMNS: List<RecordColumn> get() = listOf(
        RecordColumn("level_rms", tr("麦克风电平（每 20 ms 一帧的均方根，未校准、不计权；全零帧留空）", "Microphone level (RMS of each 20 ms frame, uncalibrated, unweighted; blank for all-zero frames)"), "dBFS"),
        RecordColumn("level_peak", tr("麦克风峰值（这一帧里绝对值最大的采样，未校准；全零帧留空）", "Microphone peak (largest absolute sample in the frame, uncalibrated; blank for all-zero frames)"), "dBFS"),
        RecordColumn("silent", tr("全零帧（1 这一帧的采样全是 0，没有电平 / 0 否）", "All-zero frame (1 all samples are 0, no level / 0 no)"), null),
        RecordColumn("clipped", tr("削波（1 这一帧有采样到了满幅 / 0 否）", "Clipping (1 a sample reached full scale / 0 no)"), null),
        RecordColumn("audio_source", tr("音源（0 未处理 UNPROCESSED / 1 语音识别 VOICE_RECOGNITION）", "Audio source (0 UNPROCESSED / 1 VOICE_RECOGNITION)"), null),
    )

    /** 把一帧填进 [out]（长度等于 [COLUMNS]）。 */
    fun fill(samples: FloatArray, source: MicAudioSource, out: DoubleArray) {
        val rms = AudioLevelMath.rms(samples).toDouble()
        val peak = AudioLevelMath.peak(samples).toDouble()
        out[0] = dbfs(rms)
        out[1] = dbfs(peak)
        out[2] = if (peak == 0.0) 1.0 else 0.0
        out[3] = if (peak >= MIC_CLIP_LEVEL) 1.0 else 0.0
        out[4] = when (source) {
            MicAudioSource.UNPROCESSED -> SOURCE_UNPROCESSED
            MicAudioSource.VOICE_RECOGNITION -> SOURCE_VOICE_RECOGNITION
        }
    }

    /** 幅度换成 dBFS；0（全零）和非有限值没有电平，是 NaN。不设下限。 */
    fun dbfs(amplitude: Double): Double =
        if (amplitude > 0.0 && amplitude.isFinite()) 20.0 * log10(amplitude) else Double.NaN
}
