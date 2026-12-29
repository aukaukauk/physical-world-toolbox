package dev.toolbox.feature.hearing

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.AudioOutput
import dev.toolbox.core.audio.AudioOutputConfig
import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.active
import dev.toolbox.core.audio.observeOutputRoute
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.core.stateInScreen
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** 测试走到哪一步。 */
enum class HearingPhase { IDLE, TESTING, DONE }

/** 左右耳分开测，还是双耳同时测。 */
enum class HearingPlan { SEPARATE, BOTH }

/** 测试为什么中途停了。 */
sealed interface HearingInterruption {
    /** 声音被系统停了（拔耳机、来电、被抢焦点、打不开）。 */
    data class Output(val reason: StopReason) : HearingInterruption

    /** 测试中声音改从别的设备出来了：前后不是同一副耳机，结果没法比。 */
    data object RouteChanged : HearingInterruption
}

/**
 * 一次听力测试的进度（纯数据，状态转换都是纯函数，单元测试覆盖）。
 *
 * @property plan 这次测试按哪种方式测（开始时定下，测试中不变）。
 * @property ear 正在测哪只耳朵；不在测时为 null。
 * @property search 正在测（或最后测完）的那只耳朵的一问一答。
 * @property testRoute 这次测试开始时声音从哪里出来；还没出声时为 null。
 * @property interruption 上一次为什么中途停了；为 null 不提示。
 */
data class HearingSession(
    val phase: HearingPhase = HearingPhase.IDLE,
    val plan: HearingPlan = HearingPlan.BOTH,
    val ear: Ear? = null,
    val search: HearingSearch? = null,
    val left: HearingOutcome? = null,
    val right: HearingOutcome? = null,
    val both: HearingOutcome? = null,
    val testRoute: OutputRoute? = null,
    val interruption: HearingInterruption? = null,
) {
    val testing: Boolean get() = phase == HearingPhase.TESTING

    /** 现在要放的频率；不在测时为 null。 */
    val probeHz: Int? get() = if (testing) search?.probeHz else null

    /**
     * 开始测试：分开测先测左耳。[route] 是这时已经在出声的设备（试听中直接开始时），没在出声为 null。
     * 已经知道声音不从耳机这类外接设备出来时，分不了左右耳，按双耳同时测。
     */
    fun start(plan: HearingPlan, route: OutputRoute?): HearingSession {
        val actual = if (route != null && !route.external) HearingPlan.BOTH else plan
        return HearingSession(
            phase = HearingPhase.TESTING,
            plan = actual,
            ear = if (actual == HearingPlan.SEPARATE) Ear.LEFT else Ear.BOTH,
            search = HearingSearch(),
            testRoute = route,
        )
    }

    /** 回答这一问。这只耳朵测完时记下结果：分开测的左耳测完接着从 8 kHz 测右耳，否则整个测试完成。 */
    fun answer(heard: Boolean): HearingSession {
        val current = search ?: return this
        if (!testing) return this
        val next = current.answer(heard)
        val outcome = next.outcome ?: return copy(search = next)
        return when (ear) {
            Ear.LEFT -> copy(left = outcome, ear = Ear.RIGHT, search = HearingSearch())
            Ear.RIGHT -> copy(right = outcome, ear = null, search = next, phase = HearingPhase.DONE)
            Ear.BOTH, null -> copy(both = outcome, ear = null, search = next, phase = HearingPhase.DONE)
        }
    }

    /** 用户点了「结束」、页面退到后台：回到准备，已有的结果清掉，不说原因。 */
    fun aborted(): HearingSession = if (testing) HearingSession(plan = plan) else this

    /** 中途被打断：回到准备，已有的结果清掉，说明原因。 */
    fun interrupted(reason: HearingInterruption): HearingSession = HearingSession(plan = plan, interruption = reason)

    /** 收起上一次的停止原因（开始试听时）。 */
    fun clearNote(): HearingSession = copy(interruption = null)

    companion object {
        /**
         * 答完一问之后多久不收下一个回答（也不收「重新测试」），毫秒。生成器换音要先收掉包络、静一段、再升上来，
         * 这段时间里下一问的音还没放出来；连点、误触的第二下会替没听过的频率作答，或者把右耳第一问答掉。
         */
        val ANSWER_GUARD_MS: Long =
            ((PulseEnvelope.RAMP_SECONDS + HearingToneGenerator.GAP_SECONDS + PulseEnvelope.RAMP_SECONDS) * 1000).roundToLong()

        /** [lastActionMs] 是上一次作答（或开始测试）的时刻，没有为 null；[nowMs] 和它同一个时钟。 */
        fun tooSoon(lastActionMs: Long?, nowMs: Long): Boolean =
            lastActionMs != null && nowMs - lastActionMs < ANSWER_GUARD_MS
    }

    /**
     * 声音输出的状态变了。测试中：第一次出声时记下设备，之后设备一变就中止；被系统停了也中止。
     * 开始时没在出声，测法是按猜出来的设备定的：第一次出声发现其实是扬声器、听筒时，「左右分开」改成双耳同时、
     * 从头问（页面要把正在放的音换成双耳）。不中止：停下以后又按猜的设备选测法，再开始还是一样。
     * 不在测时只记下系统停掉试听的原因。返回新的进度和「要不要把声音停掉」。
     * 页面自己停（[StopReason.REQUESTED]）不算打断。
     */
    fun onOutput(state: AudioOutputState): Pair<HearingSession, Boolean> {
        val stoppedBy = (state as? AudioOutputState.Idle)?.lastStop?.takeIf { it != StopReason.REQUESTED }
        if (!testing) {
            return (if (stoppedBy != null) copy(interruption = HearingInterruption.Output(stoppedBy)) else this) to false
        }
        return when (state) {
            is AudioOutputState.Playing -> when (testRoute) {
                null -> if (plan == HearingPlan.SEPARATE && !state.route.external) {
                    start(plan, state.route) to false
                } else {
                    copy(testRoute = state.route) to false
                }
                state.route -> this to false
                else -> interrupted(HearingInterruption.RouteChanged) to true
            }
            is AudioOutputState.Idle ->
                (if (stoppedBy != null) interrupted(HearingInterruption.Output(stoppedBy)) else this) to false
            AudioOutputState.Starting -> this to false
        }
    }
}

