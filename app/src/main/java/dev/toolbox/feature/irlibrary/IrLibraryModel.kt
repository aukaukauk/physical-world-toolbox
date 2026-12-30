package dev.toolbox.feature.irlibrary

import dev.toolbox.core.ir.IrPattern
import dev.toolbox.feature.irremote.SendBlock
import dev.toolbox.feature.irremote.SignalView
import dev.toolbox.feature.irremote.byteSegments
import dev.toolbox.feature.irremote.codeView
import dev.toolbox.feature.irremote.planSend
import dev.toolbox.feature.irremote.signalView
import dev.toolbox.ui.haptics.HapticKind
import java.util.Locale

// 红外发射「文件」来源的界面状态和由它算出来的东西（每个键能不能发）。全是纯函数，测试和预览直接构造。

/** 一个键为什么发不了。 */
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

/** 主读数区画的信号：自带编码器的协议按协议分段，码库里的脉冲间隔编码按字节分段，原始码只画波形。编不出来时为 null。 */
fun SignalInfo.view(): SignalView? {
    val pattern = basePattern() ?: return null
    return when (val w = wire) {
        is WireCode.Builtin -> codeView(w.code, pattern)
        is WireCode.Pd -> signalView(pattern, byteSegments(pattern, w.data, w.bits))
        null -> signalView(pattern)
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

/** 一次导入、删除的结果，显示在遥控器列表上面。 */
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

    data object DeleteFailed : LibraryNotice {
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

/** 最近一次发出去的键：在哪个遥控器里、是哪个信号。 */
data class LastSent(val remoteId: String, val remoteTitle: String, val signal: SignalInfo)

/** 把自己填的码存成一个键：存进一个新文件，或者加到已有的文件后面。 */
sealed interface SaveTarget {
    /** 新建一个文件；[title] 为空时用「遥控器 n」。 */
    data class New(val title: String) : SaveTarget

    data class Existing(val id: String) : SaveTarget
}

/** 存不进去的原因。 */
enum class SaveFailure { FULL, TOO_MANY_KEYS, LOST, LOAD_FAILED, SAVE_FAILED }

/** 存键的结果，显示在保存卡片里。 */
sealed interface SaveNotice {
    val haptic: HapticKind

    /** 存进了编号是 [remoteId]、名字是 [title] 的文件，键名是 [name]。 */
    data class Saved(val remoteId: String, val title: String, val name: String) : SaveNotice {
        override val haptic: HapticKind get() = HapticKind.CONFIRM
    }

    data class Failed(val reason: SaveFailure) : SaveNotice {
        override val haptic: HapticKind get() = HapticKind.REJECT
    }
}

/**
 * 红外发射「文件」来源的界面状态（纯数据，预览里直接构造）。
 *
 * @property loaded 索引读完了。
 * @property open 打开的遥控器；在列表这一层时为 null。
 * @property sendingSignal 正在发的信号下标（那一格反色）。
 * @property deleteArmed 「删除文件」点了一次，3 秒内再点才删。
 * @property failure 上一次发射失败时系统给的原因。
 * @property noticeSeq 每来一条新的 [notice] 加一；同样的结果再来一次也算新的，触感靠它认。
 * @property editing 打开的文件在编辑：点键是选中它，不发送。
 * @property selectedKey 编辑时选中的键（下标）。
 * @property keyDeleteArmed 「删除此按键」点了一次，3 秒内再点才删。
 * @property writeFailed 上一次改动没写进存储。
 * @property saving 正在把自己填的码存进文件。
 * @property saveSeq 每来一条新的 [saveNotice] 加一。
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
    val sendingSignal: Int? = null,
    /** 最近一次发出去的键（主读数区画它）。回到列表、打开别的遥控器都留着；删掉它所在的遥控器时清掉。 */
    val lastSent: LastSent? = null,
    val failure: String? = null,
    val deleteArmed: Boolean = false,
    val editing: Boolean = false,
    val selectedKey: Int? = null,
    val keyDeleteArmed: Boolean = false,
    val writeFailed: Boolean = false,
    val saving: Boolean = false,
    val saveNotice: SaveNotice? = null,
    val saveSeq: Int = 0,
    /** 索引读取失败，保留磁盘上的原件，等待用户重试。 */
    val loadFailed: Boolean = false,
) {
    /** 换上一条新的结果。 */
    fun withNotice(notice: LibraryNotice): IrLibraryUiState = copy(notice = notice, noticeSeq = noticeSeq + 1)

    val remotes: List<RemoteEntry> get() = index.remotes
    val full: Boolean get() = remotes.size >= MAX_REMOTES

    /** 「导入文件」能不能点。 */
    val canImport: Boolean get() = loaded && !importing && !full

    /** 编辑时选中的键。 */
    val selected: SignalInfo? get() = if (editing) selectedKey?.let { open?.signals?.getOrNull(it) } else null

    /** 主读数区画的键：编辑时是选中的键，平时是最近发出去的键。 */
    val shown: SignalInfo? get() = if (editing) selected else lastSent?.signal
}
