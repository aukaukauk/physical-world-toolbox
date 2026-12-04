package dev.toolbox.feature.gatt

import dev.toolbox.core.gatt.GattCharacteristicInfo
import dev.toolbox.core.gatt.GattConnectionState
import dev.toolbox.core.gatt.GattField
import dev.toolbox.core.gatt.GattNames
import dev.toolbox.core.gatt.GattServiceInfo
import dev.toolbox.core.gatt.GattStatusException
import dev.toolbox.core.gatt.parseCharacteristic
import dev.toolbox.core.gatt.rawViews
import dev.toolbox.core.gatt.shortOrNull
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.macTail
import dev.toolbox.ui.haptics.HapticKind
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlin.math.roundToInt

/*
 * GATT 浏览器的纯逻辑：名称、属性、树的行、值的几种看法、写入输入的校验、失败原因、通知记录、选设备列表。
 * 不碰 Android 的类，单元测试覆盖。
 */

// ── 页面状态 ──

/** 页面处在哪一步：选设备（从目录进来）或连着某一台（选好了，或从蓝牙扫描页带地址进来）。 */
enum class GattStage { PICK, DEVICE }

/** 连接走到哪一步。 */
enum class LinkPhase { IDLE, CONNECTING, DISCOVERING, CONNECTED, DISCONNECTED, FAILED }

/** 断开或没连上的原因。 */
enum class DropKind { USER, BACKGROUND, REMOTE, OUT_OF_RANGE, LOCAL, TIMEOUT, NOT_ESTABLISHED, BLUETOOTH_OFF, NO_PERMISSION, SYSTEM, OTHER }

/** @property code 系统给的状态码；@property detail 没有更具体分类时的原因文字（来自 `GattClient`）。 */
data class LinkDrop(val kind: DropKind, val code: Int? = null, val detail: String? = null)

/**
 * 连接状态从 [from] 变到 [to] 时出哪种触感：连上了（服务也发现完了）出「确认」；没连上、连着的时候掉了出「拒绝」。
 * 用户自己断开的、退到后台被断开的不出。
 */
fun linkHaptic(from: LinkPhase, to: LinkPhase, drop: LinkDrop?): HapticKind? = when {
    from == to -> null
    to == LinkPhase.CONNECTED -> HapticKind.CONFIRM
    to == LinkPhase.FAILED || to == LinkPhase.DISCONNECTED -> when (drop?.kind) {
        null, DropKind.USER, DropKind.BACKGROUND -> null
        else -> HapticKind.REJECT
    }
    else -> null
}

/** 服务列表里一个特征：第几个服务的第几个特征（同一 UUID 可能有多个实例，下标才唯一）。 */
data class CharKey(val service: Int, val characteristic: Int)

enum class SubState { OFF, STARTING, ON }

enum class OpKind { READ, WRITE, SUBSCRIBE }

/** 一次读到或收到的值。[atMillis] 是墙上时间，只用来显示。 */
class ValueSample(val bytes: ByteArray, val atMillis: Long, val notified: Boolean)

/** 通知记录的一条。[id] 只用作列表的键。 */
class LogEntry(val id: Long, val atMillis: Long, val bytes: ByteArray)

/** 上一次写入的结果。 */
data class WriteDone(val size: Int, val withResponse: Boolean, val atMillis: Long, val hex: String)

/** 一个描述符读到的值或失败原因。 */
data class DescriptorState(val busy: Boolean = false, val value: ValueSample? = null, val error: OpError? = null)

/**
 * 一个特征在页面上的状态。
 *
 * @property value 最近一次读到或通知来的值。
 * @property busy 正在进行的读或写（同一个特征同时只发一个）。
 * @property error 最近一次操作的失败原因，[errorOp] 是哪种操作。
 * @property log 最近的通知，新的在前，最多 [LOG_KEEP] 条。
 */
