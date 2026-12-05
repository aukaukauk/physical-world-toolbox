package dev.toolbox.feature.taptest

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

/** 一下敲击的记录。[number] 从 1 起，这一页里一直往上数。 */
data class TapRecord(val number: Int, val result: TapResult)

/** 主读数区的状态标签说哪一句。 */
enum class TapStatus { IDLE, LAST, PREPARING, ARMED, CAPTURING }

/** 主读数区下面那段说明说哪一种。 */
enum class TapNote {
    NO_SIGNAL,
    INTERRUPTED,
    OVERLAP,
    CLIPPED,
    FORCE,
    HINT_IDLE,
    HINT_CALIBRATING,
    HINT_ARMED,
    HINT_SET_REFERENCE,
    HINT_COMPARE,
    HINT_CAPTURING,
}

/**
 * 记下的几下、参照、最近一下为什么作废（纯数据，归约在处理线程和主线程上都可能调用，所以放进 MutableStateFlow 里 update）。
 *
 * @property history 最新的在前，最多 [MAX_HISTORY] 条。
 * @property reference 被设为参照的那一下；只在内存里，离开页面就没了。被挤出历史也还留着。
 * @property notice 最近一下为什么作废；开始截取下一下、出了新结果、重新开始监听时清掉。
 */
data class TapSession(
    val history: List<TapRecord> = emptyList(),
    val reference: TapRecord? = null,
    val notice: TapNotice? = null,
    val nextNumber: Int = 1,
) {
    val current: TapRecord? get() = history.firstOrNull()

    /** 收下一帧的快照：有结果就记一条，有作废就记下原因，开始截取新的一下时清掉原因。 */
    fun after(s: TapSnapshot): TapSession {
        val r = s.result
        return when {
            r != null -> copy(
                history = (listOf(TapRecord(nextNumber, r)) + history).take(MAX_HISTORY),
                notice = s.notice,
                nextNumber = nextNumber + 1,
            )
            s.notice != null -> copy(notice = s.notice)
            s.phase == TapPhase.CAPTURING && notice != null -> copy(notice = null)
            else -> this
        }
    }

    /** 重新开始监听：上一轮的作废原因不再相关，清掉；历史和参照留着。 */
    fun restarted(): TapSession = if (notice == null) this else copy(notice = null)

    /** 把当前这一下设为参照；它已经是参照时取消参照。没有当前这一下时不变。 */
    fun toggleReference(): TapSession {
        val c = current ?: return this
        return if (reference?.number == c.number) copy(reference = null) else copy(reference = c)
    }

    companion object {
        const val MAX_HISTORY = 20
    }
}

/**
 * 敲击听诊的界面状态。
 *
 * @property listening 用户点了「开始监听」并且有麦克风权限。
 * @property snapshot 监听中最近一帧的样子；没在监听时为 null。
 * @property failure 监听中麦克风打不开或断了。
 */
