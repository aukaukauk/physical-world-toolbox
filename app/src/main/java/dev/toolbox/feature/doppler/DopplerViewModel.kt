package dev.toolbox.feature.doppler

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.AudioOutput
import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.active
import dev.toolbox.core.audio.observeOutputRoute
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.tonegen.ToneGenerator
import dev.toolbox.feature.tonegen.Waveform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 多普勒测速。
 *
 * - 双机：订阅麦克风（只在测量期间），每帧在计算线程上交给 [DopplerSession]（下变频 → 基带谱 → 找峰、校零、换算速度）。
 *   写法同声呐：丢掉订阅前重放的旧帧，另起协程盯麦克风状态，3 秒没有帧算打不开。
 * - 单机：同时放和录。照声呐的顺序，先订阅麦克风，收到第一帧真实录音后才开始放载波，分析器减掉直流只看反射。
 *   发声那一路自己停了（拔耳机、被抢焦点、打不开）时整个测量跟着停。调了发声电平或媒体音量时重新校零：
 *   载波幅度一变，减掉直流后剩下的台阶在两侧都亮，会被当成手在动。
 * - 当声源：[ToneGenerator] 放正弦，经 [AudioOutput]。拔耳机、被抢焦点时停下并说明原因。
 *
 * 切页签、换载波时先停。退到后台、离开页面由页面调用 [stop]（`AudioPageEffects`）。
 *
 * @param microphone 麦克风数据源；本机没有麦克风时为 null（页面显示本机不支持）。
 * @param hasSpeaker 本机有扬声器；没有时单机和当声源都做不了。
 */