data class CharState(
    val value: ValueSample? = null,
    val busy: OpKind? = null,
    val error: OpError? = null,
    val errorOp: OpKind? = null,
    val sub: SubState = SubState.OFF,
    val log: List<LogEntry> = emptyList(),
    val lastWrite: WriteDone? = null,
    val descriptors: Map<UUID, DescriptorState> = emptyMap(),
)

/**
 * 选设备列表里的一台：只列可连接的。
 */
data class PickRow(val address: String, val name: String?, val tail: String, val rssiDbm: Int)

/**
 * GATT 浏览器的界面状态（纯数据，预览里直接构造）。
 *
 * @property present 本机有低功耗蓝牙。
 * @property bluetoothOn 蓝牙开关（每秒查一次）。
 * @property fromPicker 这台设备是在本页的选设备列表里点的：返回键先断开回到列表。
 * @property attempted 这一页已经发起过连接（之后蓝牙重新打开、回到前台都不自动连）。
 */
data class GattUiState(
    val present: Boolean = true,
    val bluetoothOn: Boolean = true,
    val stage: GattStage = GattStage.PICK,
    val fromPicker: Boolean = false,
    val scan: BleScanState? = null,
    val scanRunning: Boolean = true,
    val scanFailure: Int? = null,
    val candidates: List<PickRow> = emptyList(),
    val candidatesCapped: Boolean = false,
    val address: String? = null,
    val name: String? = null,
    val link: LinkPhase = LinkPhase.IDLE,
    val attempted: Boolean = false,
    val drop: LinkDrop? = null,
    val rssiDbm: Int? = null,
    val mtu: Int? = null,
    val services: List<GattServiceInfo> = emptyList(),
    val expanded: Set<Int> = emptySet(),
    val selected: CharKey? = null,
    val chars: Map<CharKey, CharState> = emptyMap(),
) {
    val characteristicCount: Int get() = services.sumOf { it.characteristics.size }

    fun info(key: CharKey): GattCharacteristicInfo? =
        services.getOrNull(key.service)?.characteristics?.getOrNull(key.characteristic)

    fun charState(key: CharKey): CharState = chars[key] ?: CharState()

    val linkActive: Boolean get() = link == LinkPhase.CONNECTING || link == LinkPhase.DISCOVERING || link == LinkPhase.CONNECTED
}

// ── 名称 ──

enum class AttrKind { SERVICE, CHARACTERISTIC, DESCRIPTOR }

/**
 * 一个 UUID 在界面上怎么写。
 *
 * @property title 收录的名称（有中文用中文，否则英文）；没收录为 null，界面写「未收录的…」或「自定义…」。
 * @property id 标准 UUID 写短号「0x2A19」，其余写完整 UUID（大写）。
 * @property custom 不在蓝牙基础 UUID 上的 128 位 UUID：厂商自己定义的。
 */
data class AttrName(val title: String?, val id: String, val custom: Boolean)

fun shortId(uuid: UUID): String = uuid.shortOrNull()?.let { "0x%04X".format(Locale.ROOT, it) } ?: uuid.toString().uppercase(Locale.ROOT)

fun attrName(uuid: UUID, kind: AttrKind): AttrName {
    val known = when (kind) {
        AttrKind.SERVICE -> GattNames.service(uuid)
        AttrKind.CHARACTERISTIC -> GattNames.characteristic(uuid)
        AttrKind.DESCRIPTOR -> GattNames.descriptor(uuid)
    }
    return AttrName(known?.let { it.chinese ?: it.english }, shortId(uuid), uuid.shortOrNull() == null)
}

// ── 属性 ──

enum class CharProp { READ, WRITE, WRITE_NO_RESPONSE, NOTIFY, INDICATE }

fun charProps(info: GattCharacteristicInfo): List<CharProp> = buildList {
    if (info.canRead) add(CharProp.READ)
    if (info.canWrite) add(CharProp.WRITE)
    if (info.canWriteNoResponse) add(CharProp.WRITE_NO_RESPONSE)
    if (info.canNotify) add(CharProp.NOTIFY)
    if (info.canIndicate) add(CharProp.INDICATE)
}