/** 主读数区下面那一行说什么。 */
sealed interface HearingLine {
    /** 准备：戴好耳机，先试听。 */
    data object Ready : HearingLine

    /** 测试中：听得见吗？ */
    data object Asking : HearingLine

    /** 一个结果都没有超过 8 kHz。 */
    data object BelowFloor : HearingLine

    /** 分开测的两只耳朵。 */
    data class Ears(val left: HearingOutcome, val right: HearingOutcome) : HearingLine

    /** 双耳同时。 */
    data class Both(val outcome: HearingOutcome) : HearingLine
}

/** 主按钮。 */
enum class HearingPrimary { START, HEARD, RETRY }

/** 次按钮。 */
enum class HearingSecondary { PREVIEW, STOP_PREVIEW, NOT_HEARD }

/**
 * 听力上限的界面状态（纯数据）。
 *
 * @property plan 用户选的测法；声音不从耳机出来时实际按双耳同时测（[shownPlan]）。
 * @property levelDb 电平（相对满幅），[MIN_LEVEL_DB]..[MAX_LEVEL_DB]。
 * @property route 声音从哪里出来：在放时是实际的路由，没在放时是系统给媒体声音选的设备。
 * @property routeKnown [route] 是问过系统的。刚打开页面、系统还没答时为 false：输出那一格先空着，不先写「扬声器」再改口。
 * @property outputActive 正在出声（试听或测试）。
 * @property supported 本机有声音输出。
 */