class DopplerViewModel(
    context: Context,
    private val microphone: MicrophoneSource?,
    private val hasSpeaker: Boolean,
) : ViewModel() {

    private val output = AudioOutput(context)
    private val tone = ToneGenerator(output.sampleRate)
    private val settings = MutableStateFlow(DopplerSettings())
    private val listen = MutableStateFlow(DopplerListen())
    private val stopReason = MutableStateFlow<StopReason?>(null)
    private val trendState = MutableStateFlow(DopplerTrend.EMPTY)

    /** 测速曲线：计算线程每几帧发一份快照，页面接到图表缓冲上。 */
    val trend: StateFlow<DopplerTrend> = trendState.asStateFlow()

    private val declared: NearUltrasound = nearUltrasound(context)
    private val audioManager: AudioManager? = context.getSystemService(AudioManager::class.java)

    private val base = DopplerUiState(
        available = microphone != null,
        hasSpeaker = hasSpeaker,
        speakerNearUltrasound = declared.speaker,
        micNearUltrasound = declared.mic,
    )

    val state: StateFlow<DopplerUiState> = combine(
        settings,
        listen,
        stopReason,
        observeOutputRoute(context).onStart { emit(OutputRoute.SPEAKER) },
        output.state,
    ) { s, l, reason, predicted, out ->
        base.copy(
            settings = s,
            listen = l,
            emitting = out.active,
            route = (out as? AudioOutputState.Playing)?.route ?: predicted,
            stopReason = reason,
        )
    }.stateInScreen(viewModelScope, base)

    /** 只在主线程上读写。 */
    private var job: Job? = null

    /** 点了「重新校零」，下一帧在计算线程上生效。 */
    private val rezeroRequested = AtomicBoolean(false)

    /** 这次听的测量放着载波（单机）。只在主线程上读写。 */
    private var reflecting = false

    init {
        // 发声自己停了（拔耳机、被抢焦点、打不开）：说明原因；单机模式没了载波测不了，整个测量跟着停
        viewModelScope.launch {
            output.state.collect { out ->
                val action = outputStopped(reflecting, (out as? AudioOutputState.Idle)?.lastStop) ?: return@collect
                if (action.stopMeasuring) stop()
                stopReason.value = action.reason
            }
        }
    }

    /** 开始 / 停止。 */
    fun toggle() {
        if (job != null || output.state.value.active) {
            stop()
            return
        }
        when (settings.value.mode) {
            DopplerMode.LISTEN -> beginListening(reflect = false)
            DopplerMode.REFLECT -> if (hasSpeaker) beginListening(reflect = true)
            DopplerMode.EMIT -> if (hasSpeaker) emit()
        }
    }

    /** 麦克风出错后点「重试」：重新开始听（重新订阅一次就会重新打开麦克风）。 */
    fun retry() {
        val mode = settings.value.mode
        if (job == null && mode != DopplerMode.EMIT) beginListening(reflect = mode == DopplerMode.REFLECT)
    }

    /** 立即停止。离开页面、退到后台、权限被收回时页面调用。 */
    fun stop() {
        job?.cancel()
        job = null
        reflecting = false
        output.stop()
        listen.update { it.copy(listening = false) }
    }

    fun selectMode(mode: DopplerMode) {
        if (mode == settings.value.mode) return
        stop()
        stopReason.value = null
        // 麦克风出错只属于出错时那一格：换页签就清掉，回来时从未开始的样子重来
        listen.update { it.copy(failure = null) }
        settings.update { it.copy(mode = mode) }
    }

    fun selectCarrier(index: Int) {
        if (index == settings.value.carrierIndex || index !in DopplerMath.CARRIERS_HZ.indices) return
        stop()
        settings.update { it.copy(carrierIndex = index) }
    }

    /** 发声电平：正在发声时平滑地滑过去，不用停；单机时顺带重新校零。 */
    fun stepLevel(up: Boolean) {
        val before = settings.value.levelDb
        val db = AudioLevel.stepDb(before, up)
        settings.update { it.copy(levelDb = db) }
        output.gain = AudioLevel.dbToGain(db.toDouble())
        if (reflecting && db != before) rezeroRequested.set(true)
    }

    fun rezero() {
        if (job != null) rezeroRequested.set(true)
    }

    /** 按当前的载波和电平开始放正弦（当声源，或单机的载波）。 */
    private fun emit() {
        val s = settings.value
        stopReason.value = null
        tone.frequency = DopplerMath.carrierHz(s.carrierIndex)
        tone.waveform = Waveform.SINE
        output.gain = AudioLevel.dbToGain(s.levelDb.toDouble())
        output.start(tone)
    }

    private fun beginListening(reflect: Boolean) {
        val mic = microphone
        val mode = if (reflect) DopplerMode.REFLECT else DopplerMode.LISTEN
        if (mic == null) {
            listen.update { it.copy(failure = MicFailure.OPEN_FAILED, mode = mode) }
            return
        }
        val carrier = DopplerMath.carrierHz(settings.value.carrierIndex)
        rezeroRequested.set(false)
        stopReason.value = null
        trendState.value = DopplerTrend.EMPTY
        listen.value = DopplerListen(listening = true, mode = mode)
        reflecting = reflect
        job = viewModelScope.launch {
            val since = SystemClock.elapsedRealtimeNanos()
            var framesSeen = false
            // 麦克风状态：订阅之后见到过「正在打开 / 在录」，再变成失败才算这一次失败（之前留下的失败不算）
            launch {
                var live = false
                mic.status.collect { s ->
                    when (s) {
                        is MicStatus.Opening, is MicStatus.Running -> live = true
                        is MicStatus.Failed -> if (live) fail(s.reason)
                        MicStatus.Idle -> Unit
                    }
                }
            }
            // 迟迟没有录音（打开失败但状态没变化）：也算打不开
            launch {
                delay(START_TIMEOUT_MILLIS)
                if (!framesSeen) fail((mic.status.value as? MicStatus.Failed)?.reason ?: MicFailure.OPEN_FAILED)
            }
            val session = DopplerSession(carrier, reflect)
            var volume = if (reflect) mediaVolume() else null
            mic.readings.collect { frame ->
                // 跳过订阅前重放的旧帧
                if (frame.timestampNanos < since) return@collect
                // 单机：麦克风真的在录了才放载波，开头那一段才录得到
                if (!framesSeen && reflect) emit()
                framesSeen = true
                // 单机：按了音量键，载波跟着变，和点电平步进器一样重新校零。这时变了的声音一般还没录进来，
                // 校零要等两侧静下来才定基线，台阶落在校零期间就不会被当成手在动
                if (reflect) {
                    val now = mediaVolume()
                    if (now != volume) {
                        volume = now
                        rezeroRequested.set(true)
                    }
                }
                val rezero = rezeroRequested.getAndSet(false)
                val update = withContext(Dispatchers.Default) {
                    session.push(frame.samples, frame.sampleRateHz, frame.timestampNanos, rezero)
                }
                listen.update { if (it.listening) it.copy(readout = update.readout) else it }
                update.trend?.let { trendState.value = it }
            }
        }
    }

    /** 媒体音量的档位；读不到为 null。 */
    private fun mediaVolume(): Int? =
        audioManager?.let { runCatching { it.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull() }

    private fun fail(reason: MicFailure) {
        stop()
        listen.update { it.copy(failure = reason) }
    }

    override fun onCleared() {
        job?.cancel()
        output.release()
    }

    private companion object {
        const val START_TIMEOUT_MILLIS = 3_000L
    }
}

/** 系统对近超声的两条声明（参考信息）。 */
private class NearUltrasound(val speaker: Boolean, val mic: Boolean)

/**
 * 读系统的近超声声明：等于 "true" 才算声明了。兼容性定义把近超声定为 18.5–20 kHz，18 kHz 在这一段之外、厂商不填也常见，
 * 所以只在说明里多一句，不参与任何判定。
 */
private fun nearUltrasound(context: Context): NearUltrasound {
    val audioManager = context.getSystemService(AudioManager::class.java)
    fun declared(key: String): Boolean = runCatching { audioManager?.getProperty(key) == "true" }.getOrDefault(false)
    return NearUltrasound(
        speaker = declared(AudioManager.PROPERTY_SUPPORT_SPEAKER_NEAR_ULTRASOUND),
        mic = declared(AudioManager.PROPERTY_SUPPORT_MIC_NEAR_ULTRASOUND),
    )
}
