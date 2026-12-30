package dev.toolbox.feature.actimer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.int
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.source.onBeat
import dev.toolbox.core.stateInScreenWhenChanged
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

/** 历史里的一次计时：第几次、多少秒。 */
data class TimerRecord(val number: Int, val seconds: Double)

/** 同一帧可以确认多组先前等待判定的两声。按发生先后编号，最新的在最前，只截历史，不丢本轮编号。 */
internal fun timerHistory(old: List<TimerRecord>, earlier: List<Double>, last: Double): List<TimerRecord> {
    val limit = AcousticTimerViewModel.MAX_HISTORY
    val first = (old.firstOrNull()?.number ?: 0) + 1
    return buildList(minOf(limit, old.size + earlier.size + 1)) {
        add(TimerRecord(first + earlier.size, last))
        for (i in earlier.indices.reversed()) {
            if (size == limit) break
            add(TimerRecord(first + i, earlier[i]))
        }
        for (i in 0 until minOf(limit - size, old.size)) add(old[i])
    }
}

/**
 * 声学秒表的界面状态。
 *
 * @property listening 正在监听（打开页面时自动开始，用户可以停下），并且有麦克风权限。
 * @property snapshot 监听中最近一帧的结果；没在监听、或者第一帧还没来时为 null。
 * @property history 这次打开页面以来的计时，最新的在前，最多 [AcousticTimerViewModel.MAX_HISTORY] 条。
 * @property notice 最近一次计时为什么作废了；开始新的计时后清掉。
 * @property failure 监听中麦克风打不开或断了。
 */
data class AcousticTimerUiState(
    val listening: Boolean = false,
    val available: Boolean = true,
    val thresholdDb: Int = ClapDetector.DEFAULT_THRESHOLD_DB.toInt(),
    val snapshot: TimerSnapshot? = null,
    val history: List<TimerRecord> = emptyList(),
    val notice: TimerNotice? = null,
    val failure: MicFailure? = null,
) {
    val phase: TimerPhase? get() = snapshot?.phase

    val timing: Boolean get() = listening && phase == TimerPhase.TIMING

    /** 大读数：计时中是走着的时间，否则是最近一次结果；都没有时为 null。 */
    val displaySeconds: Double?
        get() = if (timing) snapshot?.elapsedSeconds else history.firstOrNull()?.seconds

    /** 这一帧里最响的 1 ms 比环境声高多少（dB），电平条用；没在监听或还没听够环境声时为 null。 */
    val levelAboveAmbientDb: Float?
        get() {
            val s = snapshot ?: return null
            val level = s.levelDbfs ?: return null
            val ambient = s.ambientDbfs ?: return null
            return level - ambient
        }

    /**
     * 触发线比环境声高多少（dB）。一般就是阈值；环境非常安静时触发线有一个绝对下限
     * （[ClapDetector.ABSOLUTE_FLOOR_DBFS]），这时会比阈值高。
     */
    val triggerAboveAmbientDb: Float?
        get() {
            val s = snapshot ?: return null
            val trigger = s.triggerDbfs ?: return null
            val ambient = s.ambientDbfs ?: return null
            return trigger - ambient
        }
}

/**
 * 声学秒表。打开页面就开始监听（打开即测，按钮用来停），有麦克风权限时才订阅麦克风；
 * 每次开始用一个新的 [AcousticTimerEngine]。
 * 处理在 [worker] 上逐帧做（计时、历史一帧都不能漏），界面只拿最新的结果（conflate），和上一份一样就不叫醒主线程。
 * 停止、离开页面、退到后台时不再收集，麦克风随之关闭；历史保留到 ViewModel 销毁。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AcousticTimerViewModel(
    private val microphone: MicrophoneSource?,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {
    /** 每 20 ms 一帧的处理和拼界面状态都排在麦克风收帧的那一条上，一帧只叫醒一个线程。 */
    private val worker = microphone?.frameDispatcher ?: Dispatchers.Default

    private val permitted = MutableStateFlow(false)
    private val running = MutableStateFlow(microphone != null)
    private val threshold = MutableStateFlow(
        options.int(
            OptionKey.THRESHOLD,
            default = ClapDetector.DEFAULT_THRESHOLD_DB.toInt(),
            range = ClapDetector.MIN_THRESHOLD_DB.toInt()..ClapDetector.MAX_THRESHOLD_DB.toInt(),
        ),
    )
    private val history = MutableStateFlow<List<TimerRecord>>(emptyList())
    private val notice = MutableStateFlow<TimerNotice?>(null)

    /** 处理线程每帧读一次。 */
    @Volatile
    private var thresholdDb = threshold.value.toDouble()

    /** 页面在权限到位 / 撤销时调用。 */
    fun setPermitted(value: Boolean) {
        permitted.value = value
    }

    /** 开始 / 停止监听。 */
    fun toggle() {
        if (running.value) {
            stop()
        } else if (microphone != null) {
            notice.value = null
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

    /** 清空历史（监听中也可以清；正在走的那次不受影响）。 */
    fun clear() {
        history.value = emptyList()
        notice.value = null
    }

    fun increaseThreshold() = setThreshold(threshold.value + ClapDetector.THRESHOLD_STEP_DB.toInt())

    fun decreaseThreshold() = setThreshold(threshold.value - ClapDetector.THRESHOLD_STEP_DB.toInt())

    private fun setThreshold(value: Int) {
        val v = value.coerceIn(ClapDetector.MIN_THRESHOLD_DB.toInt(), ClapDetector.MAX_THRESHOLD_DB.toInt())
        thresholdDb = v.toDouble()
        threshold.value = v
        options.put(OptionKey.THRESHOLD, v)
    }

    /** 处理线程上调用：完成的计时进历史，作废的原因记下来。 */
    private fun record(s: TimerSnapshot) {
        val done = s.completedSeconds
        if (done != null) {
            history.update { list -> timerHistory(list, s.earlierSeconds, done) }
            notice.value = null
        } else if (s.notice != null) {
            notice.value = s.notice
        } else if (s.phase == TimerPhase.TIMING) {
            notice.value = null
        }
    }

    private val snapshots: Flow<TimerSnapshot?> = combine(permitted, running) { p, r -> p && r }
        .distinctUntilChanged()
        .flatMapLatest { on ->
            if (!on || microphone == null) {
                flowOf(null)
            } else {
                val engine = AcousticTimerEngine { thresholdDb }
                microphone.readings
                    .mapNotNull { frame -> engine.process(frame.samples, frame.sampleRateHz, frame.timestampNanos)?.also(::record) }
                    .onStart<TimerSnapshot?> { emit(null) }
            }
        }
        .conflate()
        .flowOn(worker)

    private val controls = combine(permitted, running, threshold) { p, r, t -> Triple(p, r, t) }

    val state: StateFlow<AcousticTimerUiState> = combine(
        snapshots,
        controls,
        history,
        notice,
        microphone?.status ?: flowOf(MicStatus.Idle),
    ) { snapshot, (p, r, t), h, n, status ->
        val listening = p && r
        val failure = if (listening) (status as? MicStatus.Failed)?.reason else null
        AcousticTimerUiState(
            listening = listening,
            available = microphone != null,
            thresholdDb = t,
            snapshot = if (listening && failure == null) snapshot else null,
            history = h,
            notice = n,
            failure = failure,
        )
    }
        // 和正在升降的电平条同一拍，画进同一帧
        .onBeat()
        .stateInScreenWhenChanged(
            viewModelScope,
            AcousticTimerUiState(available = microphone != null, thresholdDb = threshold.value),
            on = worker,
        )

    companion object {
        const val MAX_HISTORY = 50
    }
}
