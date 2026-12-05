package dev.toolbox.feature.freefall

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.R
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.stateInScreen
import dev.toolbox.ui.haptics.HapticKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlin.math.roundToInt

/** 页面在哪一步。 */
enum class FreeFallStage {
    /** 没在测。 */
    IDLE,

    /** 本次打开第一次点开始：先确认下面有垫子。 */
    CONFIRM,

    /** 在等拿稳、松手、落地。 */
    ARMED,
}

/**
 * 历史里的一次落差。
 *
 * @property number 本次打开页面以来的第几次。
 * @property fallNanos 失重时长。
 * @property intervalNanos 当时相邻读数的平均间隔，用来估误差。
 */
data class FallRecord(val number: Int, val fallNanos: Long, val intervalNanos: Long) {
    val fallSeconds: Double get() = FreeFallMath.nanosToSeconds(fallNanos)
    val heightMeters: Double get() = FreeFallMath.heightMeters(fallSeconds)
    val impactSpeed: Double get() = FreeFallMath.impactSpeed(fallSeconds)
    val errorMeters: Double get() = FreeFallMath.heightError(fallSeconds, FreeFallMath.nanosToSeconds(intervalNanos))
}

/** 最近一次准备的结局。 */
sealed interface FallOutcome {
    data class Measured(val record: FallRecord) : FallOutcome

    data class Discarded(val reason: FallReject) : FallOutcome
}

/**
 * 测量中交给界面的快照：只有检测器的阶段。实测采样率按条抖动（399/400/401），放进来去重就不起作用了，
 * 所以单独存，见 [FreeFallUiState.rateHz]。
 */
data class FallLive(val phase: FallPhase)

/** 一句带参数的界面文字：资源 id 和已经格式化好的参数。 */
data class FallText(@StringRes val res: Int, val args: List<String> = emptyList())

/** 主按钮按下去以后去哪一步：没确认过垫子先去确认，确认过直接开始；测量中按下是取消。 */
internal fun nextStage(stage: FreeFallStage, acknowledged: Boolean): FreeFallStage = when (stage) {
    FreeFallStage.IDLE -> if (acknowledged) FreeFallStage.ARMED else FreeFallStage.CONFIRM
    FreeFallStage.CONFIRM -> FreeFallStage.ARMED
    FreeFallStage.ARMED -> FreeFallStage.IDLE
}

/** 确认面板上的「返回」：回到没在测；别的阶段不动。 */
internal fun backStage(stage: FreeFallStage): FreeFallStage =
    if (stage == FreeFallStage.CONFIRM) FreeFallStage.IDLE else stage

/**
 * 页面上由用户操作和检测事件推动的那部分状态。纯数据，每个操作返回新的一份；ViewModel 只负责 `update`。
 *
 * @property acknowledged 本次打开确认过一次垫子，之后不再问。
 * @property history 最新的在前，最多 [MAX_HISTORY] 条。
 * @property outcome 最近一次准备的结果或作废原因；开始新的一次、清空时清掉。
 * @property outcomeCount 每出一次结局加一，触感据此判断「刚出了结局」。
 */
