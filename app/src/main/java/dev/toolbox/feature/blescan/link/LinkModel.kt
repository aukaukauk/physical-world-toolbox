package dev.toolbox.feature.blescan.link

import dev.toolbox.core.gatt.GattBond
import dev.toolbox.core.gatt.GattCharacteristicInfo
import dev.toolbox.core.gatt.GattConnectionState
import dev.toolbox.core.gatt.GattField
import dev.toolbox.core.gatt.GattNames
import dev.toolbox.core.gatt.GattPhy
import dev.toolbox.core.gatt.GattServiceInfo
import dev.toolbox.core.gatt.GattStatusException
import dev.toolbox.core.gatt.parseCharacteristic
import dev.toolbox.core.gatt.parseWithPresentationFormat
import dev.toolbox.core.gatt.shortOrNull
import dev.toolbox.core.gatt.uuid16
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.ui.haptics.HapticKind
import java.math.BigInteger
import java.math.RoundingMode
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/*
 * 连上一台蓝牙设备以后的纯逻辑：特征怎么排、叫什么，值怎么写，写入的内容怎么变成字节，失败是什么原因。
 * 不碰 Android 的类，单元测试覆盖。
 */

// ── 连接 ──

enum class LinkPhase { IDLE, CONNECTING, CONNECTED, DISCONNECTED, FAILED }

/** 断开或没连上的原因。[USER] 和 [BACKGROUND] 是自己断开的。 */
enum class DropKind { USER, BACKGROUND, REMOTE, OUT_OF_RANGE, TIMEOUT, NOT_ESTABLISHED, BLUETOOTH_OFF, NO_PERMISSION, OTHER }

data class LinkDrop(val kind: DropKind, val code: Int? = null)

/** 连上了出「确认」；没连上、连着的时候掉了出「拒绝」；自己断开的不出。 */
fun linkHaptic(from: LinkPhase, to: LinkPhase, drop: LinkDrop?): HapticKind? = when {
    from == to -> null
    to == LinkPhase.CONNECTED -> HapticKind.CONFIRM
    to == LinkPhase.FAILED || to == LinkPhase.DISCONNECTED -> when (drop?.kind) {
        null, DropKind.USER, DropKind.BACKGROUND -> null
        else -> HapticKind.REJECT
    }
    else -> null
}

/** 状态码是 HCI 断开原因（Core Vol 1, Part F）；0x93 是 Android 14 起的连接超时。 */
fun dropForStatus(status: Int): LinkDrop = when (status) {
    0, 0x13 -> LinkDrop(DropKind.REMOTE, status)
    0x08 -> LinkDrop(DropKind.OUT_OF_RANGE, status)
    0x3e -> LinkDrop(DropKind.NOT_ESTABLISHED, status)
    0x93 -> LinkDrop(DropKind.TIMEOUT, status)
    else -> LinkDrop(DropKind.OTHER, status)
}

fun linkLost(state: GattConnectionState.Disconnected): LinkDrop = state.status?.let(::dropForStatus) ?: LinkDrop(DropKind.OTHER)

/** 连接或发现服务没成功的原因。[state] 是失败那一刻连接的状态。 */
fun connectFailure(failure: Throwable, state: GattConnectionState): LinkDrop = when {
    failure is TimeoutCancellationException -> LinkDrop(DropKind.TIMEOUT)
    failure is SecurityException -> LinkDrop(DropKind.NO_PERMISSION)
    else -> (state as? GattConnectionState.Disconnected)?.status?.let(::dropForStatus) ?: LinkDrop(DropKind.OTHER)
}

// ── 特征 ──

/** 第几个服务的第几个特征：同一 UUID 可能有好几个，下标才唯一。 */
data class CharKey(val service: Int, val characteristic: Int)

val GattCharacteristicInfo.canSubscribe: Boolean get() = canNotify || canIndicate
val GattCharacteristicInfo.canAnyWrite: Boolean get() = canWrite || canWriteNoResponse

private val GENERIC_SERVICES = listOf(0x180A, 0x1800, 0x1801)

/** 列表的次序：设备自己的服务在前（照它给的先后），设备信息、通用访问、通用属性排到最后。 */
fun displayOrder(services: List<GattServiceInfo>): List<CharKey> =
    services.indices.sortedBy { GENERIC_SERVICES.indexOf(services[it].uuid.shortOrNull()) + 1 }
        .flatMap { s -> services[s].characteristics.indices.map { CharKey(s, it) } }