data class HearingUiState(
    val session: HearingSession = HearingSession(),
    val plan: HearingPlan = HearingPlan.SEPARATE,
    val levelDb: Int = DEFAULT_LEVEL_DB,
    val route: OutputRoute = OutputRoute.SPEAKER,
    val outputActive: Boolean = false,
    val supported: Boolean = true,
    val routeKnown: Boolean = true,
) {
    /** 页面上写的输出设备；还不知道时为 null。 */
    val shownRoute: OutputRoute? get() = route.takeIf { routeKnown }

    val phase: HearingPhase get() = session.phase
    val testing: Boolean get() = session.testing
    val playing: Boolean get() = outputActive
    val previewing: Boolean get() = outputActive && !testing

    /** 左右分开只在声音从耳机、蓝牙这类外接设备出来时可选：扬声器分不了左右耳。 */
    val canSeparate: Boolean get() = route.external

    /** 选项卡上显示选中的测法：测试中是这次测试的，否则是开始时会用的（完成后也是下一次的）。 */
    val shownPlan: HearingPlan
        get() = when {
            testing -> session.plan
            canSeparate -> plan
            else -> HearingPlan.BOTH
        }

    /**
     * 读数卡按哪种测法分格：完成时是这次结果实际用的测法，不跟着选项、路由变（选项那时已经是下一次的了）；
     * 其余时候和 [shownPlan] 一样。
     */
    val resultPlan: HearingPlan
        get() = if (phase == HearingPhase.DONE) session.plan else shownPlan

    /** 「测试方法」里不能点的项：测试中都不能点；不能分左右时「左右分开」不能点。 */
    val disabledPlans: Set<Int>
        get() = when {
            testing -> HearingPlan.entries.map { it.ordinal }.toSet()
            !canSeparate -> setOf(HearingPlan.SEPARATE.ordinal)
            else -> emptySet()
        }

    /** 测试中不能调音量（前后几问的电平要一样）。 */
    val canLevelDown: Boolean get() = !testing && levelDb > MIN_LEVEL_DB
    val canLevelUp: Boolean get() = !testing && levelDb < MAX_LEVEL_DB

    val primary: HearingPrimary
        get() = when (phase) {
            HearingPhase.IDLE -> HearingPrimary.START
            HearingPhase.TESTING -> HearingPrimary.HEARD
            HearingPhase.DONE -> HearingPrimary.RETRY
        }

    /** 完成时没有次按钮。 */
    val secondary: HearingSecondary?
        get() = when (phase) {
            HearingPhase.IDLE -> if (previewing) HearingSecondary.STOP_PREVIEW else HearingSecondary.PREVIEW
            HearingPhase.TESTING -> HearingSecondary.NOT_HEARD
            HearingPhase.DONE -> null
        }

    /** 主读数：测试中是正在放的频率，完成时是最好的那个结果；没有时为 null（「—」）。 */
    val heroValue: String?
        get() = when (phase) {
            HearingPhase.TESTING -> session.probeHz?.let(HearingFormat::khz)
            HearingPhase.DONE -> HearingFormat.outcome(best)
            HearingPhase.IDLE -> null
        }

    /** 两耳里较高的那个结果（双耳同时时就是它）；都在 8 kHz 以下为 null。 */
    val best: HearingOutcome.Limit?
        get() = listOfNotNull(session.left, session.right, session.both)
            .filterIsInstance<HearingOutcome.Limit>()
            .maxByOrNull { it.lowHz }

    val line: HearingLine
        get() {
            val s = session
            return when (phase) {
                HearingPhase.IDLE -> HearingLine.Ready
                HearingPhase.TESTING -> HearingLine.Asking
                HearingPhase.DONE -> when {
                    best == null -> HearingLine.BelowFloor
                    s.left != null && s.right != null -> HearingLine.Ears(s.left, s.right)
                    s.both != null -> HearingLine.Both(s.both)
                    else -> HearingLine.BelowFloor
                }
            }
        }

    /**
     * 两耳差 [SPREAD_WARN_HZ] 以上：提醒去做正规检查。一耳 8 kHz 都没听到时只知道它低于 [HearingSearch.FLOOR_HZ]，
     * 另一耳到 FLOOR_HZ + SPREAD_WARN_HZ 才能确定差够了；两耳都没听到不提醒（说明行已经让先查音量和耳机）。
     */
    val spreadWarning: Boolean
        get() {
            if (phase != HearingPhase.DONE) return false
            val l = session.left ?: return false
            val r = session.right ?: return false
            return when {
                l is HearingOutcome.Limit && r is HearingOutcome.Limit -> abs(l.lowHz - r.lowHz) >= SPREAD_WARN_HZ
                l is HearingOutcome.Limit -> l.lowHz >= HearingSearch.FLOOR_HZ + SPREAD_WARN_HZ
                r is HearingOutcome.Limit -> r.lowHz >= HearingSearch.FLOOR_HZ + SPREAD_WARN_HZ
                else -> false
            }
        }

    /** 有结果到了测试上限：提醒听到的可能是失真带出来的杂音。 */
    val ceilingNote: Boolean
        get() = phase == HearingPhase.DONE &&
            listOfNotNull(session.left, session.right, session.both)
                .any { it is HearingOutcome.Limit && it.reachedCeiling }

    companion object {
        const val MIN_LEVEL_DB = AudioLevel.MIN_DB
        const val MAX_LEVEL_DB = -12
        const val DEFAULT_LEVEL_DB = -24
        const val SPREAD_WARN_HZ = 2_000

        /** 步进一格，上限压在 [MAX_LEVEL_DB]：高频纯音不觉得响也可能伤耳朵。 */
        fun stepLevel(db: Int, up: Boolean): Int = AudioLevel.stepDb(db, up).coerceIn(MIN_LEVEL_DB, MAX_LEVEL_DB)
    }
}

/**
 * 听力上限。一个立体声的 [AudioOutput]，放 [HearingToneGenerator] 的断续纯音；一问一答的进度在 [HearingSession] 里。
 *
 * - 试听和测试用同一路输出：试听中点「开始测试」不重开声音，只把生成器换到 8 kHz（中间静一小段）。
 * - 每答一问只改生成器的频率、耳朵，声音不停；测完一只耳朵接着测另一只，全部测完才停。
 * - 测试中声音被系统停了、或者换了输出设备：中止，回到准备，说明原因（[HearingSession.onOutput]）。
 * - 离开页面、退到后台由页面调用 [abort]（`AudioPageEffects`）。
 *
 * @param hasSpeaker 本机有声音输出；没有时页面只显示「本机不支持」。
 */
