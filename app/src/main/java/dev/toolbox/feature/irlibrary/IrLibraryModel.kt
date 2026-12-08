package dev.toolbox.feature.irlibrary

import dev.toolbox.core.ir.IrPattern
import dev.toolbox.feature.irremote.SendBlock
import dev.toolbox.feature.irremote.planSend
import dev.toolbox.ui.haptics.HapticKind
import java.util.Locale

// 红外遥控「导入」来源的界面状态和由它算出来的东西（格子、读数、能不能发）。全是纯函数，测试和预览直接构造。

/** 遥控器这一层的三个页签。 */
enum class RemoteTab { KEYS, MACROS, TIMER }

/** 一格为什么发不了。 */
sealed interface CellBlock {
    /** 协议这一版不会发。 */
    data class UnknownProtocol(val label: String) : CellBlock

    /** 地址或命令超出协议的范围。 */
    data class OutOfRange(val label: String) : CellBlock

    /** 波形不短于 2 秒：系统一次只发短于 2 秒的图案。 */
    data class TooLong(val totalMicros: Long) : CellBlock

    /** 载波不在本机频段里（或者根本不在 20–60 kHz）。 */
    data class Carrier(val hz: Int) : CellBlock

    data object NoEmitter : CellBlock

    /** 系统没有公布本机频段。 */
    data object NoRanges : CellBlock

    /** 宏的第 [stepIndex] 步（从 0 数）发不了。 */
    data class MacroStep(val stepIndex: Int) : CellBlock
}

/** 消费红外常用的载波范围（和 `IrPattern.validate` 一致）。 */
private val IR_BAND = 20_000..60_000

/** 系统一次能发的最长图案（不含）。 */
private const val MAX_PATTERN_MICROS = 2_000_000L

/**
 * 一个信号准备好的样子：怎么发、协议名（原始码为 null）、载波、发不了的原因。
 */
data class SignalInfo(
    val signal: LibrarySignal,
    val wire: WireCode?,
    val protocol: String?,
    val carrierHz: Int?,
    val block: CellBlock?,
) {
    val name: String get() = signal.name

    /** 不带翻转位的波形（原始码就是文件里的）；编不出来时为 null。 */
    fun basePattern(toggle: Boolean = false): IrPattern? = when (val body = signal.body) {
        is SignalBody.Raw -> IrPattern(body.carrierHz, body.timingsMicros.toIntArray())
        else -> wire?.let { pattern(it, toggle) }
    }

    /** 真正要发的波形：发得出去时按 [planSend] 挪好载波；发不了时为 null。 */
    fun sendPattern(toggle: Boolean, hasEmitter: Boolean, ranges: List<IntRange>): IrPattern? {
        if (block != null) return null
        val pattern = basePattern(toggle) ?: return null
        return planSend(pattern, hasEmitter, ranges).first?.pattern
    }
}

/**
 * 判断一个信号能不能在本机发，按这个顺序：没有发法 → 不短于 2 秒 → 载波不在 20–60 kHz → [planSend]
 * （没有发射头、没有公布频段、不在频段里；差 2% 以内的算能发，发的时候挪到公布的频点）。
 */