/** 连上以后先看哪一个：能订阅、又认得的排第一，其次能订阅的、能读的，都没有就是列表第一个。 */
fun firstSelection(services: List<GattServiceInfo>): CharKey? {
    val order = displayOrder(services)
    fun info(key: CharKey) = services[key.service].characteristics[key.characteristic]
    return order.firstOrNull { info(it).canSubscribe && GattNames.characteristic(info(it).uuid) != null && !isGeneric(services[it.service].uuid) }
        ?: order.firstOrNull { info(it).canSubscribe && !isGeneric(services[it.service].uuid) }
        ?: order.firstOrNull { info(it).canRead }
        ?: order.firstOrNull()
}

private fun isGeneric(uuid: UUID) = uuid.shortOrNull() in GENERIC_SERVICES

/** 标准 UUID 写短号「0x2A19」，其余写完整 UUID（大写）。 */
fun shortId(uuid: UUID): String = uuid.shortOrNull()?.let { "0x%04X".format(Locale.ROOT, it) } ?: uuid.toString().uppercase(Locale.ROOT)

/** [shortId] 放进窄的一栏：完整 UUID 在中间的短横后面换行。 */
fun wrappedId(uuid: UUID): String = shortId(uuid).let { if (it.length > 20) it.substring(0, 19) + "\n" + it.substring(19) else it }

/** 行里没有名称时用的短写法：标准短号，或者 128 位 UUID 的前 8 位。 */
fun briefId(uuid: UUID): String = uuid.shortOrNull()?.let { "0x%04X".format(Locale.ROOT, it) } ?: uuid.toString().take(8).uppercase(Locale.ROOT)

fun serviceName(uuid: UUID): String = GattNames.service(uuid)?.let { it.chinese ?: it.english } ?: briefId(uuid)

fun characteristicName(uuid: UUID): String? = GattNames.characteristic(uuid)?.let { it.chinese ?: it.english }

enum class OpKind { READ, WRITE, SUBSCRIBE }

/** 底部主按钮对这个特征做什么：能订阅的先订阅，能写的写，其余是读。都不行为 null。 */
fun primaryOp(info: GattCharacteristicInfo): OpKind? = when {
    info.canSubscribe -> OpKind.SUBSCRIBE
    info.canAnyWrite -> OpKind.WRITE
    info.canRead -> OpKind.READ
    else -> null
}

// ── 值 ──

enum class ValueKind { NUMBER, TEXT, HEX }

/**
 * 一个值怎么写。
 *
 * @property main 主读数：认得的特征是第一个解析字段（「72」「胸口」），看得懂的是文字，其余是十六进制。
 * @property number [kind] 是 [ValueKind.NUMBER] 时的数值，画曲线用。
 * @property more 主读数以外的字段，或者原始字节的其他看法。
 */
data class ValueView(val kind: ValueKind, val main: String, val unit: String?, val number: Float?, val more: List<GattField>)

/** [format] 是 0x2904 描述符的内容，设备自己说明了格式的私有特征靠它解析；没有为 null。 */
fun valueView(uuid: UUID, value: BleBytes, format: BleBytes? = null): ValueView {
    val bytes = value.toArray()
    val fields = parseCharacteristic(uuid, bytes)?.takeIf { it.isNotEmpty() }
        ?: format?.let { parseWithPresentationFormat(bytes, it.toArray()) }?.let(::listOf)
    if (fields != null) {
        val first = fields.first()
        val number = first.value.toFloatOrNull()
        return ValueView(
            kind = if (number != null) ValueKind.NUMBER else ValueKind.TEXT,
            main = displayNumber(first.value),
            unit = first.unit.takeIf { number != null },
            number = number,
            more = fields.drop(1).map { it.copy(value = displayNumber(it.value)) },
        )
    }
    val text = readableText(bytes)
    if (text != null && bytes.size >= MIN_TEXT_BYTES) {
        return ValueView(ValueKind.TEXT, text, null, null, listOf(GattField(FIELD_HEX, value.hex())))
    }
    val more = buildList {
        if (text != null) add(GattField(FIELD_TEXT, text))
        if (bytes.size in setOf(1, 2, 4)) add(GattField(FIELD_INTEGER, BigInteger(1, bytes.reversedArray()).toString()))
    }
    return ValueView(ValueKind.HEX, value.hex(), null, null, more)
}