class HearingViewModel(
    context: Context,
    private val hasSpeaker: Boolean,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private val output = AudioOutput(context, AudioOutputConfig(channels = 2))
    private val session = MutableStateFlow(HearingSession())
    private val plan = MutableStateFlow(options.choice(OptionKey.MODE, HearingPlan.SEPARATE))
    private val levelDb = MutableStateFlow(HearingUiState.DEFAULT_LEVEL_DB)

    /** 这一次播放的生成器；只在主线程上读写。 */
    private var generator: HearingToneGenerator? = null

    /** 上一次作答或开始测试的时刻（[SystemClock.elapsedRealtime]），用来挡连点；只在主线程上读写。 */
    private var lastActionMs: Long? = null

    val state: StateFlow<HearingUiState> = combine(
        session,
        plan,
        levelDb,
        output.state,
        observeOutputRoute(context),
    ) { s, p, db, out, predicted ->
        HearingUiState(
            session = s,
            plan = p,
            levelDb = db,
            route = (out as? AudioOutputState.Playing)?.route ?: predicted,
            outputActive = out.active,
            supported = hasSpeaker,
        )
    }.stateInScreen(viewModelScope, HearingUiState(plan = plan.value, supported = hasSpeaker, routeKnown = false))

    init {
        // 输出状态不管页面订没订阅都要盯：测试中被打断、换了设备都得马上停
        viewModelScope.launch {
            output.state.collect { out ->
                val before = session.value
                val (next, stop) = before.onOutput(out)
                session.value = next
                val hz = next.probeHz
                val ear = next.ear
                when {
                    stop -> output.stop()
                    // 刚发现是扬声器、改成了双耳同时：正在放的左耳音换成双耳
                    next.testing && hz != null && ear != null && (hz != before.probeHz || ear != before.ear) -> play(hz, ear)
                }
            }
        }
    }

    /** 开始测试（完成后「重新测试」也走这里）。声音不从耳机出来时按双耳同时测。 */
    fun start() {
        if (!hasSpeaker || session.value.testing) return
        val now = SystemClock.elapsedRealtime()
        // 最后一问连点的第二下落在「重新测试」上，不能把刚出的结果清掉
        if (HearingSession.tooSoon(lastActionMs, now)) return
        lastActionMs = now
        val ui = state.value
        val out = output.state.value
        val next = session.value.start(ui.shownPlan, (out as? AudioOutputState.Playing)?.route)
        session.value = next
        play(next.probeHz ?: return, next.ear ?: Ear.BOTH)
    }

    /** 回答一问：还没测完就换到下一个频率（或下一只耳朵），测完就停。 */
    fun answer(heard: Boolean) {
        if (!session.value.testing) return
        val now = SystemClock.elapsedRealtime()
        if (HearingSession.tooSoon(lastActionMs, now)) return
        lastActionMs = now
        val next = session.value.answer(heard)
        session.value = next
        val hz = next.probeHz
        val ear = next.ear
        if (next.testing && hz != null && ear != null) play(hz, ear) else output.stop()
    }

    /** 试听 1 kHz（双耳）/ 停止试听。 */
    fun togglePreview() {
        if (!hasSpeaker || session.value.testing) return
        if (output.state.value.active) {
            output.stop()
        } else {
            session.value = session.value.clearNote()
            play(HearingToneGenerator.PREVIEW_HZ.toInt(), Ear.BOTH)
        }
    }

    /** 「结束」、离开页面、退到后台：停声；测试中的进度清掉。 */
    fun abort() {
        session.value = session.value.aborted()
        output.stop()
    }

    fun selectPlan(next: HearingPlan) {
        if (session.value.testing) return
        plan.value = next
        options.put(OptionKey.MODE, next)
    }

    fun stepLevel(up: Boolean) = enterLevel(HearingUiState.stepLevel(levelDb.value, up))

    /** 直接输入的电平，夹到本页的范围里。测试中不能改。 */
    fun enterLevel(level: Int) {
        if (session.value.testing) return
        val db = level.coerceIn(HearingUiState.MIN_LEVEL_DB, HearingUiState.MAX_LEVEL_DB)
        levelDb.value = db
        output.gain = AudioLevel.dbToGain(db.toDouble())
    }

    /** 正在出声时只改生成器（下一个缓冲生效）；没在出声时用一个新的生成器开始。 */
    private fun play(hz: Int, ear: Ear) {
        val current = generator
        if (current != null && output.state.value.active) {
            current.ear = ear
            current.frequency = hz.toDouble()
            return
        }
        val fresh = HearingToneGenerator(output.sampleRate, hz.toDouble(), ear)
        generator = fresh
        output.gain = AudioLevel.dbToGain(levelDb.value.toDouble())
        output.start(fresh)
    }

    override fun onCleared() = output.release()
}
