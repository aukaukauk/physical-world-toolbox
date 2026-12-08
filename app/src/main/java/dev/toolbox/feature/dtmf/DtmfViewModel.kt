package dev.toolbox.feature.dtmf

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.audio.AudioOutput
import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.active
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * DTMF 按键音的界面状态（纯数据）。
 *
 * @property text 按过的、听到的键，按顺序连成一串；听到的两段之间隔一个空格。
 * @property sounding 自己正在发的键：按住的那个，或者按顺序播放到的那个（音与音之间的停顿里是 null）。
 * @property heard 正在听到的键。
 * @property playing 正在把 [text] 按顺序放出来。
 * @property listening 正在听：这时键盘不发声，只用来标出听到的键。
 * @property micFailure 麦克风打不开或中途断了（只在 [listening] 时有）。
 * @property stopReason 上一次声音不是自己停的原因（被抢焦点、打不开）；为 null 不提示。
 * @property emitting 声音输出开着（发声中和之后的一小段）：页面据此保持亮屏。
 */
data class DtmfUiState(
    val text: String = "",
    val sounding: DtmfKey? = null,
    val heard: DtmfKey? = null,
    val playing: Boolean = false,
    val listening: Boolean = false,
    val micFailure: MicFailure? = null,
    val stopReason: StopReason? = null,
    val emitting: Boolean = false,
) {
    /** 键盘上要标出来的键。 */
    val lit: DtmfKey? get() = if (listening) heard else sounding
    val canPlay: Boolean get() = playing || (!listening && text.any { DtmfKey.of(it) != null })
    val canErase: Boolean get() = text.isNotEmpty()

    /** 串里最后一个键：页面上写它的两个频率。 */
    val last: DtmfKey? get() = text.lastOrNull { it != DtmfMath.SEPARATOR }?.let(DtmfKey::of)
}

