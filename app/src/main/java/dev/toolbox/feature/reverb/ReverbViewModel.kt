package dev.toolbox.feature.reverb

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
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart

/**
 * 混响时间的界面状态。
 *
 * @property measuring 用户点了「开始测量」、有麦克风权限，并且这一次还没出结果。
 * @property snapshot 测量中最近一帧的样子；没在测时为 null。
 * @property outcome 最近一次测量的结果（成功或为什么失败）；开始新的一次后保留，直到新结果出来。
 * @property interrupted 这一次测量中麦克风断过，重新听环境噪声了。
 * @property failure 测量中麦克风打不开或断了。
 */
data class ReverbUiState(
    val measuring: Boolean = false,
    val available: Boolean = true,
    val snapshot: ReverbSnapshot? = null,
    val outcome: ReverbOutcome? = null,
    val interrupted: Boolean = false,
    val failure: MicFailure? = null,
) {
    val phase: ReverbPhase? get() = snapshot?.phase

    val result: ReverbResult? get() = (outcome as? ReverbOutcome.Success)?.result
}

/**
 * 混响时间。点「开始测量」后（并且有麦克风权限）订阅麦克风，用一个新的 [ReverbEngine] 等一次冲击声；
 * 出了结果（成功或失败）就自动停下、关掉麦克风。处理在 Default 线程上逐帧做，界面只拿最新的（conflate）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReverbViewModel(private val microphone: MicrophoneSource?) : ViewModel() {
    private val permitted = MutableStateFlow(false)
    private val running = MutableStateFlow(false)
    private val outcome = MutableStateFlow<ReverbOutcome?>(null)
    private val interrupted = MutableStateFlow(false)

    fun setPermitted(value: Boolean) {
        permitted.value = value
    }

    /** 开始 / 停止。停止时这一次作废，上一次的结果还在。 */
    fun toggle() {
        if (running.value) {
            stop()
        } else if (microphone != null) {
            interrupted.value = false
            running.value = true
        }
    }

    fun stop() {
        running.value = false
    }

    fun retry() {
        microphone?.retry()
    }

    /** 处理线程上调用。 */
    private fun onSnapshot(s: ReverbSnapshot) {
        if (s.interrupted) {
            interrupted.value = true
        } else if (s.phase == ReverbPhase.CAPTURING) {
            interrupted.value = false
        }
        if (s.phase == ReverbPhase.DONE) {
            outcome.value = s.outcome
            running.value = false
        }
    }

    private val snapshots: Flow<ReverbSnapshot?> = combine(permitted, running) { p, r -> p && r }
        .distinctUntilChanged()
        .flatMapLatest { on ->
            if (!on || microphone == null) {
                flowOf(null)
            } else {
                val engine = ReverbEngine()
                microphone.readings
                    .mapNotNull { frame -> engine.process(frame.samples, frame.sampleRateHz, frame.timestampNanos)?.also(::onSnapshot) }
                    .onStart<ReverbSnapshot?> { emit(null) }
            }
        }
        .conflate()
        .flowOn(Dispatchers.Default)

    val state: StateFlow<ReverbUiState> = combine(
        snapshots,
        combine(permitted, running) { p, r -> p && r },
        outcome,
        interrupted,
        microphone?.status ?: flowOf(MicStatus.Idle),
    ) { snapshot, measuring, last, broke, status ->
        val failure = if (measuring) (status as? MicStatus.Failed)?.reason else null
        ReverbUiState(
            measuring = measuring,
            available = microphone != null,
            snapshot = if (measuring && failure == null) snapshot?.takeUnless { it.phase == ReverbPhase.DONE } else null,
            outcome = last,
            interrupted = measuring && broke,
            failure = failure,
        )
    }.stateInScreen(viewModelScope, ReverbUiState(available = microphone != null))
}
