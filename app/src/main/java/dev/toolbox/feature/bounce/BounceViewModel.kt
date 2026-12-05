package dev.toolbox.feature.bounce

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.actimer.ClapDetector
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
import kotlinx.coroutines.flow.update

/** 主读数区的状态标签说哪一句。 */
enum class BounceStatus { IDLE, LAST, PREPARING, WAITING, TRACKING }

/** 主读数区下面那段说明说哪一种。 */
enum class BounceNote {
    NO_SIGNAL,
    INTERRUPTED,
    SINGLE,
    TRUNCATED,
    LEADING,
    HINT_IDLE,
    HINT_CALIBRATING,
    HINT_WAITING,
    HINT_TRACKING,
}

/**
 * 弹跳球的界面状态。
 *
 * @property listening 用户点了「开始监听」、有麦克风权限，并且这一轮还没数完。
 * @property snapshot 监听中最近一帧的样子；没在监听时为 null。
 * @property result 最近一次的结果，留到下一次开始监听。
 * @property notice 最近一轮为什么作废了；开始数新的一轮、出了结果、重新开始监听时清掉。
 * @property failure 监听中麦克风打不开或断了。
 */
data class BounceUiState(
    val listening: Boolean = false,
    val available: Boolean = true,
    val thresholdDb: Int = ClapDetector.DEFAULT_THRESHOLD_DB.toInt(),
    val snapshot: BounceSnapshot? = null,
    val result: BounceResult? = null,
    val notice: BounceNotice? = null,
    val failure: MicFailure? = null,
) {
    val phase: BouncePhase? get() = snapshot?.phase

    /** 大读数：监听中是够三次落地后的临时值，否则是上次结果；都没有时为 null。 */
    val displayRestitution: Double?
        get() = if (listening) snapshot?.liveRestitution else result?.restitution

    val status: BounceStatus
        get() = when {
            !listening -> if (result != null) BounceStatus.LAST else BounceStatus.IDLE
            phase == null || phase == BouncePhase.CALIBRATING -> BounceStatus.PREPARING
            phase == BouncePhase.TRACKING -> BounceStatus.TRACKING
            else -> BounceStatus.WAITING
        }

    val note: BounceNote
        get() = when {
            listening && snapshot?.noSignal == true -> BounceNote.NO_SIGNAL
            notice == BounceNotice.INTERRUPTED -> BounceNote.INTERRUPTED
            notice == BounceNotice.SINGLE -> BounceNote.SINGLE
            !listening && result?.truncated == true -> BounceNote.TRUNCATED
            !listening && result?.droppedLeading == true -> BounceNote.LEADING
            !listening -> BounceNote.HINT_IDLE
            phase == null || phase == BouncePhase.CALIBRATING -> BounceNote.HINT_CALIBRATING
            phase == BouncePhase.TRACKING -> BounceNote.HINT_TRACKING
            else -> BounceNote.HINT_WAITING
        }

    /** 这一帧里最响的 1 ms 比环境声高多少（dB），电平条用；没在监听或还没听够环境声时为 null。 */
    val levelAboveAmbientDb: Float?
        get() {
            val s = snapshot ?: return null
            val level = s.levelDbfs ?: return null
            val ambient = s.ambientDbfs ?: return null
            return level - ambient
        }

    /** 触发线比环境声高多少（dB）。一般就是阈值；环境非常安静时触发线有绝对下限，这时会比阈值高。 */
    val triggerAboveAmbientDb: Float?
        get() {
            val s = snapshot ?: return null
            val trigger = s.triggerDbfs ?: return null
            val ambient = s.ambientDbfs ?: return null
            return trigger - ambient
        }
}

/** 结果和作废原因随快照怎么变（纯函数，在处理线程上逐帧调用）。 */
data class BounceProgress(val result: BounceResult? = null, val notice: BounceNotice? = null) {
    /** 收下一帧的快照：数完了换成新结果，作废了记下原因，开始数新的一轮时清掉原因。 */
    fun after(s: BounceSnapshot): BounceProgress = when {
        s.phase == BouncePhase.DONE && s.result != null -> BounceProgress(result = s.result, notice = null)
        s.notice != null -> copy(notice = s.notice)
        s.phase == BouncePhase.TRACKING -> copy(notice = null)
        else -> this
    }