val GattCharacteristicInfo.canSubscribe: Boolean get() = canNotify || canIndicate
val GattCharacteristicInfo.canAnyWrite: Boolean get() = canWrite || canWriteNoResponse

// ── 树 ──

/** 特征总数不超过这么多时默认全部展开；多了只列服务，用户点开要看的。 */
const val AUTO_EXPAND_LIMIT = 24

fun defaultExpanded(services: List<GattServiceInfo>): Set<Int> =
    if (services.sumOf { it.characteristics.size } <= AUTO_EXPAND_LIMIT) services.indices.toSet() else emptySet()

/** 服务与特征卡片里的一行。[key] 在整棵树里唯一，用作列表项的键。 */
sealed interface TreeRow {
    val key: String

    data class Service(val index: Int, val uuid: UUID, val name: AttrName, val primary: Boolean, val count: Int, val expanded: Boolean) : TreeRow {
        override val key: String get() = "s$index"
    }

    data class Characteristic(val charKey: CharKey, val info: GattCharacteristicInfo, val name: AttrName, val props: List<CharProp>) : TreeRow {
        override val key: String get() = "c${charKey.service}.${charKey.characteristic}"
    }
}

/** 一个服务的行和它全部特征的行（收起的服务也带着特征，页面收起时要把它们收回去）。 */
data class ServiceGroup(val service: TreeRow.Service, val characteristics: List<TreeRow.Characteristic>)

/** 按服务顺序，每个服务一组。 */
fun serviceGroups(services: List<GattServiceInfo>, expanded: Set<Int>): List<ServiceGroup> = services.mapIndexed { si, service ->
    ServiceGroup(
        service = TreeRow.Service(si, service.uuid, attrName(service.uuid, AttrKind.SERVICE), service.primary, service.characteristics.size, si in expanded),
        characteristics = service.characteristics.mapIndexed { ci, ch ->
            TreeRow.Characteristic(CharKey(si, ci), ch, attrName(ch.uuid, AttrKind.CHARACTERISTIC), charProps(ch))
        },
    )
}

/** 按服务顺序摊平：服务一行，展开的服务下面是它的特征。 */
fun treeRows(services: List<GattServiceInfo>, expanded: Set<Int>): List<TreeRow> =
    serviceGroups(services, expanded).flatMap { g -> listOf(g.service) + if (g.service.expanded) g.characteristics else emptyList() }

// ── 值的看法 ──

/** 数字前面的负号写成「−」（U+2212）；不是数字的（「TH-03」这类文字）原样。 */
fun displayNumber(text: String): String =
    if (text.length >= 2 && text[0] == '-' && (text[1].isDigit() || text[1] == '.')) "−" + text.substring(1) else text

/** 十六进制，字节间空格，大写。超过 [maxBytes] 字节时截断加「…」。 */
fun hexText(bytes: ByteArray, maxBytes: Int = Int.MAX_VALUE): String {
    val shown = if (bytes.size > maxBytes) bytes.copyOf(maxBytes) else bytes
    val hex = shown.joinToString(" ") { "%02X".format(Locale.ROOT, it.toInt() and 0xff) }
    return if (bytes.size > maxBytes) "$hex …" else hex
}

/**
 * 一个值在页面上的写法。
 *
 * @property primary 主读数：认得的特征是第一个解析字段（电量 87、心率 72），否则是十六进制（最多 [PRIMARY_HEX_BYTES] 字节）；空值为空串。
 * @property unit [primary] 的单位，没有为 null。
 * @property label [primary] 是什么（「电量」）；没解析时为 null。
 * @property parsed 按规范解析出的全部字段（数字的负号已换成「−」）；不认得或格式不对时为 null。
 * @property raw 原始值的几种看法：十六进制、UTF-8 文字、整数、float32（[rawViews]）。
 */
