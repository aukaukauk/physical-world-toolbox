package dev.toolbox.feature.noisegen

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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 用户设定的参数。 */
data class NoiseSettings(
    val kind: NoiseKind = NoiseKind.WHITE,
    val sweep: SweepSettings = SweepSettings(),
    val levelDb: Int = AudioLevel.DEFAULT_DB,
)

/**
 * 噪声 / 扫频的界面状态（纯数据）。
 *
 * @property exportHint 刚点了「导出 WAV」：按钮暂时显示「后续版本提供」。
 */
data class NoiseGenUiState(
    val settings: NoiseSettings = NoiseSettings(),
    val playing: Boolean = false,
    val route: OutputRoute = OutputRoute.SPEAKER,
    val stopReason: StopReason? = null,
    val exportHint: Boolean = false,
) {
    val kind: NoiseKind get() = settings.kind
    val canLevelDown: Boolean get() = settings.levelDb > AudioLevel.MIN_DB
    val canLevelUp: Boolean get() = settings.levelDb < AudioLevel.MAX_DB
    val canShorten: Boolean get() = settings.sweep.seconds > NoiseMath.MIN_SWEEP_SECONDS
    val canLengthen: Boolean get() = settings.sweep.seconds < NoiseMath.MAX_SWEEP_SECONDS
    val loud: Boolean get() = settings.levelDb >= AudioLevel.LOUD_DB
}

/**
 * 噪声 / 扫频。参数一改就写进 [NoiseGenerator]（`@Volatile` 字段），正在放时下一个缓冲生效：
 * 换类型交叉淡变，改扫频模式或时长从当前位置重新扫一轮。电平写进 [AudioOutput.gain]。
 */
class NoiseGenViewModel(context: Context) : ViewModel() {

    private val output = AudioOutput(context)
    private val generator = NoiseGenerator(output.sampleRate)
    private val settings = MutableStateFlow(NoiseSettings())
    private val exportHint = MutableStateFlow(false)
    private var hintJob: Job? = null

    val state: StateFlow<NoiseGenUiState> = combine(
        settings,
        output.state,
        observeOutputRoute(context).onStart { emit(OutputRoute.SPEAKER) },
        exportHint,
    ) { s, out, predicted, hint ->
        NoiseGenUiState(
            settings = s,
            playing = out.active,
            route = (out as? AudioOutputState.Playing)?.route ?: predicted,
            stopReason = (out as? AudioOutputState.Idle)?.lastStop?.takeIf { it != StopReason.REQUESTED },
            exportHint = hint,
        )
    }.stateInScreen(viewModelScope, NoiseGenUiState())

    fun toggle() {
        if (output.state.value.active) {
            stop()
        } else {
            val s = settings.value
            generator.kind = s.kind
            generator.sweep = s.sweep
            output.gain = AudioLevel.dbToGain(s.levelDb.toDouble())
            output.start(generator)
        }
    }

    /** 立即停止（淡出）。离开页面、退到后台时页面调用。 */
    fun stop() = output.stop()

    fun selectKind(kind: NoiseKind) {
        settings.update { it.copy(kind = kind) }
        generator.kind = kind
    }

    fun selectSweepMode(mode: SweepMode) = updateSweep { it.copy(mode = mode) }

    fun stepSweepSeconds(up: Boolean) = updateSweep { it.copy(seconds = NoiseMath.stepSweepSeconds(it.seconds, up)) }

    private fun updateSweep(change: (SweepSettings) -> SweepSettings) {
        val next = change(settings.value.sweep)
        settings.update { it.copy(sweep = next) }
        generator.sweep = next
    }

    fun stepLevel(up: Boolean) {
        val db = AudioLevel.stepDb(settings.value.levelDb, up)
        settings.update { it.copy(levelDb = db) }
        output.gain = AudioLevel.dbToGain(db.toDouble())
    }

    /**
     * 此刻（[nanoTime]，帧时间）扬声器里放到的扫频频率；没在扫频时为 null。
     * 按 `AudioTrack` 的时间戳对齐，和耳朵听到的一致（不是生成器已经写到的位置，那要早一个缓冲）。
     */
    fun sweepHzAt(nanoTime: Long): Double? {
        if (settings.value.kind != NoiseKind.SWEEP) return null
        val plan = generator.plan ?: return null
        val frame = output.presentedFrame(nanoTime) ?: return null
        return plan.frequencyAt(frame)
    }

    /** 导出这一版不做：按钮文字换成「后续版本提供」约两秒。 */
    fun onExport() {
        hintJob?.cancel()
        exportHint.value = true
        hintJob = viewModelScope.launch {
            delay(HINT_MILLIS)
            exportHint.value = false
        }
    }

    override fun onCleared() = output.release()

    private companion object {
        const val HINT_MILLIS = 2_000L
    }
}
