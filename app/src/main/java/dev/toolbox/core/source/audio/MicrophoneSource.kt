package dev.toolbox.core.source.audio

import android.content.Context
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.source.DataSource
import dev.toolbox.core.source.Reading
import dev.toolbox.core.source.SourceInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import dev.toolbox.core.source.shareWhileForeground

/**
 * 一帧麦克风采样。
 *
 * @property samples 单声道 PCM，归一化到 −1..1。
 * @property sampleRateHz 采样率，目标 48 000。
 */
class AudioFrame(
    val samples: FloatArray,
    val sampleRateHz: Int,
    override val timestampNanos: Long,
) : Reading

/** 麦克风的硬件信息：用了哪个音源、实际采样率。 */
data class MicrophoneInfo(
    override val name: String,
    override val vendor: String,
    val sampleRateHz: Int,
    /** 实际用上的音源，如「未处理」或「语音识别」。 */
    val audioSourceName: String,
) : SourceInfo

/**
 * 麦克风数据源。**v0.0.1 第 2 步只留了接口位置，还没有实现**：[readings] 不发出任何数据。
 *
 * 实现要点（见任务书「声级计」）：48 kHz 单声道；优先 `MediaRecorder.AudioSource.UNPROCESSED`
 * （`AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED` 为 true 时），否则 `VOICE_RECOGNITION`；
 * 用 `callbackFlow` 在独立线程里读 `AudioRecord`，`awaitClose` 里 stop/release，
 * 最后 `.shareWhileForeground(foreground, scope)`，和 [dev.toolbox.core.source.SensorSource] 一样。
 * 没有 RECORD_AUDIO 权限时不要打开 AudioRecord。
 *
 * 这个文件归做声级计的人所有。
 */
class MicrophoneSource(
    @Suppress("unused") private val context: Context,
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
) : DataSource<AudioFrame> {
    override val id = DataSourceId.MICROPHONE

    override val info: MicrophoneInfo = MicrophoneInfo(
        name = "",
        vendor = "",
        sampleRateHz = 48_000,
        audioSourceName = "",
    )

    // TODO(声级计)：换成真正的 AudioRecord 采集
    override val readings: SharedFlow<AudioFrame> = emptyFlow<AudioFrame>().shareWhileForeground(foreground, scope)
}