    companion object {
        /** 这一轮数完了，监听要停下。 */
        fun done(s: BounceSnapshot): Boolean = s.phase == BouncePhase.DONE
    }
}

/**
 * 弹跳球。点「开始监听」后（并且有麦克风权限）订阅麦克风，用一个新的 [BounceEngine] 数一轮；数完就自动停下、关掉麦克风
 * （接着监听的话，去捡球的那一声就会开始新的一轮，把刚出的结果顶掉）。处理在 Default 线程上逐帧做，界面只拿最新的（conflate）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BounceViewModel(private val microphone: MicrophoneSource?) : ViewModel() {
    private val permitted = MutableStateFlow(false)
    private val running = MutableStateFlow(false)
    private val threshold = MutableStateFlow(ClapDetector.DEFAULT_THRESHOLD_DB.toInt())
    private val progress = MutableStateFlow(BounceProgress())

    /** 处理线程每帧读一次。 */
    @Volatile
    private var thresholdDb = ClapDetector.DEFAULT_THRESHOLD_DB

    fun setPermitted(value: Boolean) {
        permitted.value = value
    }

    /** 开始 / 停止。开始时清掉上次的结果；停止时这一轮作废。 */
    fun toggle() {
        if (running.value) {
            stop()
        } else if (microphone != null) {
            progress.value = BounceProgress()
            running.value = true
        }
    }

    /** 停止监听（离开页面、退到后台时也调用）。 */
    fun stop() {
        running.value = false
    }

    fun retry() {
        microphone?.retry()
    }

    fun increaseThreshold() = setThreshold(threshold.value + ClapDetector.THRESHOLD_STEP_DB.toInt())

    fun decreaseThreshold() = setThreshold(threshold.value - ClapDetector.THRESHOLD_STEP_DB.toInt())

    private fun setThreshold(value: Int) {
        val v = value.coerceIn(ClapDetector.MIN_THRESHOLD_DB.toInt(), ClapDetector.MAX_THRESHOLD_DB.toInt())
        thresholdDb = v.toDouble()
        threshold.value = v
    }

    /** 处理线程上调用。 */
    private fun onSnapshot(s: BounceSnapshot) {
        progress.update { it.after(s) }
        if (BounceProgress.done(s)) running.value = false
    }

    private val snapshots: Flow<BounceSnapshot?> = combine(permitted, running) { p, r -> p && r }
        .distinctUntilChanged()
        .flatMapLatest { on ->
            if (!on || microphone == null) {
                flowOf(null)
            } else {
                val engine = BounceEngine { thresholdDb }
                microphone.readings
                    .mapNotNull { frame -> engine.process(frame.samples, frame.sampleRateHz, frame.timestampNanos)?.also(::onSnapshot) }
                    .onStart<BounceSnapshot?> { emit(null) }
            }
        }
        .conflate()
        .flowOn(Dispatchers.Default)

    private val controls = combine(permitted, running, threshold) { p, r, t -> Triple(p, r, t) }

    val state: StateFlow<BounceUiState> = combine(
        snapshots,
        controls,
        progress,
        microphone?.status ?: flowOf(MicStatus.Idle),
    ) { snapshot, (p, r, t), pr, status ->
        val listening = p && r
        val failure = if (listening) (status as? MicStatus.Failed)?.reason else null
        BounceUiState(
            listening = listening,
            available = microphone != null,
            thresholdDb = t,
            snapshot = if (listening && failure == null) snapshot?.takeUnless { it.phase == BouncePhase.DONE } else null,
            result = pr.result,
            notice = pr.notice,
            failure = failure,
        )
    }.stateInScreen(viewModelScope, BounceUiState(available = microphone != null))
}
