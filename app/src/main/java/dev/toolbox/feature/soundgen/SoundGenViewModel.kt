package dev.toolbox.feature.soundgen

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.AudioOutput
import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.active
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.doubleOrNull
import dev.toolbox.core.settings.int
import dev.toolbox.core.settings.put
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.updateAndGet

/**
 * 声音发生器的界面状态（纯数据）。
 *
 * @property stopReason 上一次不是用户自己停的原因（拔耳机、被抢焦点、打不开）；为 null 不提示。
 */
data class SoundGenUiState(
    val settings: SoundSettings = SoundSettings(),
    val playing: Boolean = false,
    val stopReason: StopReason? = null,
) {
    val mode: SoundMode get() = settings.mode
}

/** 扫频此刻放到哪：频率，和这一轮走了几成（0..1）。 */
data class SweepPosition(val hz: Double, val progress: Float)

/**
 * 声音发生器。参数一改就写进 [SoundGenerator]，正在放时下一个缓冲就听到：改频率相位连续，换波形、换档交叉淡变，
 * 改扫频的方式或时长从当前位置重新扫一轮。音量写进 [AudioOutput.gain]，平滑地滑过去。
 */
class SoundGenViewModel(
    context: Context,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private val output = AudioOutput(context)
    private val generator = SoundGenerator(output.sampleRate)
    private val settings = MutableStateFlow(savedSettings())
    val state: StateFlow<SoundGenUiState> = combine(settings, output.state) { s, out ->
        SoundGenUiState(
            settings = s,
            playing = out.active,
            stopReason = (out as? AudioOutputState.Idle)?.lastStop?.takeIf { it != StopReason.REQUESTED },
        )
    }.stateInScreen(viewModelScope, SoundGenUiState(settings.value))

    /** 播放 / 停止。 */
    fun toggle() {
        if (output.state.value.active) {
            stop()
        } else {
            val s = settings.value
            generator.apply(s)
            output.gain = AudioLevel.dbToGain(s.levelDb.toDouble())
            output.start(generator)
        }
    }

    /** 立即停止（淡出）。离开页面、退到后台时页面调用。 */
    fun stop() = output.stop()

    fun selectMode(mode: SoundMode) = change { it.copy(mode = mode) }

    /** 拖刻度或直接输入的频率，夹到 20–20000 Hz。 */
    fun setHz(hz: Double) = change { it.copy(hz = ToneMath.clamp(hz)) }

    fun selectWaveform(waveform: Waveform) = change { it.copy(waveform = waveform) }

    fun selectSweepMode(mode: SweepMode) = change { it.copy(sweep = it.sweep.copy(mode = mode)) }

    fun setSweepSeconds(seconds: Int) =
        change { it.copy(sweep = it.sweep.copy(seconds = seconds.coerceIn(SweepMath.MIN_SECONDS, SweepMath.MAX_SECONDS))) }

    fun selectNoise(kind: NoiseKind) = change { it.copy(noise = kind) }

    fun setLevel(db: Int) = change { it.copy(levelDb = db.coerceIn(AudioLevel.MIN_DB, AudioLevel.MAX_DB)) }

    /** 音量不记：一打开就很响会吓人。 */
    private fun savedSettings(): SoundSettings {
        val default = SoundSettings()
        return default.copy(
            mode = options.choice(OptionKey.MODE, default.mode),
            hz = options.doubleOrNull(OptionKey.HZ)?.let(ToneMath::clamp) ?: default.hz,
            waveform = options.choice(OptionKey.WAVEFORM, default.waveform),
            sweep = SweepSettings(
                mode = options.choice(OptionKey.SWEEP_MODE, default.sweep.mode),
                seconds = options.int(OptionKey.SWEEP_SECONDS, default.sweep.seconds, SweepMath.MIN_SECONDS..SweepMath.MAX_SECONDS),
            ),
            noise = options.choice(OptionKey.NOISE, default.noise),
        )
    }

    private fun save(s: SoundSettings) {
        options.put(OptionKey.MODE, s.mode)
        options.put(OptionKey.HZ, s.hz)
        options.put(OptionKey.WAVEFORM, s.waveform)
        options.put(OptionKey.SWEEP_MODE, s.sweep.mode)
        options.put(OptionKey.SWEEP_SECONDS, s.sweep.seconds)
        options.put(OptionKey.NOISE, s.noise)
    }

    private fun change(edit: (SoundSettings) -> SoundSettings) {
        val next = settings.updateAndGet(edit)
        save(next)
        generator.apply(next)
        output.gain = AudioLevel.dbToGain(next.levelDb.toDouble())
    }

    /**
     * 此刻（[nanoTime]，帧时间）扬声器里放到的扫频位置；没在扫频时为 null。
     * 按 `AudioTrack` 的时间戳对齐，和耳朵听到的一致（不是生成器已经写到的位置，那要早一个缓冲）。
     */
    fun sweepAt(nanoTime: Long): SweepPosition? {
        if (settings.value.mode != SoundMode.SWEEP) return null
        val plan = generator.sweepPlan ?: return null
        val frame = output.presentedFrame(nanoTime) ?: return null
        return SweepPosition(plan.frequencyAt(frame), plan.progressAt(frame).toFloat())
    }

    override fun onCleared() = output.release()
}