data class TapUiState(
    val listening: Boolean = false,
    val available: Boolean = true,
    val thresholdDb: Int = ClapDetector.DEFAULT_THRESHOLD_DB.toInt(),
    val snapshot: TapSnapshot? = null,
    val session: TapSession = TapSession(),
    val failure: MicFailure? = null,
) {
    val phase: TapPhase? get() = snapshot?.phase
    val current: TapRecord? get() = session.current
    val reference: TapRecord? get() = session.reference
    val history: List<TapRecord> get() = session.history

    /** 当前这一下就是参照。 */
    val currentIsReference: Boolean
        get() {
            val c = current ?: return false
            return c.number == reference?.number
        }

    /** 当前这一下和参照比；没有参照、或者当前这一下就是参照时为 null。 */
    val comparison: TapComparison? = compareWithReference(session.current)

    /** 某一下和参照比；没有参照、或者它就是参照时为 null。 */
    fun compareWithReference(record: TapRecord?): TapComparison? {
        val ref = session.reference ?: return null
        if (record == null || record.number == ref.number) return null
        return TapMath.compare(ref.result, record.result)
    }

    val status: TapStatus
        get() = when {
            !listening -> if (current != null) TapStatus.LAST else TapStatus.IDLE
            phase == null || phase == TapPhase.CALIBRATING -> TapStatus.PREPARING
            phase == TapPhase.CAPTURING -> TapStatus.CAPTURING
            else -> TapStatus.ARMED
        }

    val note: TapNote
        get() = when {
            listening && snapshot?.noSignal == true -> TapNote.NO_SIGNAL
            session.notice == TapNotice.INTERRUPTED -> TapNote.INTERRUPTED
            session.notice == TapNotice.OVERLAP -> TapNote.OVERLAP
            current?.result?.clipped == true -> TapNote.CLIPPED
            comparison?.forceWarning == true -> TapNote.FORCE
            !listening -> TapNote.HINT_IDLE
            phase == null || phase == TapPhase.CALIBRATING -> TapNote.HINT_CALIBRATING
            phase == TapPhase.CAPTURING -> TapNote.HINT_CAPTURING
            current == null -> TapNote.HINT_ARMED
            reference == null -> TapNote.HINT_SET_REFERENCE
            else -> TapNote.HINT_COMPARE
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

/**
 * 敲击听诊。点「开始监听」后（并且有麦克风权限）订阅麦克风，用一个新的 [TapEngine] 一直听，直到用户停下或离开页面。
 * 处理在 Default 线程上逐帧做；结果在 conflate 之前就记进 [TapSession]，界面跳过的帧不会丢掉一下。
 * 停下再开始时历史和参照都留着；离开页面（ViewModel 清掉）就没了。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TapTestViewModel(private val microphone: MicrophoneSource?) : ViewModel() {
    private val permitted = MutableStateFlow(false)
    private val running = MutableStateFlow(false)
    private val threshold = MutableStateFlow(ClapDetector.DEFAULT_THRESHOLD_DB.toInt())
    private val session = MutableStateFlow(TapSession())

    /** 处理线程每帧读一次。 */
    @Volatile
    private var thresholdDb = ClapDetector.DEFAULT_THRESHOLD_DB

    fun setPermitted(value: Boolean) {
        permitted.value = value
    }

    fun toggle() {
        if (running.value) {
            stop()
        } else if (microphone != null) {
            session.update { it.restarted() }
            running.value = true
        }
    }

    /** 停止监听（离开页面、退到后台时也调用）。正在截取的那一下作废。 */
    fun stop() {
        running.value = false
    }

    fun retry() {
        microphone?.retry()
    }

    fun toggleReference() {
        session.update { it.toggleReference() }
    }

    fun increaseThreshold() = setThreshold(threshold.value + ClapDetector.THRESHOLD_STEP_DB.toInt())

    fun decreaseThreshold() = setThreshold(threshold.value - ClapDetector.THRESHOLD_STEP_DB.toInt())

    private fun setThreshold(value: Int) {
        val v = value.coerceIn(ClapDetector.MIN_THRESHOLD_DB.toInt(), ClapDetector.MAX_THRESHOLD_DB.toInt())
        thresholdDb = v.toDouble()
        threshold.value = v
    }

    private val snapshots: Flow<TapSnapshot?> = combine(permitted, running) { p, r -> p && r }
        .distinctUntilChanged()
        .flatMapLatest { on ->
            if (!on || microphone == null) {
                flowOf(null)
            } else {
                val engine = TapEngine { thresholdDb }
                microphone.readings
                    .mapNotNull { frame ->
                        engine.process(frame.samples, frame.sampleRateHz, frame.timestampNanos)
                            ?.also { s -> session.update { it.after(s) } }
                    }
                    .onStart<TapSnapshot?> { emit(null) }
            }
        }
        .conflate()
        .flowOn(Dispatchers.Default)

    private val controls = combine(permitted, running, threshold) { p, r, t -> Triple(p, r, t) }

    val state: StateFlow<TapUiState> = combine(
        snapshots,
        controls,
        session,
        microphone?.status ?: flowOf(MicStatus.Idle),
    ) { snapshot, (p, r, t), s, status ->
        val listening = p && r
        val failure = if (listening) (status as? MicStatus.Failed)?.reason else null
        TapUiState(
            listening = listening,
            available = microphone != null,
            thresholdDb = t,
            snapshot = if (listening && failure == null) snapshot else null,
            session = s,
            failure = failure,
        )
    }.stateInScreen(viewModelScope, TapUiState(available = microphone != null))
}