data class FreeFallSession(
    val stage: FreeFallStage = FreeFallStage.IDLE,
    val acknowledged: Boolean = false,
    val history: List<FallRecord> = emptyList(),
    val outcome: FallOutcome? = null,
    val outcomeCount: Int = 0,
) {
    fun next(): FreeFallSession {
        val to = nextStage(stage, acknowledged)
        return copy(
            stage = to,
            acknowledged = acknowledged || to == FreeFallStage.ARMED,
            outcome = if (to == FreeFallStage.ARMED) null else outcome,
        )
    }

    fun back(): FreeFallSession = copy(stage = backStage(stage))

    /** 离开页面、退到后台：测量中就取消，确认面板留着。 */
    fun cancel(): FreeFallSession = if (stage == FreeFallStage.ARMED) copy(stage = FreeFallStage.IDLE) else this

    /** 清空历史；测量中不清（按钮也禁用了）。 */
    fun clear(): FreeFallSession = if (stage == FreeFallStage.ARMED) this else copy(history = emptyList(), outcome = null)

    /** 检测器报了事件：一次准备只测一次，出结果或作废都回到没在测。已经不在测量中（刚取消）的事件不算。 */
    fun onEvent(event: FallEvent): FreeFallSession {
        if (stage != FreeFallStage.ARMED) return this
        val outcome = when (event) {
            is FallEvent.Landed -> FallOutcome.Measured(
                FallRecord((history.firstOrNull()?.number ?: 0) + 1, event.fallNanos, event.intervalNanos),
            )
            is FallEvent.Rejected -> FallOutcome.Discarded(event.reason)
        }
        val newHistory = if (outcome is FallOutcome.Measured) (listOf(outcome.record) + history).take(MAX_HISTORY) else history
        return copy(stage = FreeFallStage.IDLE, history = newHistory, outcome = outcome, outcomeCount = outcomeCount + 1)
    }

    companion object {
        const val MAX_HISTORY = 50
    }
}

/**
 * 自由落体测高的界面状态。
 *
 * @property available 本机有加速度计。
 * @property live 测量中最近的快照；没在测、或第一条读数还没来时为 null。
 * @property failure 测量中加速度计读不到数。
 * @property rateHz 本次打开以来最近一次实测的采样率，说明卡用；没测过时为 null。
 */
data class FreeFallUiState(
    val available: Boolean = true,
    val stage: FreeFallStage = FreeFallStage.IDLE,
    val history: List<FallRecord> = emptyList(),
    val outcome: FallOutcome? = null,
    val outcomeCount: Int = 0,
    val live: FallLive? = null,
    val failure: Boolean = false,
    val rateHz: Int? = null,
) {
    val armed: Boolean get() = stage == FreeFallStage.ARMED

    /** 最近一次准备测出来的结果；作废、没测过、开始了新的一次时为 null。 */
    val result: FallRecord? get() = (outcome as? FallOutcome.Measured)?.record

    /** 主按钮上的字：没在测时看有没有上一次的结局，确认面板上是「确认并开始」，测量中是取消。 */
    @StringRes
    fun primaryLabel(): Int = when (stage) {
        FreeFallStage.IDLE -> if (outcome != null) R.string.freefall_again else R.string.freefall_start
        FreeFallStage.CONFIRM -> R.string.freefall_start_confirmed
        FreeFallStage.ARMED -> R.string.freefall_cancel
    }

    /** 读数区的状态标签：测量中跟着检测器的阶段走，没在测时看结局。 */
    @StringRes
    fun statusLabel(): Int {
        if (armed) {
            return when (live?.phase) {
                null -> R.string.freefall_status_starting
                FallPhase.SETTLING -> R.string.freefall_status_settling
                FallPhase.READY -> R.string.freefall_status_ready
                FallPhase.FALLING -> R.string.freefall_status_falling
            }
        }
        return when (outcome) {
            is FallOutcome.Measured -> R.string.freefall_status_result
            is FallOutcome.Discarded -> R.string.freefall_status_discarded
            null -> R.string.freefall_status_idle
        }
    }

    /** 读数区下面那句说明：测量中是拿稳或松手的提示，没在测时是结果、作废原因或开始前的说明。 */
    fun panelNote(): FallText {
        if (armed) {
            val phase = live?.phase
            return FallText(
                if (phase == FallPhase.READY || phase == FallPhase.FALLING) R.string.freefall_hint_release else R.string.freefall_hint_settling,
            )
        }
        return when (val o = outcome) {
            is FallOutcome.Measured -> FallText(
                R.string.freefall_hint_result,
                listOf(FreeFallMath.formatThree(o.record.fallSeconds), FreeFallMath.formatTwo(o.record.impactSpeed)),
            )
            is FallOutcome.Discarded -> FallText(
                when (o.reason) {
                    FallReject.THROWN -> R.string.freefall_reject_thrown
                    FallReject.NO_IMPACT -> R.string.freefall_reject_no_impact
                    FallReject.TOO_LONG -> R.string.freefall_reject_too_long
                    FallReject.TIMEOUT -> R.string.freefall_reject_timeout
                },
            )
            null -> FallText(R.string.freefall_hint_idle)
        }
    }

    /** 出结局时的触感：测出来了确认，作废了拒绝。 */
    fun outcomeHaptic(): HapticKind? = when (outcome) {
        is FallOutcome.Measured -> HapticKind.CONFIRM
        is FallOutcome.Discarded -> HapticKind.REJECT
        null -> null
    }
}

