package dev.toolbox.feature.pitch

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart

/**
 * 音调侦测的界面状态（纯数据）。
 *
 * @property referenceIndex 参考音高在 [PitchMath.REFERENCE_OPTIONS_HZ] 里的下标。
 * @property reading 当前（或锁定的）读数；没有时为 null。
 * @property status 没有读数时该说什么。
 * @property failure 麦克风打不开或中途断了：页面说明原因并给「重试」。
 * @property locked 读数锁定了：麦克风已经关掉，显示的是锁定那一刻的读数。
 */
data class PitchUiState(
    val referenceIndex: Int = 0,
    val reading: PitchReading? = null,
    val status: PitchStatus = PitchStatus.WAITING,
    val failure: MicFailure? = null,
    val locked: Boolean = false,
) {
    val referenceHz: Int get() = PitchMath.REFERENCE_OPTIONS_HZ[referenceIndex]
}

/**
 * 音调侦测。拿到麦克风权限后（页面调用 [setActive]）才订阅麦克风；每来一帧（20 ms）估计一次基频
 * （[PitchAnalyzer]），再经过 [PitchTracker] 平滑、防跳。分析在 Default 线程上做。
 *
 * 锁定读数时不再订阅麦克风（麦克风随之关闭），继续时重新打开，分析从头开始。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PitchViewModel(private val microphone: MicrophoneSource?) : ViewModel() {
    private val active = MutableStateFlow(false)
    private val referenceIndex = MutableStateFlow(0)

    /** 锁定的读数；为 null 表示没锁定。 */
    private val lockedReading = MutableStateFlow<PitchReading?>(null)

    /** 权限到位后由页面置 true，此时才订阅麦克风。 */
    fun setActive(value: Boolean) {
        active.value = value
    }

    /** 麦克风打不开或断了之后，用户点「重试」。 */
    fun retry() {
        microphone?.retry()
    }

    /** 选参考音高（A4 = 440 / 442 Hz）。 */
    fun selectReference(index: Int) {
        if (index in PitchMath.REFERENCE_OPTIONS_HZ.indices) referenceIndex.value = index
    }

    /** 锁定 / 继续。没有读数时不能锁定。 */
    fun toggleLock() {
        if (lockedReading.value != null) {
            lockedReading.value = null
        } else {
            state.value.reading?.let { lockedReading.value = it }
        }
    }

    private val listening = combine(active, lockedReading) { on, locked -> on && locked == null }.distinctUntilChanged()

    /** 每帧一个输出；每次（重新）开始先发一个 null，免得接着显示上一次的读数。 */
    private val outputs: Flow<PitchOutput?> = listening
        .flatMapLatest { on -> if (on && microphone != null) analysis(microphone) else emptyFlow() }
        // 分析要吃到每一帧（中值、平滑按帧算），界面只要最新的一个
        .conflate()
        .flowOn(Dispatchers.Default)

    /** 一次订阅：新的分析器和跟踪器，参考音高每帧从 [referenceIndex] 读。 */
    private fun analysis(mic: MicrophoneSource): Flow<PitchOutput?> = flow {
        emit(null)
        val analyzer = PitchAnalyzer()
        val tracker = PitchTracker()
        mic.readings.collect { frame ->
            tracker.referenceHz = PitchMath.REFERENCE_OPTIONS_HZ[referenceIndex.value].toDouble()
            val result = analyzer.process(frame.samples, frame.sampleRateHz, frame.audioSource, frame.timestampNanos)
            if (result != null) emit(tracker.update(result))
        }
    }

    private val reducer = PitchStateReducer()

    val state: StateFlow<PitchUiState> = combine(
        outputs.onStart { emit(null) },
        microphone?.status ?: flowOf(MicStatus.Idle),
        referenceIndex,
        lockedReading,
    ) { output, status, ref, locked -> reducer.reduce(output, status, ref, locked) }
        .stateInScreen(viewModelScope, PitchUiState())
}

/**
 * 「最近一次输出 + 麦克风状态 + 参考音高 + 锁定」合成界面状态。有状态（记着出错时的那次输出），单元测试覆盖。
 *
 * - 锁定：显示锁定的读数（换了参考音高就按新参考重新取音名），不看麦克风状态。
 * - 麦克风出错：只给原因，不给读数。恢复后出错前那次输出不再显示，等新的。
 */
internal class PitchStateReducer {
    private var staleOutput: PitchOutput? = null

    fun reduce(output: PitchOutput?, status: MicStatus, referenceIndex: Int, locked: PitchReading?): PitchUiState {
        val referenceHz = PitchMath.REFERENCE_OPTIONS_HZ[referenceIndex].toDouble()
        if (locked != null) {
            return PitchUiState(
                referenceIndex = referenceIndex,
                reading = locked.withReference(referenceHz),
                status = PitchStatus.PITCHED,
                locked = true,
            )
        }
        val failure = (status as? MicStatus.Failed)?.reason
        if (failure != null) {
            staleOutput = output
            return PitchUiState(referenceIndex = referenceIndex, failure = failure)
        }
        val fresh = output?.takeUnless { it === staleOutput }
        return PitchUiState(
            referenceIndex = referenceIndex,
            reading = fresh?.reading,
            status = fresh?.status ?: PitchStatus.WAITING,
        )
    }
}