data class ValueView(
    val primary: String,
    val unit: String?,
    val label: String?,
    val parsed: List<GattField>?,
    val raw: List<GattField>,
)

const val PRIMARY_HEX_BYTES = 8

fun valueView(uuid: UUID, bytes: ByteArray): ValueView {
    val parsed = parseCharacteristic(uuid, bytes)?.takeIf { it.isNotEmpty() }?.map { it.copy(value = displayNumber(it.value)) }
    val raw = rawViews(bytes).map { it.copy(value = displayNumber(it.value)) }
    val first = parsed?.first()
    return if (first != null) {
        ValueView(first.value, first.unit, first.label, parsed, raw)
    } else {
        ValueView(hexText(bytes, PRIMARY_HEX_BYTES), null, null, null, raw)
    }
}

/** 树里一行右边的短值：解析值加单位，否则十六进制前几个字节。 */
fun shortValue(view: ValueView, bytes: ByteArray): String = when {
    view.parsed == null -> hexText(bytes, SHORT_HEX_BYTES)
    view.unit == null -> view.primary
    else -> "${view.primary} ${view.unit}"
}

private const val SHORT_HEX_BYTES = 4

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
private val CLOCK_MILLIS = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT)

/** 时刻：「14:03:07」，[millis] 为 true 时带毫秒（通知记录）。 */
fun clockText(atMillis: Long, millis: Boolean = false, zone: ZoneId = ZoneId.systemDefault()): String =
    (if (millis) CLOCK_MILLIS else CLOCK).format(Instant.ofEpochMilli(atMillis).atZone(zone))

/** 通知记录最多保留这么多条。 */
const val LOG_KEEP = 30

/** 加一条通知，新的在前，超出 [keep] 的丢掉最旧的。 */
fun appendLog(log: List<LogEntry>, entry: LogEntry, keep: Int = LOG_KEEP): List<LogEntry> {
    val out = ArrayList<LogEntry>(minOf(log.size + 1, keep))
    out.add(entry)
    for (e in log) {
        if (out.size >= keep) break
        out.add(e)
    }
    return out
}

/**
 * 通知大约多久来一次：最近几条（新的在前）相邻间隔的中位数，毫秒。少于 3 条时为 null。
 */
fun notifyIntervalMillis(log: List<LogEntry>, window: Int = 10): Long? {
    if (log.size < 3) return null
    val gaps = log.take(window).zipWithNext { newer, older -> newer.atMillis - older.atMillis }.filter { it >= 0 }.sorted()
    if (gaps.isEmpty()) return null
    return gaps[gaps.size / 2]
}

/** 秒数写一位小数（「2.0」），不到 0.1 秒写「0.1」以下的两位。 */
fun secondsText(millis: Long): String =
    if (millis >= 100) "%.1f".format(Locale.ROOT, millis / 1000.0) else "%.2f".format(Locale.ROOT, millis / 1000.0)

/** 有符号的整数，负号用「−」。 */
fun signed(value: Int): String = if (value < 0) "−${-value}" else value.toString()

// ── 写入 ──

enum class WriteFormat { HEX, TEXT }

/** 一个特征可选的写入方式。有应答在前。 */
fun writeTypes(info: GattCharacteristicInfo): List<Boolean> = buildList {
    if (info.canWrite) add(true)
    if (info.canWriteNoResponse) add(false)
}

/** 一个属性值最多 512 字节（Core Vol 3, Part F §3.2.9）。 */
const val MAX_ATTRIBUTE_BYTES = 512

/** 默认 MTU（没协商时）。 */
const val DEFAULT_MTU = 23

/** 单包能带的字节数：MTU − 3（操作码 1 字节 + 句柄 2 字节）。 */
fun singlePacketBytes(mtu: Int): Int = (mtu - 3).coerceIn(1, MAX_ATTRIBUTE_BYTES)

