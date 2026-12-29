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
import kotlin.random.Random
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
 * @property search 正在测（或最后测完）的那只耳朵答的题。
 * @property leftSearch 分开测时左耳答的题，测完左耳才有。
 * @property testRoute 这次测试开始时声音从哪里出来；还没出声时为 null。
 * @property interruption 上一次为什么中途停了；为 null 不提示。
 */
data class HearingSession(
    val phase: HearingPhase = HearingPhase.IDLE,
    val plan: HearingPlan = HearingPlan.BOTH,
    val ear: Ear? = null,
    val search: HearingSearch? = null,
    val leftSearch: HearingSearch? = null,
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

    /** 回答这一题。这只耳朵测完时记下结果：分开测的左耳测完接着从 8 kHz 测右耳，否则整个测试完成。 */
    fun answer(reply: HearingReply): HearingSession {
        val current = search ?: return this
        if (!testing) return this
        val next = current.answer(reply)
        val outcome = next.outcome ?: return copy(search = next)
        return when (ear) {
            Ear.LEFT -> copy(left = outcome, leftSearch = next, ear = Ear.RIGHT, search = HearingSearch())
            Ear.RIGHT -> copy(right = outcome, ear = null, search = next, phase = HearingPhase.DONE)
            Ear.BOTH, null -> copy(both = outcome, ear = null, search = next, phase = HearingPhase.DONE)
        }
    }

    /** 离开页面、退到后台：回到准备，已有的结果清掉，不说原因。 */
    fun aborted(): HearingSession = if (testing) HearingSession(plan = plan) else this

    /** 中途被打断：回到准备，已有的结果清掉，说明原因。 */
    fun interrupted(reason: HearingInterruption): HearingSession = HearingSession(plan = plan, interruption = reason)

    /** 收起上一次的停止原因（开始试听时）。 */
    fun clearNote(): HearingSession = copy(interruption = null)

    companion object {
        /**
         * 答完一题之后多久不收「重新测试」，毫秒：最后一题连点的第二下正好落在它上面，不能把刚出的结果清掉。
         * 题与题之间不靠它，下一题的第一段出声之前一律不收回答。
         */
        const val ANSWER_GUARD_MS = 500L

        /** [lastActionMs] 是上一次作答的时刻，没有为 null；[nowMs] 和它同一个时钟。 */
        fun tooSoon(lastActionMs: Long?, nowMs: Long): Boolean =
            lastActionMs != null && nowMs - lastActionMs < ANSWER_GUARD_MS
    }

    /**
     * 声音输出的状态变了。测试中：第一次出声时记下设备，之后设备一变就中止；被系统停了也中止。
     * 开始时没在出声，测法是按猜出来的设备定的：第一次出声发现其实是扬声器、听筒时，「左右分开」改成双耳同时、
     * 从头出题（页面要把正在放的音换成双耳）。不中止：停下以后又按猜的设备选测法，再开始还是一样。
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

/** 左边的按钮：开始、选第一段（旁边还有第二段）、重新测试。 */
enum class HearingPrimary { START, FIRST, RETRY }

/** 最右边的白色按钮：试听，测试中是「不知道」。 */
enum class HearingSecondary { PREVIEW, STOP_PREVIEW, UNSURE }

/**
 * 听力上限的界面状态（纯数据）。
 *
 * @property plan 用户选的测法；声音不从耳机出来时实际按双耳同时测（[shownPlan]）。
 * @property levelDb 电平（相对满幅），[MIN_LEVEL_DB]..[MAX_LEVEL_DB]。
 * @property route 声音从哪里出来：在放时是实际的路由，没在放时是系统给媒体声音选的设备。
 * @property outputActive 正在出声（试听或测试）。
 * @property supported 本机有声音输出。
 * @property segment 正在放这一题的第几段（0、1），没在放为 null。两段都会依次亮，和声音在哪段无关。
 */
data class HearingUiState(
    val session: HearingSession = HearingSession(),
    val plan: HearingPlan = HearingPlan.SEPARATE,
    val levelDb: Int = DEFAULT_LEVEL_DB,
    val route: OutputRoute = OutputRoute.SPEAKER,
    val outputActive: Boolean = false,
    val supported: Boolean = true,
    val segment: Int? = null,
) {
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

    val primary: HearingPrimary
        get() = when (phase) {
            HearingPhase.IDLE -> HearingPrimary.START
            HearingPhase.TESTING -> HearingPrimary.FIRST
            HearingPhase.DONE -> HearingPrimary.RETRY
        }

    /** 完成时没有次按钮。 */
    val secondary: HearingSecondary?
        get() = when (phase) {
            HearingPhase.IDLE -> if (previewing) HearingSecondary.STOP_PREVIEW else HearingSecondary.PREVIEW
            HearingPhase.TESTING -> HearingSecondary.UNSURE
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
            .maxByOrNull { it.hz }

    /** 主读数和图说的是哪只耳朵：测试中是正在测的，完成时是结果较高的那只（一样高算左耳）；还没测、双耳同时时为 null。 */
    val shownEar: Ear?
        get() = when (phase) {
            HearingPhase.IDLE -> null
            HearingPhase.TESTING -> session.ear
            HearingPhase.DONE -> if (session.plan == HearingPlan.BOTH) null else if (best == session.left) Ear.LEFT else Ear.RIGHT
        }.takeIf { it != Ear.BOTH }

    /** 图里画的那些题，和 [shownEar] 是同一只耳朵。 */
    val shownSearch: HearingSearch?
        get() = when {
            phase == HearingPhase.IDLE -> null
            phase == HearingPhase.DONE && shownEar == Ear.LEFT -> session.leftSearch
            else -> session.search
        }

    /** 测完了，但没有一个结果到 8 kHz。 */
    val belowFloor: Boolean get() = phase == HearingPhase.DONE && best == null

    /**
     * 两耳差 [SPREAD_WARN_HZ] 以上：提醒去做正规检查。一耳 8 kHz 都没听到时只知道它低于 [HearingSearch.FLOOR_HZ]，
     * 另一耳到 FLOOR_HZ + SPREAD_WARN_HZ 才能确定差够了；两耳都没听到不提醒（[belowFloor] 那句已经让先查音量和耳机）。
     */
    val spreadWarning: Boolean
        get() {
            if (phase != HearingPhase.DONE) return false
            val l = session.left ?: return false
            val r = session.right ?: return false
            return when {
                l is HearingOutcome.Limit && r is HearingOutcome.Limit -> abs(l.hz - r.hz) >= SPREAD_WARN_HZ
                l is HearingOutcome.Limit -> l.hz >= HearingSearch.FLOOR_HZ + SPREAD_WARN_HZ
                r is HearingOutcome.Limit -> r.hz >= HearingSearch.FLOOR_HZ + SPREAD_WARN_HZ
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

        /** 不让再高：高频纯音不觉得响也可能伤耳朵。 */
        const val MAX_LEVEL_DB = -12
        const val DEFAULT_LEVEL_DB = -24
        const val SPREAD_WARN_HZ = 2_000
    }
}

/**
 * 听力上限。一个立体声的 [AudioOutput]，放 [HearingToneGenerator]；答题的进度在 [HearingSession] 里。
 *
 * - 每题随机把声音放在第一段或第二段（[ask]），页面跟着实际出声的时刻依次亮两个按钮（[follow]），选对没有在这里判。
 * - 试听和测试用同一路输出：试听中点「开始测试」不重开声音，只把生成器换到第一题。
 * - 每答一题只换生成器要放的东西，输出不停；测完一只耳朵接着测另一只，全部测完才停。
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
    private val segment = MutableStateFlow<Int?>(null)

    /** 这一次播放的生成器、跟着这一题亮按钮的协程；只在主线程上读写。 */
    private var generator: HearingToneGenerator? = null
    private var followJob: Job? = null

    /** 这一题的声音在第几段；第一段还没出声、不收回答时为 null。只在主线程上读写。 */
    private var toneSegment: Int? = null

    /** 上一次作答的时刻（[SystemClock.elapsedRealtime]）；只在主线程上读写。 */
    private var lastActionMs: Long? = null

    val state: StateFlow<HearingUiState> = combine(
        combine(session, segment, ::Pair),
        plan,
        levelDb,
        output.state,
        observeOutputRoute(context),
    ) { (s, playingSegment), p, db, out, predicted ->
        HearingUiState(
            session = s,
            plan = p,
            levelDb = db,
            route = (out as? AudioOutputState.Playing)?.route ?: predicted,
            outputActive = out.active,
            supported = hasSpeaker,
            segment = playingSegment,
        )
    }.stateInScreen(viewModelScope, HearingUiState(plan = plan.value, supported = hasSpeaker))

    init {
        // 输出状态不管页面订没订阅都要盯：测试中被打断、换了设备都得马上停
        viewModelScope.launch {
            output.state.collect { out ->
                val before = session.value
                val (next, stop) = before.onOutput(out)
                session.value = next
                if (before.testing && !next.testing) unfollow()
                when {
                    stop -> output.stop()
                    // 刚发现是扬声器、改成了双耳同时：从头出题
                    next.testing && next.ear != before.ear -> ask(next)
                }
            }
        }
    }

    /** 开始测试（完成后「重新测试」也走这里）。声音不从耳机出来时按双耳同时测。 */
    fun start() {
        if (!hasSpeaker || session.value.testing) return
        if (HearingSession.tooSoon(lastActionMs, SystemClock.elapsedRealtime())) return
        val next = session.value.start(state.value.shownPlan, (output.state.value as? AudioOutputState.Playing)?.route)
        session.value = next
        ask(next)
    }

    /** 选了第 [chosen] 段有声音，null 是不知道：还没测完就出下一题（或换另一只耳朵），测完就停。这一题还没出声时不收。 */
    fun answer(chosen: Int?) {
        val before = session.value
        val tone = toneSegment ?: return
        if (!before.testing) return
        lastActionMs = SystemClock.elapsedRealtime()
        val next = before.answer(
            when (chosen) {
                null -> HearingReply.UNSURE
                tone -> HearingReply.CORRECT
                else -> HearingReply.WRONG
            },
        )
        session.value = next
        if (next.testing) {
            ask(next, if (next.ear == before.ear) HearingCue.LEAD_SECONDS else HearingCue.EAR_LEAD_SECONDS)
        } else {
            unfollow()
            output.stop()
        }
    }

    /** 试听 1 kHz（双耳）/ 停止试听。 */
    fun togglePreview() {
        if (!hasSpeaker || session.value.testing) return
        if (output.state.value.active) {
            output.stop()
        } else {
            session.value = session.value.clearNote()
            play(HearingCue.preview())
        }
    }

    /** 离开页面、退到后台：停声；测试中的进度清掉。 */
    fun abort() {
        unfollow()
        session.value = session.value.aborted()
        output.stop()
    }

    fun selectPlan(next: HearingPlan) {
        if (session.value.testing) return
        plan.value = next
        options.put(OptionKey.MODE, next)
    }

    /** 音量，夹到本页的范围里。测试中不能改：前后几题要一样响。 */
    fun setLevel(level: Int) {
        if (session.value.testing) return
        val db = level.coerceIn(HearingUiState.MIN_LEVEL_DB, HearingUiState.MAX_LEVEL_DB)
        levelDb.value = db
        output.gain = AudioLevel.dbToGain(db.toDouble())
    }

    /** 放 [s] 现在这一题，声音随机在其中一段。 */
    private fun ask(s: HearingSession, leadSeconds: Double = HearingCue.LEAD_SECONDS) {
        val hz = s.probeHz ?: return
        val cue = HearingCue(hz.toDouble(), s.ear ?: Ear.BOTH, Random.nextInt(2), leadSeconds)
        follow(cue, play(cue))
    }

    /** 正在出声时只换生成器要放的东西；没在出声时用一个新的生成器开始。 */
    private fun play(cue: HearingCue): HearingToneGenerator {
        val current = generator
        if (current != null && output.state.value.active) {
            current.cue = cue
            return current
        }
        val fresh = HearingToneGenerator(output.sampleRate, cue)
        generator = fresh
        output.gain = AudioLevel.dbToGain(levelDb.value.toDouble())
        output.start(fresh)
        return fresh
    }

    /** 按这一题实际从扬声器、耳机出来的时刻，两段依次亮对应的按钮；第一段开始后才收回答。 */
    private fun follow(cue: HearingCue, from: HearingToneGenerator) {
        unfollow()
        followJob = viewModelScope.launch {
            while (from.startedCue !== cue) delay(FOLLOW_POLL_MILLIS)
            // 刚开始出声时系统还说不出播放时刻，等一会儿；一直说不出就按生成的时刻算，按钮不能一直不亮
            val renderedNanos = System.nanoTime()
            var start = output.frameToNanos(from.startedFrame)
            while (start == null && System.nanoTime() - renderedNanos < TIMING_WAIT_NANOS) {
                delay(FOLLOW_POLL_MILLIS)
                start = output.frameToNanos(from.startedFrame)
            }
            val base = start ?: renderedNanos
            for (i in 0..1) {
                delayUntil(base, cue.segmentStart(i))
                toneSegment = cue.toneSegment
                segment.value = i
                delayUntil(base, cue.segmentEnd(i))
                segment.value = null
            }
        }
    }

    private suspend fun delayUntil(startNanos: Long, seconds: Double) {
        delay((startNanos + (seconds * 1e9).toLong() - System.nanoTime()) / 1_000_000L)
    }

    private fun unfollow() {
        followJob?.cancel()
        followJob = null
        toneSegment = null
        segment.value = null
    }

    override fun onCleared() = output.release()

    private companion object {
        const val FOLLOW_POLL_MILLIS = 10L
        const val TIMING_WAIT_NANOS = 400_000_000L
    }
}