/**
 * 自由落体测高。只在「测量中」按最快采样率订阅加速度计，每条读数喂给一个新的 [FreeFallDetector]（Default 线程），
 * 有事件就记进 [FreeFallSession]；界面只拿阶段的快照（去重、conflate），几百赫兹的读数不逐条重组。
 * 结果只留在 ViewModel 里，离开页面即清。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FreeFallViewModel(
    sources: DataSources,
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos,
) : ViewModel() {
    private val source = sources.sensor(DataSourceId.ACCELEROMETER)

    private val session = MutableStateFlow(FreeFallSession())

    /** 「重试」时加一：先注销再重新注册。 */
    private val attempt = MutableStateFlow(0)

    private val rateHz = MutableStateFlow<Int?>(null)

    private val armed: Flow<Boolean> = session.map { it.stage == FreeFallStage.ARMED }.distinctUntilChanged()

    private val live: Flow<FallLive?> = combine(armed, attempt) { a, _ -> a }
        .flatMapLatest { on ->
            val s = source
            if (!on || s == null) {
                flowOf(null)
            } else {
                flow<FallLive?> {
                    emit(null)
                    // 数据流会先补发最近一条，可能是别的页面留下的旧读数
                    val since = clock()
                    val detector = FreeFallDetector()
                    var rate: Int? = null
                    try {
                        s.readings(FASTEST_PERIOD_MICROS).collect { r ->
                            if (r.timestampNanos < since) return@collect
                            detector.add(r.timestampNanos, r.x, r.y, r.z)?.let { event -> session.update { it.onEvent(event) } }
                            r.sampleRateHz?.roundToInt()?.let { rate = it }
                            // 采样率逐条在抖，只在第一次拿到时写一次，其余等这次测量结束再写，免得整页跟着读数重组
                            if (rateHz.value == null) rateHz.value = rate
                            emit(FallLive(detector.phase))
                        }
                    } finally {
                        rate?.let { rateHz.value = it }
                    }
                }
            }
        }
        .distinctUntilChanged()
        .conflate()
        .flowOn(Dispatchers.Default)

    private val status: Flow<SensorStatus> = source?.status ?: flowOf(SensorStatus.Idle)

    val state: StateFlow<FreeFallUiState> = combine(session, live, status, rateHz) { s, l, st, rate ->
        val armedNow = s.stage == FreeFallStage.ARMED
        FreeFallUiState(
            available = source != null,
            stage = s.stage,
            history = s.history,
            outcome = s.outcome,
            outcomeCount = s.outcomeCount,
            live = if (armedNow) l else null,
            failure = armedNow && st is SensorStatus.Unavailable,
            rateHz = rate,
        )
    }.stateInScreen(viewModelScope, FreeFallUiState(available = source != null))

    /** 主按钮。 */
    fun next() {
        if (source == null) return
        session.update { it.next() }
    }

    /** 确认面板上的「返回」。 */
    fun back() = session.update { it.back() }

    /** 测量中取消（离开页面、退到后台时也调用）。 */
    fun cancel() = session.update { it.cancel() }

    fun clear() = session.update { it.clear() }

    fun retry() = attempt.update { it + 1 }

    private companion object {
        /** 0 = SENSOR_DELAY_FASTEST：时间分辨率就是采样间隔，越快越准。 */
        const val FASTEST_PERIOD_MICROS = 0
    }
}
