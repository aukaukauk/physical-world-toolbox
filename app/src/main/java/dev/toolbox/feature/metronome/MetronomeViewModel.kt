package dev.toolbox.feature.metronome

import android.content.Context
import android.media.AudioAttributes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.audio.AudioFocusMode
import dev.toolbox.core.audio.AudioOutput
import dev.toolbox.core.audio.AudioOutputConfig
import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.int
import dev.toolbox.core.settings.put
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 用户设定的参数。
 *
 * @property patterns 改过轻重的拍号，各记各的；没改过的用 [Meter.accents]。
 */
data class MetronomeSettings(
    val bpm: Int = MetronomeMath.DEFAULT_BPM,
    val meter: Meter = Meter.FOUR_FOUR,
    val output: BeatOutput = BeatOutput.BOTH,
    val division: Division = Division.NONE,
    val patterns: Map<Meter, List<Accent>> = emptyMap(),
) {
    fun accentsOf(meter: Meter): List<Accent> = patterns[meter] ?: meter.accents

    /** 把现在这个拍号的第 [beat] 拍换成下一种轻重。 */
    fun withNextAccent(beat: Int): MetronomeSettings {
        val now = accentsOf(meter)
        if (beat !in now.indices) return this
        return copy(patterns = patterns + (meter to now.mapIndexed { i, a -> if (i == beat) a.next else a }))
    }
}

/**
 * 节拍器的界面状态（纯数据）。
 *
 * @property outputs 本机能用的输出方式（没有振动马达时只有声音，没有扬声器时只有振动）。
 * @property stopReason 上一次不是用户自己停的原因（拔耳机、声音打不开）；为 null 不提示。
 */
data class MetronomeUiState(
    val settings: MetronomeSettings = MetronomeSettings(),
    val running: Boolean = false,
    val outputs: List<BeatOutput> = BeatOutput.entries,
    val stopReason: StopReason? = null,
) {
    val canChooseOutput: Boolean get() = outputs.size > 1
}

/** 指示灯：此刻在放小节里的第几拍。 */
data class BeatIndicator(val beatInBar: Int, val meter: Meter)

/**
 * 节拍器。
 *
 * - **有声音时**：[AudioOutput]（不要音频焦点，可以跟着音乐练）+ [MetronomeGenerator]，拍子按音频流的采样位置排，
 *   速度、拍号、轻重、细分从下一拍起生效（[MetronomeClock]）。要振动时另开 [VibrationLoop]，按 `AudioTrack` 的时间戳对齐到声音。
 * - **只振动时**：不开音频，振动线程按单调时钟的绝对时刻排（[VirtualTimebase]），同样不累积误差。
 * - 指示灯：页面问 [beatAt]，按此刻放出来的帧号查节拍表，和声音同步。快到下一拍时逐帧问，两拍之间用 [awaitNextBeat] 睡着。
 * - 退到后台、离开页面立即停止（页面里的 `AudioPageEffects`）；拔耳机时声音那一路停下，振动也跟着停。
 */