/**
 * DTMF 按键音：按键发声、把按过的一串按顺序放出来，或者用麦克风把听到的按键音解成数字。
 *
 * - 发声走 [AudioOutput] + [DtmfGenerator]。第一次按键时打开输出，最后一个音放完 [IDLE_STOP_MILLIS] 后关掉
 *   （连着按的时候不用每一下都重新打开）。离开页面、退到后台由页面调用 [stop]。
 * - 听取时才订阅麦克风（页面在权限到位后调用 [setMicReady]），解码在 Default 线程上做（[DtmfDecoder]）。
 *   听的时候自己不发声：不然麦克风听到的就是自己。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DtmfViewModel(context: Context, private val microphone: MicrophoneSource?) : ViewModel() {

    private val output = AudioOutput(context)
    private val generator = DtmfGenerator(output.sampleRate)

    private val text = MutableStateFlow("")
    private val pressed = MutableStateFlow<DtmfKey?>(null)

    /** 按顺序播放的进度；没在播放时是 null。 */
    private val playback = MutableStateFlow<Playback?>(null)
    private val listening = MutableStateFlow(false)
    private val micReady = MutableStateFlow(false)

    private var playJob: Job? = null
    private var idleStop: Job? = null

    /** 按下一个键：记进串里，开始发声。听取时不响应。 */
    fun press(key: DtmfKey) {
        if (listening.value) return
        endPlayback()
        idleStop?.cancel()
        text.update { DtmfMath.append(it, key) }
        pressed.value = key
        generator.press(key)
        output.start(generator)
    }

    /** 松开 [key]。同时按着两个键时，只有后按的那个松开才停。 */
    fun release(key: DtmfKey) {
        if (pressed.value != key) return
        pressed.value = null
        generator.release()
        stopWhenIdle()
    }

    /** 把串里的键按顺序放一遍；正在放时是停止。 */
    fun togglePlay() {
        if (playback.value != null) {
            endPlayback()
            generator.cancel()
            stopWhenIdle()
            return
        }
        val keys = DtmfMath.keysOf(text.value)
        if (listening.value || keys.isEmpty()) return
        idleStop?.cancel()
        pressed.value = null
        val sequence = generator.play(keys)
        output.start(generator)
        playback.value = Playback(0, null)
        playJob = viewModelScope.launch {
            // 进度由音频线程按采样位置推，这里隔一会儿读一次；输出打不开或被打断时也结束
            while (!sequence.finished && output.state.value.active) {
                val index = sequence.position
                playback.value = Playback(index, keys[index].takeIf { sequence.sounding })
                delay(POLL_MILLIS)
            }
            playback.value = null
            stopWhenIdle()
        }
    }

    fun backspace() {
        endPlaybackAndSilence()
        text.update(DtmfMath::backspace)
    }

    fun clear() {
        endPlaybackAndSilence()
        text.value = ""
    }

    /** 开始 / 停止听取。开始听的时候先把自己的声音停掉。 */
    fun toggleListening() {
        val on = !listening.value
        if (on) stop()
        listening.value = on
    }

    /** 麦克风权限到位后由页面置 true，这时（并且在听取时）才订阅麦克风。 */
    fun setMicReady(ready: Boolean) {
        micReady.value = ready
    }

    /** 麦克风打不开或断了之后，用户点「重试」。 */
    fun retryMic() {
        microphone?.retry()
    }

    /** 立即停止发声。离开页面、退到后台时页面调用。 */
    fun stop() {
        endPlayback()
        idleStop?.cancel()
        pressed.value = null
        generator.release()
        generator.cancel()
        output.stop()
    }

    private fun endPlayback() {
        playJob?.cancel()
        playJob = null
        playback.value = null
    }

    private fun endPlaybackAndSilence() {
        if (playback.value == null) return
        endPlayback()
        generator.cancel()
        stopWhenIdle()
    }

    private fun stopWhenIdle() {
        idleStop?.cancel()
        idleStop = viewModelScope.launch {
            delay(IDLE_STOP_MILLIS)
            output.stop()
        }
    }

    /** 正在听到的键；每次（重新）开始听先发一个 null。听到的键直接记进 [text]。 */
    private val heard: Flow<DtmfKey?> = combine(listening, micReady) { on, ready -> on && ready }
        .distinctUntilChanged()
        .flatMapLatest { on -> if (on && microphone != null) decode(microphone) else flowOf(null) }
        .flowOn(Dispatchers.Default)

    private fun decode(mic: MicrophoneSource): Flow<DtmfKey?> = flow {
        emit(null)
        // 麦克风的流会重放上一帧：开始听之前的不要
        val since = SystemClock.elapsedRealtimeNanos()
        var decoder: DtmfDecoder? = null
        var rate = 0
        var current: DtmfKey? = null
        // 上一个键什么时候停的；这一次听取的第一个键和之前的隔开
        var quietSince = Long.MIN_VALUE
        mic.readings.collect { frame ->
            if (frame.timestampNanos < since) return@collect
            if (decoder == null || rate != frame.sampleRateHz) {
                rate = frame.sampleRateHz
                decoder = DtmfDecoder(rate)
            }
            val active = decoder ?: return@collect
            active.process(frame.samples) { key ->
                val gap = if (quietSince == Long.MIN_VALUE) Double.MAX_VALUE else (frame.timestampNanos - quietSince) / 1e9
                text.update { DtmfMath.append(it, key, gap) }
            }
            val now = active.current
            if (now != null) quietSince = frame.timestampNanos
            if (now != current) {
                current = now
                emit(now)
            }
        }
    }

    private val emitState = combine(pressed, playback, output.state) { held, play, out ->
        EmitState(
            sounding = held ?: play?.key,
            playing = play != null,
            stopReason = (out as? AudioOutputState.Idle)?.lastStop?.takeIf { it != StopReason.REQUESTED },
            active = out.active,
        )
    }

    private val listenState = combine(listening, heard, microphone?.status ?: flowOf(MicStatus.Idle)) { on, key, status ->
        ListenState(on, key.takeIf { on }, (status as? MicStatus.Failed)?.reason.takeIf { on })
    }

    val state: StateFlow<DtmfUiState> = combine(text, emitState, listenState) { t, emit, listen ->
        DtmfUiState(
            text = t,
            sounding = emit.sounding,
            heard = listen.heard,
            playing = emit.playing,
            listening = listen.on,
            micFailure = listen.failure,
            stopReason = emit.stopReason,
            emitting = emit.active,
        )
    }.stateInScreen(viewModelScope, DtmfUiState())

    override fun onCleared() = output.release()

    /** 按顺序播放到第 [index] 个键；[key] 是这一刻正在响的键（停顿里是 null）。 */
    private data class Playback(val index: Int, val key: DtmfKey?)

    private class EmitState(val sounding: DtmfKey?, val playing: Boolean, val stopReason: StopReason?, val active: Boolean)

    private class ListenState(val on: Boolean, val heard: DtmfKey?, val failure: MicFailure?)

    private companion object {
        /** 最后一个音放完以后，输出再开这么久；这期间再按键不用重新打开。 */
        const val IDLE_STOP_MILLIS = 1_500L

        /** 读播放进度的间隔。 */
        const val POLL_MILLIS = 30L
    }
}
