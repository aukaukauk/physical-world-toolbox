package dev.toolbox.feature.tonegen

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.AudioOutput
import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.active
import dev.toolbox.core.audio.observeOutputRoute
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update

/** 用户设定的参数。 */
data class ToneSettings(
    val hz: Double = ToneMath.DEFAULT_HZ,
    val waveform: Waveform = Waveform.SINE,
    val levelDb: Int = AudioLevel.DEFAULT_DB,
    val askingFrequency: Boolean = false,
)

/**
 * 音调发生器的界面状态（纯数据）。
 *
 * @property route 声音从哪里出来：在放时是 `AudioTrack` 实际的路由，没在放时是系统给媒体声音选的设备。
 * @property stopReason 上一次不是用户自己停的原因（拔耳机、被抢焦点、打不开）；为 null 不提示。
 */
data class ToneGenUiState(
    val settings: ToneSettings = ToneSettings(),
    val playing: Boolean = false,
    val route: OutputRoute = OutputRoute.SPEAKER,
    val stopReason: StopReason? = null,
) {
    val hz: Double get() = settings.hz
    val note: NoteName? get() = ToneMath.nearestNote(hz)
    val canStepDown: Boolean get() = hz > ToneMath.MIN_HZ
    val canStepUp: Boolean get() = hz < ToneMath.MAX_HZ
    val canLevelDown: Boolean get() = settings.levelDb > AudioLevel.MIN_DB
    val canLevelUp: Boolean get() = settings.levelDb < AudioLevel.MAX_DB
    val warnings: List<ToneWarning> get() = ToneMath.warnings(hz, settings.levelDb, onSpeaker = route == OutputRoute.SPEAKER)
}

/**
 * 音调发生器。参数一改就写进生成器（[ToneGenerator] 的 `@Volatile` 字段），正在放时下一个缓冲就听到，相位连续。
 * 电平写进 [AudioOutput.gain]，平滑地滑过去。离开页面、退到后台由页面调用 [stop]（`AudioPageEffects`）。
 */
class ToneGenViewModel(context: Context) : ViewModel() {

    private val output = AudioOutput(context)
    private val generator = ToneGenerator(output.sampleRate)
    private val settings = MutableStateFlow(ToneSettings())

    val state: StateFlow<ToneGenUiState> = combine(
        settings,
        output.state,
        observeOutputRoute(context).onStart { emit(OutputRoute.SPEAKER) },
    ) { s, out, predicted ->
        ToneGenUiState(
            settings = s,
            playing = out.active,
            route = (out as? AudioOutputState.Playing)?.route ?: predicted,
            stopReason = (out as? AudioOutputState.Idle)?.lastStop?.takeIf { it != StopReason.REQUESTED },
        )
    }.stateInScreen(viewModelScope, ToneGenUiState())

    /** 播放 / 停止。 */
    fun toggle() {
        if (output.state.value.active) stop() else play()
    }

    private fun play() {
        val s = settings.value
        generator.frequency = s.hz
        generator.waveform = s.waveform
        output.gain = AudioLevel.dbToGain(s.levelDb.toDouble())
        output.start(generator)
    }

    /** 立即停止（淡出）。离开页面、退到后台时页面调用。 */
    fun stop() = output.stop()

    fun step(up: Boolean) = setHz(ToneMath.step(settings.value.hz, up))

    fun resetToA4() = setHz(ToneMath.A4_HZ)

    /** 键入的频率；关掉输入卡。 */
    fun enterHz(hz: Double) {
        settings.update { it.copy(askingFrequency = false) }
        setHz(hz)
    }

    fun askFrequency(show: Boolean) = settings.update { it.copy(askingFrequency = show) }

    private fun setHz(hz: Double) {
        val clamped = ToneMath.clamp(hz)
        settings.update { it.copy(hz = clamped) }
        generator.frequency = clamped
    }

    fun selectWaveform(waveform: Waveform) {
        settings.update { it.copy(waveform = waveform) }
        generator.waveform = waveform
    }

    fun stepLevel(up: Boolean) {
        val db = AudioLevel.stepDb(settings.value.levelDb, up)
        settings.update { it.copy(levelDb = db) }
        output.gain = AudioLevel.dbToGain(db.toDouble())
    }

    override fun onCleared() = output.release()
}