/** 写入输入的校验结果。 */
sealed interface WriteCheck {
    data object Empty : WriteCheck
    data class BadChar(val char: String) : WriteCheck
    data object OddDigits : WriteCheck

    /** @property mtuLimited 是无应答写的单包上限（MTU − 3），不是 512 字节的属性上限。 */
    data class TooLong(val size: Int, val limit: Int, val mtuLimited: Boolean) : WriteCheck

    /** @property split 有应答写超过单包：系统用分段写（Prepare / Execute Write），有的设备不支持。 */
    class Ok(val bytes: ByteArray, val split: Boolean) : WriteCheck
}

/**
 * 十六进制输入 → 字节。字节之间可以用空白、冒号、逗号、短横隔开，每段可以带「0x」前缀；
 * 全部数字连起来要是双数位。非法字符报第一个（[WriteCheck.BadChar]）。
 */
fun parseHex(text: String): WriteCheck {
    val digits = StringBuilder()
    for (token in text.split(Regex("[\\s:,\\-]+"))) {
        if (token.isEmpty()) continue
        val body = if (token.length > 2 && (token.startsWith("0x") || token.startsWith("0X"))) token.substring(2) else token
        var i = 0
        while (i < body.length) {
            val cp = body.codePointAt(i)
            val hex = cp in '0'.code..'9'.code || cp in 'a'.code..'f'.code || cp in 'A'.code..'F'.code
            if (!hex) return WriteCheck.BadChar(String(Character.toChars(cp)))
            digits.append(cp.toChar())
            i += Character.charCount(cp)
        }
    }
    if (digits.isEmpty()) return WriteCheck.Empty
    if (digits.length % 2 != 0) return WriteCheck.OddDigits
    val bytes = ByteArray(digits.length / 2) { i -> digits.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    return WriteCheck.Ok(bytes, split = false)
}

/**
 * 输入框的内容按格式转成字节，并按写入方式查长度：无应答写不能超过单包（MTU − 3），有应答写不能超过 512 字节，
 * 超过单包时标出会分段写。
 */
fun checkWrite(text: String, format: WriteFormat, mtu: Int, withResponse: Boolean): WriteCheck {
    val parsed = when (format) {
        WriteFormat.HEX -> parseHex(text)
        WriteFormat.TEXT -> if (text.isEmpty()) WriteCheck.Empty else WriteCheck.Ok(text.toByteArray(Charsets.UTF_8), false)
    }
    if (parsed !is WriteCheck.Ok) return parsed
    val size = parsed.bytes.size
    val packet = singlePacketBytes(mtu)
    return when {
        !withResponse && size > packet -> WriteCheck.TooLong(size, packet, mtuLimited = true)
        size > MAX_ATTRIBUTE_BYTES -> WriteCheck.TooLong(size, MAX_ATTRIBUTE_BYTES, mtuLimited = false)
        else -> WriteCheck.Ok(parsed.bytes, split = withResponse && size > packet)
    }
}

// ── 失败原因 ──

enum class OpFailure {
    NO_PERMISSION, NEEDS_PAIRING, NOT_AUTHORIZED, READ_NOT_PERMITTED, WRITE_NOT_PERMITTED,
    INVALID_LENGTH, NOT_SUPPORTED, STATUS, TIMEOUT, DISCONNECTED, OTHER,
}

data class OpError(val kind: OpFailure, val code: Int? = null, val detail: String? = null)

/**
 * 一次读、写、订阅失败的原因。[linkUp] 是失败之后连接还在不在：不在了且不是超时，一律算「连接已断开」。
 * ATT 错误码见 Core Vol 3, Part F §3.4.1.1。
 */
fun opError(failure: Throwable, linkUp: Boolean): OpError = when {
    failure is TimeoutCancellationException -> OpError(OpFailure.TIMEOUT)
    failure is SecurityException -> OpError(OpFailure.NO_PERMISSION)
    failure is GattStatusException -> statusError(failure.status)
    !linkUp -> OpError(OpFailure.DISCONNECTED)
    failure is CancellationException -> OpError(OpFailure.DISCONNECTED)
    failure is IllegalStateException -> OpError(OpFailure.DISCONNECTED)
    else -> OpError(OpFailure.OTHER, detail = failure.message)
}

fun statusError(status: Int): OpError = when (status) {
    0x02 -> OpError(OpFailure.READ_NOT_PERMITTED, status)
    0x03 -> OpError(OpFailure.WRITE_NOT_PERMITTED, status)
    0x05, 0x0f -> OpError(OpFailure.NEEDS_PAIRING, status)
    0x06 -> OpError(OpFailure.NOT_SUPPORTED, status)
    0x08 -> OpError(OpFailure.NOT_AUTHORIZED, status)
    0x0d -> OpError(OpFailure.INVALID_LENGTH, status)
    else -> OpError(OpFailure.STATUS, status)
}

/**
 * 连上之后掉线的原因：`onConnectionStateChange` 的状态码是 HCI 断开原因（Core Vol 1, Part F）。
 * 状态码为 null 时是 `GattClient` 自己释放的（服务变更、请求超时……），原因文字原样显示。
 */
fun linkLost(state: GattConnectionState.Disconnected): LinkDrop {
    val status = state.status ?: return LinkDrop(DropKind.OTHER, detail = state.reason)
    return dropForStatus(status)
}

fun dropForStatus(status: Int): LinkDrop = when (status) {
    0, 0x13 -> LinkDrop(DropKind.REMOTE, status)
    0x08 -> LinkDrop(DropKind.OUT_OF_RANGE, status)
    0x16 -> LinkDrop(DropKind.LOCAL, status)
    0x3e -> LinkDrop(DropKind.NOT_ESTABLISHED, status)
    // GATT_CONNECTION_TIMEOUT（Android 14 起）
    0x93 -> LinkDrop(DropKind.TIMEOUT, status)
    else -> LinkDrop(DropKind.SYSTEM, status)
}

/** 连接或发现服务没成功的原因。[state] 是失败那一刻 `GattClient` 的状态（带系统状态码时按状态码分）。 */
fun connectFailure(failure: Throwable, state: GattConnectionState): LinkDrop {
    if (failure is TimeoutCancellationException) return LinkDrop(DropKind.TIMEOUT)
    if (failure is SecurityException) return LinkDrop(DropKind.NO_PERMISSION)
    val disconnected = state as? GattConnectionState.Disconnected
    disconnected?.status?.let { return dropForStatus(it) }
    return LinkDrop(DropKind.OTHER, detail = disconnected?.reason ?: failure.message)
}

// ── 选设备 ──

/** 选设备列表最多列这么多台。 */
const val PICK_LIMIT = 40

/**
 * 只留可连接的设备，信号强的在前，最多 [limit] 台。第二项是有没有被截掉。
 *
 * @param signalOrder 带回差的信号顺序（蓝牙扫描页的 [dev.toolbox.feature.blescan.stableSignalOrder]）：
 *   信号差不多的几台不会每秒换位置。不在里面的设备排在后面、按现在的 RSSI；空的就直接按 RSSI 排。行上写的仍是真实 RSSI。
 */
fun pickRows(devices: List<BleDevice>, limit: Int = PICK_LIMIT, signalOrder: List<String> = emptyList()): Pair<List<PickRow>, Boolean> {
    val rank = HashMap<String, Int>(signalOrder.size * 2)
    signalOrder.forEachIndexed { i, a -> rank[a] = i }
    val connectable = devices.filter { it.connectable }
        .sortedWith(
            compareBy<BleDevice> { rank[it.address] ?: Int.MAX_VALUE }.thenByDescending { it.rssiDbm }.thenBy { it.address },
        )
    val rows = connectable.take(limit).map { PickRow(it.address, it.name, macTail(it.address), it.rssiDbm.roundToInt()) }
    return rows to (connectable.size > limit)
}