fun prepareSignal(signal: LibrarySignal, hasEmitter: Boolean, ranges: List<IntRange>): SignalInfo {
    val lookup = signal.body.wire()
    val wire = (lookup as? WireLookup.Ok)?.wire
    val protocol = when (val body = signal.body) {
        is SignalBody.Parsed -> body.protocol
        is SignalBody.Irdb -> body.protocol
        is SignalBody.Raw -> null
    }
    val pattern = when (val body = signal.body) {
        is SignalBody.Raw -> IrPattern(body.carrierHz, body.timingsMicros.toIntArray())
        else -> wire?.let { pattern(it) }
    }
    val block: CellBlock? = when {
        lookup is WireLookup.UnknownProtocol -> CellBlock.UnknownProtocol(lookup.label)
        lookup is WireLookup.OutOfRange -> CellBlock.OutOfRange(lookup.label)
        pattern == null -> CellBlock.OutOfRange(protocol.orEmpty())
        pattern.totalMicros >= MAX_PATTERN_MICROS -> CellBlock.TooLong(pattern.totalMicros)
        pattern.carrierHz !in IR_BAND -> CellBlock.Carrier(pattern.carrierHz)
        else -> when (val sendBlock = planSend(pattern, hasEmitter, ranges).second) {
            null -> null
            SendBlock.NoEmitter -> CellBlock.NoEmitter
            SendBlock.NoRanges -> CellBlock.NoRanges
            is SendBlock.CarrierOutOfRange -> CellBlock.Carrier(sendBlock.carrierHz)
            // 时长、载波上面已经查过；剩下的只有空波形或非正的时长，解析时已经排除
            is SendBlock.Invalid -> CellBlock.TooLong(pattern.totalMicros)
        }
    }
    return SignalInfo(signal, wire, protocol, pattern?.carrierHz, block)
}

/** 用得最多的协议名（不分大小写合并，显示第一次出现时的写法）；原始码比任何一种协议都多时为 null。 */
fun dominantProtocol(signals: List<LibrarySignal>): String? {
    var raw = 0
    val counts = LinkedHashMap<String, Pair<String, Int>>()
    for (s in signals) {
        val name = when (val body = s.body) {
            is SignalBody.Parsed -> body.protocol
            is SignalBody.Irdb -> body.protocol
            is SignalBody.Raw -> null
        }
        if (name == null) {
            raw++
            continue
        }
        val key = name.lowercase(Locale.ROOT)
        val (shown, n) = counts[key] ?: (name to 0)
        counts[key] = shown to n + 1
    }
    val best = counts.values.maxByOrNull { it.second } ?: return null
    return if (raw > best.second) null else best.first
}

/** 打开的遥控器。[lost] 是原文读不出来了（文件丢了或坏了），这时没有信号。 */
data class OpenRemote(
    val entry: RemoteEntry,
    val signals: List<SignalInfo>,
    val lost: Boolean = false,
) {
    val id: String get() = entry.id
    val title: String get() = entry.title

    /** 用得最多的协议名；原始码占多数时为 null。 */
    val protocol: String? by lazy { dominantProtocol(signals.map { it.signal }) }

    /** 用到的载波，去重排序。 */
    val carriers: List<Int> by lazy { signals.mapNotNull { it.carrierHz }.distinct().sorted() }

    /** 发不了的原因和个数，按第一次出现的顺序。 */
    val blockSummary: List<Pair<CellBlock, Int>> by lazy {
        signals.mapNotNull { it.block }.groupingBy { it }.eachCount().toList()
    }

    val blockedCount: Int get() = signals.count { it.block != null }
}

fun buildOpenRemote(
    entry: RemoteEntry,
    signals: List<LibrarySignal>?,
    hasEmitter: Boolean,
    ranges: List<IntRange>,
): OpenRemote = if (signals == null) {
    OpenRemote(entry, emptyList(), lost = true)
} else {
    OpenRemote(entry, signals.map { prepareSignal(it, hasEmitter, ranges) })
}

/** 格子的身份：第几个信号，或者这个遥控器的第几个宏。 */
sealed interface CellKey {
    data class Signal(val index: Int) : CellKey
    data class Macro(val position: Int) : CellKey
}

/** 按键格里的一格。 */
data class GridCell(val key: CellKey, val name: String, val block: CellBlock?)

/** 宏的展开结果：发不了时是第几步。 */
fun macroPlan(macro: Macro, signals: List<SignalInfo>, hasEmitter: Boolean, ranges: List<IntRange>): MacroPlan =
    planMacro(macro.steps) { i -> signals.getOrNull(i)?.sendPattern(false, hasEmitter, ranges) }

/** 宏卡片上的一行：名字、步数、预计秒数（发不了时为 null）。 */
data class MacroSummary(val name: String, val steps: Int, val estimatedMillis: Long?, val block: CellBlock?)