class MetronomeViewModel(
    context: Context,
    hasSpeaker: Boolean,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private val output = AudioOutput(
        context,
        AudioOutputConfig(focus = AudioFocusMode.NONE, contentType = AudioAttributes.CONTENT_TYPE_SONIFICATION),
    )
    private val vibrator = BeatVibrator(context)
    private val outputs: List<BeatOutput> = when {
        vibrator.available && hasSpeaker -> BeatOutput.entries
        vibrator.available -> listOf(BeatOutput.VIBRATION)
        else -> listOf(BeatOutput.SOUND)
    }
    private val tapTempo = TapTempo()

    private val _state = MutableStateFlow(
        MetronomeUiState(
            settings = MetronomeSettings(
                bpm = MetronomeMath.clampBpm(options.int(OptionKey.BPM, MetronomeMath.DEFAULT_BPM, 1..Int.MAX_VALUE)),
                meter = options.choice(OptionKey.METER, Meter.FOUR_FOUR),
                output = options.choice(OptionKey.OUTPUT, BeatOutput.BOTH).takeIf { it in outputs } ?: outputs.first(),
                division = options.choice(OptionKey.DIVISION, Division.NONE),
                patterns = Meter.entries.mapNotNull { m ->
                    MetronomeMath.decodeAccents(options.read(accentsKey(m)), m)?.let { m to it }
                }.toMap(),
            ),
            outputs = outputs,
        ),
    )
    val state: StateFlow<MetronomeUiState> = _state.asStateFlow()

    /** 现在走的节拍表，没在跑时为 null。开始、停下、换时基时换，[awaitNextBeat] 靠它提前醒。 */
    private val clocks = MutableStateFlow<MetronomeClock?>(null)
    private var clock: MetronomeClock?
        get() = clocks.value
        set(value) {
            clocks.value = value
        }

    @Volatile
    private var timebase: BeatTimebase? = null
    private var vibration: VibrationLoop? = null

    init {
        // 声音那一路自己停了（拔耳机、打不开、出错）：整个节拍器跟着停，说明原因
        viewModelScope.launch {
            output.state.collect { out ->
                val reason = (out as? AudioOutputState.Idle)?.lastStop ?: return@collect
                if (reason != StopReason.REQUESTED && _state.value.running && _state.value.settings.output.sound) {
                    halt()
                    _state.update { it.copy(stopReason = reason) }
                }
            }
        }
    }

    fun toggle() {
        if (_state.value.running) stop() else start()
    }

    private fun start() {
        val s = _state.value.settings
        val rate = output.sampleRate
        val c = MetronomeClock(rate, s.bpm, s.meter, s.accentsOf(s.meter), s.division)
        clock = c
        if (s.output.sound) {
            val tb = AudioTimebase(output)
            timebase = tb
            output.gain = 1f
            output.start(MetronomeGenerator(rate, c))
            if (s.output.vibrate) vibration = VibrationLoop(c, tb, vibrator, drivesClock = false).also { it.start() }
        } else {
            val tb = VirtualTimebase(System.nanoTime() + VIBRATION_LEAD_NANOS, rate)
            timebase = tb
            vibration = VibrationLoop(c, tb, vibrator, drivesClock = true).also { it.start() }
        }
        _state.update { it.copy(running = true, stopReason = null) }
    }

    /** 立即停止。离开页面、退到后台时页面调用。 */
    fun stop() {
        if (!_state.value.running && clock == null) return
        halt()
    }

    private fun halt() {
        vibration?.stop()
        vibration = null
        output.stop()
        clock = null
        timebase = null
        _state.update { it.copy(running = false) }
    }

    /** 刻度拖到的、直接输入的速度，夹到 30–260 BPM。 */
    fun enterBpm(bpm: Int) = setBpm(bpm)

    private fun setBpm(bpm: Int) {
        val clamped = MetronomeMath.clampBpm(bpm)
        _state.update { it.copy(settings = it.settings.copy(bpm = clamped)) }
        clock?.requestBpm(clamped)
        options.put(OptionKey.BPM, clamped)
    }

    fun selectMeter(meter: Meter) {
        _state.update { it.copy(settings = it.settings.copy(meter = meter)) }
        clock?.requestMeter(meter, _state.value.settings.accentsOf(meter))
        options.put(OptionKey.METER, meter)
    }

    /** 点了第 [beat] 拍的拍块：换一种轻重，按拍号分别记住。 */
    fun cycleAccent(beat: Int) {
        _state.update { it.copy(settings = it.settings.withNextAccent(beat)) }
        val s = _state.value.settings
        val accents = s.accentsOf(s.meter)
        clock?.requestMeter(s.meter, accents)
        options.write(accentsKey(s.meter), MetronomeMath.encodeAccents(accents))
    }

    fun selectDivision(division: Division) {
        _state.update { it.copy(settings = it.settings.copy(division = division)) }
        clock?.requestDivision(division)
        options.put(OptionKey.DIVISION, division)
    }

    /** 选输出方式：声音、振动、声音 + 振动（只接受本机能用的）。 */
    fun selectOutput(next: BeatOutput) {
        val current = _state.value.settings.output
        if (next == current || next !in outputs) return
        _state.update { it.copy(settings = it.settings.copy(output = next)) }
        options.put(OptionKey.OUTPUT, next)
        if (!_state.value.running) return
        if (next.sound != current.sound) {
            // 要不要音频流变了（换了时基）：重新开始
            halt()
            start()
        } else if (next.vibrate != current.vibrate) {
            vibration?.stop()
            vibration = null
            val c = clock
            val tb = timebase
            if (next.vibrate && c != null && tb != null) {
                vibration = VibrationLoop(c, tb, vibrator, drivesClock = false).also { it.start() }
            }
        }
    }

    /** 点按测速：点两次以上得出速度，立即用上（在跑时从下一拍起）。 */
    fun tap() {
        tapTempo.tap(System.nanoTime())?.let(::setBpm)
    }

    /** 此刻（[nanoTime]，帧时间）放出来的是小节里的第几拍；没在跑或第一拍还没出来时为 null。 */
    fun beatAt(nanoTime: Long): BeatIndicator? {
        val c = clock ?: return null
        val frame = timebase?.frameAt(nanoTime) ?: return null
        val s = c.schedule
        val k = s.beatAt(frame)
        if (k < 0) return null
        return BeatIndicator(s.beatInBar(k), s.meterOf(k))
    }

    /**
     * 睡到快要换灯的时候：下一拍前 [WATCH_NANOS] 醒；节拍器停了、重新开始了马上醒。[nanoTime] 是刚问过 [beatAt] 的那一帧的时间。
     * 还没出声（不知道下一拍什么时候响），或者已经快到了，就不睡。
     *
     * 改速度、改拍号从还没排的那一拍起换，这一拍自己的位置不动，后面的才挪（[BeatSchedule.withChange]）。
     * 所以正在等的那一拍不会提前，睡着的时候改也赶得上。
     */
    suspend fun awaitNextBeat(nanoTime: Long) {
        val c = clock ?: return
        val tb = timebase ?: return
        val frame = tb.frameAt(nanoTime) ?: return
        val next = tb.nanosOf(c.schedule.nextBeatFrame(frame)) ?: return
        val nap = next - nanoTime - WATCH_NANOS
        if (nap > 0) withTimeoutOrNull(nap / 1_000_000) { clocks.first { it !== c } }
    }

    override fun onCleared() {
        vibration?.stop()
        output.release()
    }

    private companion object {
        fun accentsKey(meter: Meter): String = "${OptionKey.ACCENTS}_${meter.name}"

        /** 只振动时第一拍稍微晚一点，振动线程先起来。 */
        const val VIBRATION_LEAD_NANOS = 100_000_000L

        /** 离下一拍这么近就逐帧看指示灯：音频时间戳校正几毫秒、主线程忙一两帧，灯都不会亮晚。 */
        const val WATCH_NANOS = 50_000_000L
    }
}
