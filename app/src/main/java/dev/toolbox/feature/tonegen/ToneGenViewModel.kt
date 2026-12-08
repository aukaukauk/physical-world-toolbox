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
import dev.toolbox.ui.components.NumberEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update

/**
 * 用户设定的参数。
 *
 * @property entry 正在用数字键盘改频率时已经输入的字符；为 null 是没在改。按「完成」才写进 [hz]。
 */
data class ToneSettings(
    val hz: Double = ToneMath.DEFAULT_HZ,
    val waveform: Waveform = Waveform.SINE,
    val levelDb: Int = AudioLevel.DEFAULT_DB,
    val entry: NumberEntry? = null,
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

    /** 点了频率：开始输入，原来的值整段选中。 */
    fun startEntry() = settings.update { it.copy(entry = NumberEntry(ToneMath.formatHz(it.hz), maxDecimals = 1)) }

    /** 数字键盘按了一下，[entry] 是按完以后的字符。没在输入时不理。 */
    fun typeEntry(entry: NumberEntry) = settings.update { if (it.entry != null) it.copy(entry = entry) else it }

    /** 按了「完成」：空的、认不出来的按放弃算，超出范围的夹到 20–20000 Hz。 */
    fun finishEntry() {
        val hz = settings.value.entry?.let { ToneMath.parseHz(it.text) }
        if (hz != null) setHz(hz) else cancelEntry()
    }

    /** 放弃这次输入，频率不变。 */
    fun cancelEntry() = settings.update { it.copy(entry = null) }

    /** 频率一改，没输完的那次输入就作废（输入中途按了音名的「+」「−」）。 */
    private fun setHz(hz: Double) {
        val clamped = ToneMath.clamp(hz)
        settings.update { it.copy(hz = clamped, entry = null) }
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
