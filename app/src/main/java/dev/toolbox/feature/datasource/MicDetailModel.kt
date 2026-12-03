package dev.toolbox.feature.datasource

import dev.toolbox.R
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus

/** 低于这个电平就当作「收到的全是 0」（数字静音）。和声级计的「无信号」门限一致。 */
const val MIC_SILENCE_DBFS = -110f

/** 采样绝对值到这里就算削波（16 位满幅是 32767 / 32768）。 */
const val MIC_CLIP_LEVEL = 0.999f

/** 「削波」一项看最近多久。 */
const val MIC_CLIP_WINDOW_NANOS = 1_000_000_000L

/**
 * 麦克风的实时读数（每帧更新，界面降频显示）。
 *
 * @property frameSamples 这一帧有几个采样（48 kHz、20 ms 一帧时是 960）。
 * @property lastClipNanos 最近一次削波的帧的时间戳；没有过为 null。
 * @property clipping 最近 [MIC_CLIP_WINDOW_NANOS] 之内有没有削波。
 */
data class MicLive(
    val levelDbfs: Float,
    val frameSamples: Int,
    val clipping: Boolean,
    val lastClipNanos: Long?,
)

/** 收到一帧后更新实时读数。纯函数，单元测试覆盖。 */
fun micLiveStep(previous: MicLive?, samples: FloatArray, timestampNanos: Long): MicLive {
    val clipped = AudioLevelMath.peak(samples) >= MIC_CLIP_LEVEL
    val lastClip = if (clipped) timestampNanos else previous?.lastClipNanos
    return MicLive(
        levelDbfs = AudioLevelMath.levelDbfs(samples),
        frameSamples = samples.size,
        clipping = lastClip != null && timestampNanos - lastClip in 0..MIC_CLIP_WINDOW_NANOS,
        lastClipNanos = lastClip,
    )
}

/**
 * 麦克风数据源页的状态。纯数据，预览可以直接构造。
 *
 * @property present 本机有没有麦克风。
 * @property live 最近的电平；没有权限、还没有数据或出了问题时为 null（断流前的最后一帧不算在读）。
 * @property failure 打不开或中途断了；页面说明原因并给「重试」。
 * @property sourceName 实际打开的音源名称（「未处理」「语音识别」）；打开之前为 null。
 * @property sampleRateHz 实际采样率；打开之前为 null。
 * @property waiting 已经在开 / 已经打开，但还没有收到数据。
 */
data class MicDetailUiState(
    val present: Boolean = true,
    val live: MicLive? = null,
    val failure: MicFailure? = null,
    val sourceName: String? = null,
    val sampleRateHz: Int? = null,
    val waiting: Boolean = false,
    val tools: List<ToolChip> = emptyList(),
    val laterHint: LaterAction? = null,
) {
    /** 收到的采样全是 0（模拟器的麦克风就是这样）。 */
    val silent: Boolean get() = live != null && live.levelDbfs <= MIC_SILENCE_DBFS
}

/**
 * 合成麦克风页的状态：出了问题时不给电平，带上原因；音源和采样率只写实际打开的那个。纯函数，单元测试覆盖。
 *
 * @param active 权限到位、页面在看。
 */
fun micDetailState(base: MicDetailUiState, active: Boolean, live: MicLive?, status: MicStatus): MicDetailUiState {
    val failure = (status as? MicStatus.Failed)?.reason
    val running = status as? MicStatus.Running
    val shown = if (failure != null || !active) null else live
    return base.copy(
        live = shown,
        failure = if (active) failure else null,
        sourceName = running?.sourceName,
        sampleRateHz = running?.sampleRateHz,
        waiting = active && failure == null && shown == null,
    )
}

/** 麦克风页的硬件信息：采样率、位深、声道、音频源、每帧采样数、削波。还不知道的写「—」。 */
fun micInfoFields(state: MicDetailUiState): List<InfoField> = listOf(
    InfoField(
        InfoKind.SAMPLE_RATE,
        state.sampleRateHz?.let { InfoValue.Quantity(DetailFormat.smart(it / 1000f) ?: "", R.string.datasource_khz) }
            ?: InfoValue.Missing,
    ),
    InfoField(InfoKind.BIT_DEPTH, InfoValue.Res(R.string.datasource_bit_depth_16)),
    InfoField(InfoKind.CHANNELS, InfoValue.Res(R.string.datasource_mono)),
    InfoField(InfoKind.AUDIO_SOURCE, state.sourceName?.let { InfoValue.Text(it) } ?: InfoValue.Missing),
    InfoField(
        InfoKind.FRAME,
        state.live?.let { InfoValue.Count(R.string.datasource_frame_samples, it.frameSamples) } ?: InfoValue.Missing,
    ),
    InfoField(
        InfoKind.CLIPPING,
        state.live?.let { InfoValue.Res(if (it.clipping) R.string.datasource_clipping_yes else R.string.datasource_clipping_no) }
            ?: InfoValue.Missing,
    ),
)