fun macroSummary(macro: Macro, signals: List<SignalInfo>, hasEmitter: Boolean, ranges: List<IntRange>): MacroSummary =
    when (val plan = macroPlan(macro, signals, hasEmitter, ranges)) {
        is MacroPlan.Ready -> MacroSummary(macro.name, macro.steps.size, plan.estimatedMillis, null)
        is MacroPlan.Blocked -> MacroSummary(macro.name, macro.steps.size, null, CellBlock.MacroStep(plan.stepIndex))
    }

/**
 * 格子里放什么：按键页签是全部信号；宏页签编辑中是全部信号（点 = 加一步），否则是已保存的宏（点 = 执行）；
 * 定时页签是全部信号后面接着宏（点 = 选它到时发）。
 */
fun gridCells(tab: RemoteTab, editing: Boolean, signals: List<SignalInfo>, macros: List<MacroSummary>): List<GridCell> {
    val signalCells = signals.mapIndexed { i, s -> GridCell(CellKey.Signal(i), s.name, s.block) }
    val macroCells = macros.mapIndexed { p, m -> GridCell(CellKey.Macro(p), m.name, m.block) }
    return when (tab) {
        RemoteTab.KEYS -> signalCells
        RemoteTab.MACROS -> if (editing) signalCells else macroCells
        RemoteTab.TIMER -> signalCells + macroCells
    }
}

/** 一次导入、删除的结果，显示在库这一层的读数区下面。 */
sealed interface LibraryNotice {
    /** 结果出来时的触感：导入成功确认、失败拒绝，其余不振。 */
    val haptic: HapticKind?

    /**
     * @property unsendable 其中这一版发不了的键数。
     * @property skippedAt 看不懂、跳过的段的行号。
     */
    data class Imported(
        val title: String,
        val count: Int,
        val unsendable: Int,
        val skippedAt: List<Int>,
        val truncated: Boolean,
    ) : LibraryNotice {
        override val haptic: HapticKind get() = HapticKind.CONFIRM
    }

    data class ImportFailed(val reason: ImportFailure) : LibraryNotice {
        override val haptic: HapticKind get() = HapticKind.REJECT
    }

    data class Deleted(val title: String) : LibraryNotice {
        override val haptic: HapticKind? get() = null
    }
}

/** 导入失败的原因。 */
enum class ImportFailure { EMPTY, TOO_LARGE, NOT_RECOGNISED, NO_SIGNALS, UNREADABLE, NO_PICKER, FULL, SAVE_FAILED }

fun ImportError.toFailure(): ImportFailure = when (this) {
    ImportError.EMPTY -> ImportFailure.EMPTY
    ImportError.NOT_RECOGNISED -> ImportFailure.NOT_RECOGNISED
    ImportError.NO_SIGNALS -> ImportFailure.NO_SIGNALS
}

/**
 * 触感规则：来了一条新的结果（[IrLibraryUiState.noticeSeq] 从 [fromSeq] 变成了 [toSeq]）才看它要不要振。
 * 不比较结果本身：连着两次同样的失败是两条结果，两次都要振。
 */
fun noticeHaptic(fromSeq: Int, toSeq: Int, notice: LibraryNotice?): HapticKind? =
    if (notice != null && toSeq != fromSeq) notice.haptic else null

/** 定时分钟的档位。 */
val TIMER_MINUTES_LADDER: List<Int> = listOf(1, 2, 3, 5, 10, 15, 20, 30, 40, 45, 60, 90, 120)

/** 默认 30 分钟。 */
const val DEFAULT_TIMER_INDEX = 7

/** 定时上一次怎么结束的：到点发出去了，或者页面离开前台被取消了。 */
enum class TimerOutcome { SENT, CANCELLED }

/**
 * @property target 到时要发的东西。
 * @property remainingMillis 倒计时还剩多少；没在倒计时时为 null。
 */
data class TimerState(
    val target: CellKey? = null,
    val minutesIndex: Int = DEFAULT_TIMER_INDEX,
    val remainingMillis: Long? = null,
    val outcome: TimerOutcome? = null,
) {
    val running: Boolean get() = remainingMillis != null
    val minutes: Int get() = TIMER_MINUTES_LADDER[minutesIndex.coerceIn(TIMER_MINUTES_LADDER.indices)]
}