/** 太短的一串字节碰巧也是可打印的字（0x41 是「A」），不当文字。 */
private const val MIN_TEXT_BYTES = 4

const val FIELD_HEX = "十六进制"
const val FIELD_TEXT = "文本"
const val FIELD_INTEGER = "整数"

/** 全部是看得见的字时返回文字（末尾的 0 不算），否则 null。 */
private fun readableText(bytes: ByteArray): String? {
    val end = bytes.indexOfLast { it != 0.toByte() } + 1
    if (end == 0) return null
    val text = String(bytes, 0, end, Charsets.UTF_8)
    return text.takeIf { t -> t.none { it.isISOControl() || it == '\uFFFD' } && t.isNotBlank() }
}

/** 数字前面的负号写成「−」（U+2212），小数最多留三位；不是数字的原样。 */
fun displayNumber(text: String): String {
    val number = text.toBigDecimalOrNull() ?: return text
    val short = if (number.scale() > 3) number.setScale(3, RoundingMode.HALF_UP).toPlainString() else text
    return if (short.startsWith("-")) "−" + short.substring(1) else short
}

private const val HEAD_HEX_BYTES = 4
private const val HEAD_TEXT_CHARS = 14

/** 主读数区一行写不下的截断加「…」，完整的在列表里。 */
fun headText(view: ValueView): String = when (view.kind) {
    ValueKind.NUMBER -> view.main
    ValueKind.TEXT -> if (view.main.length > HEAD_TEXT_CHARS) view.main.take(HEAD_TEXT_CHARS - 1) + "…" else view.main
    ValueKind.HEX -> if (view.main.length > HEAD_HEX_BYTES * 3) view.main.take(HEAD_HEX_BYTES * 3 - 1) + "…" else view.main
}

fun isShortened(view: ValueView): Boolean = headText(view) != view.main

fun BleBytes.toArray(): ByteArray = ByteArray(size) { this[it].toByte() }

// ── 主读数区的图 ──

/** 一行几位：字节多了一行放两个、四个字节，最多画 [BIT_ROWS] 行。 */
fun bitColumns(bytes: Int): Int = when {
    bytes <= BIT_ROWS -> 8
    bytes <= 2 * BIT_ROWS -> 16
    else -> 32
}

const val BIT_ROWS = 6

/** 曲线最多画最近这么多个值。 */
const val TRACE_POINTS = 60

/** 曲线上下两端：留一点余量，值几乎不变时也不会放大成大起大落。 */
fun traceRange(values: List<Float>): ClosedFloatingPointRange<Float> {
    val lo = values.minOrNull() ?: 0f
    val hi = values.maxOrNull() ?: 0f
    val span = maxOf(hi - lo, maxOf(kotlin.math.abs(lo), kotlin.math.abs(hi)) * MIN_TRACE_SPAN, 0.01f)
    val mid = (lo + hi) / 2
    return (mid - span / 2)..(mid + span / 2)
}

private const val MIN_TRACE_SPAN = 0.08f

/** 往曲线后面加一个点，只留最近的 [TRACE_POINTS] 个。 */
fun appendTrace(trace: List<Float>, value: Float?): List<Float> = if (value == null) trace else (trace + value).takeLast(TRACE_POINTS)

// ── 写入 ──

enum class WriteFormat { HEX, TEXT, NUMBER }

/** 写入框里的内容能不能写。 */
sealed interface WriteCheck {
    data object Empty : WriteCheck

    /** 有不认识的字符。 */
    data object BadInput : WriteCheck

    /** 十六进制的位数是单数。 */
    data object OddDigits : WriteCheck
    data class TooLong(val limit: Int) : WriteCheck
    data class Ok(val bytes: BleBytes) : WriteCheck
}

/** 一个属性值最多 512 字节（Core Vol 3, Part F §3.2.9）。 */
const val MAX_ATTRIBUTE_BYTES = 512