/** 宏执行到第几发（从 0 数），共几发。[position] 是这个遥控器的第几个宏。 */
data class MacroRun(val position: Int, val shot: Int, val total: Int)

/**
 * 红外遥控「导入」来源的界面状态（纯数据，预览里直接构造）。
 *
 * @property loaded 索引读完了。
 * @property open 打开的遥控器；在库这一层时为 null。
 * @property sendingSignal 正在发的信号下标（那一格反色）。
 * @property draft 正在编辑的宏。
 * @property deleteArmed 「删除」点了一次，3 秒内再点才删。
 * @property macroDeleteArmed 哪个宏的「删除」点了一次。
 * @property failure 上一次发射失败时系统给的原因。
 * @property noticeSeq 每来一条新的 [notice] 加一；同样的结果再来一次也算新的，触感靠它认。
 */
data class IrLibraryUiState(
    val hasEmitter: Boolean = true,
    val carrierRanges: List<IntRange> = emptyList(),
    val loaded: Boolean = false,
    val index: LibraryIndex = LibraryIndex(),
    val importing: Boolean = false,
    val notice: LibraryNotice? = null,
    val noticeSeq: Int = 0,
    val open: OpenRemote? = null,
    val tab: RemoteTab = RemoteTab.KEYS,
    val sending: Boolean = false,
    val sendingSignal: Int? = null,
    val draft: MacroDraft? = null,
    val macroRun: MacroRun? = null,
    val timer: TimerState = TimerState(),
    val failure: String? = null,
    val deleteArmed: Boolean = false,
    val macroDeleteArmed: Int? = null,
) {
    /** 换上一条新的结果。 */
    fun withNotice(notice: LibraryNotice): IrLibraryUiState = copy(notice = notice, noticeSeq = noticeSeq + 1)

    val remotes: List<RemoteEntry> get() = index.remotes
    val full: Boolean get() = remotes.size >= MAX_REMOTES

    /** 「导入文件」能不能点。 */
    val canImport: Boolean get() = loaded && !importing && !full

    /** 宏在执行或定时在走：这时点键不发，另外两个页签不能切。 */
    val busy: Boolean get() = macroRun != null || timer.running

    val macros: List<Macro> get() = open?.let { index.macrosFor(it.id) }.orEmpty()

    val macroSummaries: List<MacroSummary> by lazy {
        val o = open ?: return@lazy emptyList()
        macros.map { macroSummary(it, o.signals, hasEmitter, carrierRanges) }
    }

    val cells: List<GridCell> by lazy {
        gridCells(tab, draft != null, open?.signals.orEmpty(), macroSummaries)
    }

    /** 宏在执行或定时在走时，另外两个页签不能点。 */
    val disabledTabs: Set<Int>
        get() = if (busy) RemoteTab.entries.filter { it != tab }.map { it.ordinal }.toSet() else emptySet()

    /** 「新建宏」能不能点。 */
    val canNewMacro: Boolean
        get() = open?.let { !it.lost && it.signals.any { s -> s.block == null } } == true &&
            macros.size < MAX_MACROS_PER_REMOTE && !busy

    /** 定时要发的东西的名字和它发不发得出去。 */
    fun targetCell(): GridCell? = when (val t = timer.target) {
        null -> null
        is CellKey.Signal -> open?.signals?.getOrNull(t.index)?.let { GridCell(t, it.name, it.block) }
        is CellKey.Macro -> macroSummaries.getOrNull(t.position)?.let { GridCell(t, it.name, it.block) }
    }

    /** 「开始倒计时」能不能点：选了目标、它发得出去、没有宏在执行。 */
    val canStartTimer: Boolean get() = targetCell()?.let { it.block == null } == true && macroRun == null

    /** 要保持亮屏的时候：宏在执行或定时在走。 */
    val keepAwake: Boolean get() = busy
}