/** 十六进制：字节之间可以用空白、冒号、逗号、短横隔开，可以带「0x」。 */
fun parseHex(text: String): WriteCheck {
    val digits = StringBuilder()
    for (token in text.split(Regex("[\\s:,\\-]+"))) {
        val body = if (token.startsWith("0x", ignoreCase = true)) token.substring(2) else token
        if (body.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return WriteCheck.BadInput
        digits.append(body)
    }
    if (digits.isEmpty()) return WriteCheck.Empty
    if (digits.length % 2 != 0) return WriteCheck.OddDigits
    return WriteCheck.Ok(BleBytes(ByteArray(digits.length / 2) { digits.substring(it * 2, it * 2 + 2).toInt(16).toByte() }))
}

/**
 * 整数，小端。占几个字节：放得下时和现在的值一样长（[currentSize]），否则取 1、2、4、8 里最短的；负数用补码。
 */
fun parseNumber(text: String, currentSize: Int?): WriteCheck {
    val clean = text.trim().replace('−', '-')
    if (clean.isEmpty()) return WriteCheck.Empty
    val number = clean.toBigIntegerOrNull() ?: return WriteCheck.BadInput
    fun fits(size: Int): Boolean {
        val bits = size * 8
        return if (number.signum() < 0) number >= BigInteger.ONE.shiftLeft(bits - 1).negate() else number.bitLength() <= bits
    }
    val size = currentSize?.takeIf { it in 1..8 && fits(it) } ?: listOf(1, 2, 4, 8).firstOrNull(::fits) ?: return WriteCheck.TooLong(8)
    return WriteCheck.Ok(BleBytes(ByteArray(size) { number.shiftRight(8 * it).toByte() }))
}

/** 输入框的内容 → 字节。[limit] 是一次最多写几个字节（[writeLimit]）。 */
fun checkWrite(text: String, format: WriteFormat, currentSize: Int?, limit: Int): WriteCheck {
    val parsed = when (format) {
        WriteFormat.HEX -> parseHex(text)
        WriteFormat.TEXT -> if (text.isEmpty()) WriteCheck.Empty else WriteCheck.Ok(BleBytes(text.toByteArray(Charsets.UTF_8)))
        WriteFormat.NUMBER -> parseNumber(text, currentSize)
    }
    return if (parsed is WriteCheck.Ok && parsed.bytes.size > limit) WriteCheck.TooLong(limit) else parsed
}

/** [bytes] 用 [format] 怎么写；写不成（不是文字、长过 8 字节的数字）为 null。 */
fun formatBytes(bytes: BleBytes, format: WriteFormat): String? = when (format) {
    WriteFormat.HEX -> bytes.hex()
    WriteFormat.TEXT -> readableText(bytes.toArray())
    WriteFormat.NUMBER -> if (bytes.size in 1..8) BigInteger(1, bytes.toArray().reversedArray()).toString() else null
}

/** 有应答写最多 512 字节，长的由系统分段；无应答写只能放在一包里（MTU − 3）。 */
fun writeLimit(info: GattCharacteristicInfo, mtu: Int): Int = if (info.canWrite) MAX_ATTRIBUTE_BYTES else (mtu - 3).coerceIn(1, MAX_ATTRIBUTE_BYTES)

// ── 失败 ──

enum class OpFailure { NO_PERMISSION, NEEDS_PAIRING, DENIED, INVALID_LENGTH, TIMEOUT, DISCONNECTED, OTHER }

data class OpError(val kind: OpFailure, val code: Int? = null)

/** 一次读、写、订阅失败的原因。[linkUp] 是失败之后连接还在不在。ATT 错误码见 Core Vol 3, Part F §3.4.1.1。 */
fun opError(failure: Throwable, linkUp: Boolean): OpError = when {
    failure is TimeoutCancellationException -> OpError(OpFailure.TIMEOUT)
    failure is SecurityException -> OpError(OpFailure.NO_PERMISSION)
    failure is GattStatusException -> when (failure.status) {
        0x02, 0x03, 0x06, 0x08 -> OpError(OpFailure.DENIED, failure.status)
        0x05, 0x0c, 0x0f, 0x89 -> OpError(OpFailure.NEEDS_PAIRING, failure.status)
        0x0d -> OpError(OpFailure.INVALID_LENGTH, failure.status)
        else -> OpError(OpFailure.OTHER, failure.status)
    }
    !linkUp || failure is CancellationException || failure is IllegalStateException -> OpError(OpFailure.DISCONNECTED)
    else -> OpError(OpFailure.OTHER)
}

// ── 日志 ──

enum class LogKind { CONNECTING, CONNECTED, READ, WRITTEN, NOTIFIED, SUBSCRIBED, UNSUBSCRIBED, FAILED, MTU, PHY, PAIRED, DROPPED }

/**
 * @property who 哪个特征。
 * @property detail 值或参数；失败和断开时是原因的名字（[OpFailure]、[DropKind]），写出来时换成中文。
 * @property code 失败、断开时的状态码。
 * @property id 只用作列表的键。
 */
data class LogEntry(
    val id: Long,
    val atMillis: Long,
    val kind: LogKind,
    val who: String? = null,
    val detail: String? = null,
    val code: Int? = null,
)

/** 日志最多留这么多条，导出的也是它。 */
const val LOG_KEEP = 2_000

/**
 * 只往后加的日志。[add] 加一条，给出最近的 [keep] 条（旧的在前）；给出去的每一份以后都不会再变。
 *
 * 通知快的设备一秒能来上百条，每来一条都把前面两千条抄一遍太多了：给出去的几份共用同一个数组，各记自己从哪儿到哪儿，
 * 后加的写在它们看不到的地方；数组满了才换一个，那时抄一次。
 *
 * 不是线程安全的，加的时候要排好队；给出去的列表可以拿到别的线程上读。
 */
class LinkLog(private val keep: Int = LOG_KEEP) {
    private var entries = arrayOfNulls<LogEntry>(2 * keep)
    private var end = 0

    fun add(entry: LogEntry): List<LogEntry> {
        if (end == entries.size) {
            val next = arrayOfNulls<LogEntry>(2 * keep)
            entries.copyInto(next, 0, end - (keep - 1), end)
            entries = next
            end = keep - 1
        }
        entries[end++] = entry
        return Part(entries, maxOf(0, end - keep), end)
    }

    private class Part(private val entries: Array<LogEntry?>, private val from: Int, to: Int) : AbstractList<LogEntry>(), RandomAccess {
        override val size: Int = to - from

        override fun get(index: Int): LogEntry {
            if (index !in 0 until size) throw IndexOutOfBoundsException("$index / $size")
            return checkNotNull(entries[from + index])
        }
    }
}

// ── 页面状态 ──

enum class SubState { OFF, STARTING, ON }

/**
 * 一个特征在页面上的状态。
 *
 * @property view [value] 的写法，收到时算好。
 * @property trace 最近的数值，画曲线用；只有收到通知才加点。
 * @property label 设备自己起的名字（0x2901 描述符）。
 */
data class CharState(
    val value: BleBytes? = null,
    val view: ValueView? = null,
    val trace: List<Float> = emptyList(),
    val busy: OpKind? = null,
    val error: OpError? = null,
    val sub: SubState = SubState.OFF,
    val label: String? = null,
    val format: BleBytes? = null,
)

/**
 * 连接页的界面状态（纯数据，预览里直接构造）。
 *
 * @property attempted 这一页已经连过：之后蓝牙重新打开、回到前台都不自动连。
 * @property phy 当前的调制方式；还不知道为 null。
 */
data class LinkUiState(
    val present: Boolean = true,
    val bluetoothOn: Boolean = true,
    val name: String? = null,
    val phase: LinkPhase = LinkPhase.IDLE,
    val attempted: Boolean = false,
    val drop: LinkDrop? = null,
    val rssiDbm: Int? = null,
    val mtu: Int? = null,
    val phy: GattPhy? = null,
    val phyOptions: List<GattPhy> = listOf(GattPhy.LE_1M),
    val bond: GattBond = GattBond.NONE,
    val services: List<GattServiceInfo> = emptyList(),
    val order: List<CharKey> = emptyList(),
    val selected: CharKey? = null,
    val chars: Map<CharKey, CharState> = emptyMap(),
) {
    val connected: Boolean get() = phase == LinkPhase.CONNECTED

    fun info(key: CharKey): GattCharacteristicInfo? = services.getOrNull(key.service)?.characteristics?.getOrNull(key.characteristic)

    fun charState(key: CharKey): CharState = chars[key] ?: CharState()

    /** 行里写的名称：设备自己起的、标准的，都没有写短号。 */
    fun title(key: CharKey): String {
        val info = info(key) ?: return ""
        return charState(key).label ?: characteristicName(info.uuid) ?: briefId(info.uuid)
    }
}

/** 0x2901 用户描述、0x2904 显示格式。 */
val USER_DESCRIPTION: UUID = uuid16(0x2901)
val PRESENTATION_FORMAT: UUID = uuid16(0x2904)
