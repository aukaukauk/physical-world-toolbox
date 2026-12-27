package dev.toolbox.feature.csranging

import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.bleUuid16
import dev.toolbox.core.source.bluetooth.macTail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlin.math.roundToInt

/*
 * 蓝牙测距（Channel Sounding）的纯逻辑：本机能不能测、候选对端、测距会话的阶段归约、页面显示哪一块。
 * 不碰 Android 的类，单元测试覆盖；系统接口都关在 CsRanger 里。
 */

/** 系统从 Android 16（API 36）起才有 `android.ranging`。 */
const val CS_MIN_SDK = 36

/**
 * 本应用响应方广播里带的服务 UUID：发起方靠它在扫描结果里认出「打开了这一页的另一台」。
 * 只是个标记，没有对应的 GATT 服务；测距服务（RAS）由系统蓝牙栈自己提供。
 */
const val CS_MARKER_UUID = "e7fabd9c-c275-46e8-8281-d5d7e7d4ff86"

/** 蓝牙测距服务（Ranging Service，RAS，0x185B）。开发板一类的 Channel Sounding 反射器广播它。 */
val RAS_SERVICE_UUID: String = bleUuid16(0x185B)

/** 候选列表最多列几台。 */
const val CS_CANDIDATE_LIMIT = 20

/** 测距中超过这么久没有新读数算对端丢失：3 秒。 */
const val CS_PEER_LOST_NANOS = 3_000_000_000L

/** 等配对结果的上限：30 秒。系统配对框要两台手机上都点，给够时间。 */
const val CS_BOND_TIMEOUT_MILLIS = 30_000L

/*
 * 系统常量的数值，纯文件里不 import Android：
 * `RangingCapabilities.NOT_SUPPORTED / DISABLED_USER / DISABLED_REGULATORY / ENABLED / DISABLED_USER_RESTRICTIONS`、
 * `RangingSession.Callback.REASON_*`、`RangingMeasurement.CONFIDENCE_*`。
 */
private const val AVAILABILITY_NOT_SUPPORTED = 0
private const val AVAILABILITY_DISABLED_USER = 1
private const val AVAILABILITY_ENABLED = 3

/** 注册能力回调时系统抛了异常：当「暂时不让用」处理，页面给「重试」。 */
const val CS_AVAILABILITY_ERROR = -1

const val CS_REASON_UNKNOWN = 0
const val CS_REASON_LOCAL_REQUEST = 1
const val CS_REASON_REMOTE_REQUEST = 2
const val CS_REASON_UNSUPPORTED = 3
const val CS_REASON_SYSTEM_POLICY = 4
const val CS_REASON_NO_PEERS_FOUND = 5

/** 本机能不能测，按顺序排查。 */
enum class CsSupport {
    /** 系统低于 Android 16，没有测距接口。 */
    TOO_OLD,

    /** 蓝牙芯片不支持 Channel Sounding（没有这个系统特性，或测距服务说不支持）。 */
    NO_HARDWARE,

    /** 正在问系统测距服务（等权限、等能力回调）。 */
    CHECKING,

    /** 系统说用户把它关了（实际就是蓝牙关着）。 */
    BLUETOOTH_OFF,

    /** 系统暂时不让用：地区限制或设备策略。 */
    UNAVAILABLE,
    READY,
}

/** 系统版本和硬件特性决定的初值。不够的两种情况不申请权限、不碰测距接口。 */
fun csSupport(sdkInt: Int, hasFeature: Boolean): CsSupport = when {
    sdkInt < CS_MIN_SDK -> CsSupport.TOO_OLD
    !hasFeature -> CsSupport.NO_HARDWARE
    else -> CsSupport.CHECKING
}

/** 测距服务报的 Channel Sounding 可用性（`technologyAvailability[BLE_CS]`）→ 本机状态。没有这一项算不支持。 */
fun csAvailability(value: Int?): CsSupport = when (value) {
    AVAILABILITY_ENABLED -> CsSupport.READY
    AVAILABILITY_DISABLED_USER -> CsSupport.BLUETOOTH_OFF
    null, AVAILABILITY_NOT_SUPPORTED -> CsSupport.NO_HARDWARE
    else -> CsSupport.UNAVAILABLE
}

/** 本机扮演的角色。发起方扫描、连接、配对、测距，距离只给它；响应方只发可连接的广播。 */
enum class CsRole { INITIATOR, RESPONDER }

/**
 * 一台可能的对端。
 *
 * @property address 完整地址，只用来连接和当键，屏幕上只显示 [tail]。
 * @property marked 广播里带本应用的标记（另一台手机开着这一页的「响应方」）。
 */
data class CsCandidate(
    val address: String,
    val name: String?,
    val tail: String,
    val rssiDbm: Int,
    val marked: Boolean,
)

/**
 * 扫描结果 → 候选对端：只留可连接、广播里有本应用标记或测距服务（0x185B）的；
 * 带标记的在前（哪怕信号弱），各自按信号从强到弱；最多 [limit] 台。
 */
fun csCandidates(devices: List<BleDevice>, limit: Int = CS_CANDIDATE_LIMIT): List<CsCandidate> =
    devices.asSequence()
        .filter { it.connectable }
        .mapNotNull { d ->
            val uuids = d.advertising?.serviceUuids.orEmpty().map { it.lowercase() }
            val marked = CS_MARKER_UUID in uuids
            if (!marked && RAS_SERVICE_UUID !in uuids) return@mapNotNull null
            d to marked
        }
        .sortedWith(
            compareByDescending<Pair<BleDevice, Boolean>> { it.second }
                .thenByDescending { it.first.rssiDbm }
                .thenBy { it.first.address },
        )
        .take(limit)
        .map { (d, marked) -> CsCandidate(d.address, d.name, macTail(d.address), d.rssiDbm.roundToInt(), marked) }
        .toList()

/** 候选列表为空时说哪一种原因。 */
enum class CsEmptyReason {
    /** 还没点「找对端」。 */
    NOT_STARTED,

    /** 正在开始扫描。 */
    STARTING,

    /** 正在扫，还没收到带标记的广播。 */
    SCANNING,

    /** 系统限制 30 秒内最多开始 5 次扫描。 */
    THROTTLED,

    /** 系统没能开始扫描。 */
    FAILED,

    /** 这个系统版本扫描要开定位（Android 16 起不会出现，留着防万一）。 */
    BLOCKED,

    /** 已经点了一台，扫描停了，正在连接、配对或测距：说当前对端是哪台。 */
    PICKED,
}

/** 候选列表为空的原因；有候选时为 null。 */
fun csEmptyReason(phase: CsPhase, scan: BleScanState?, candidates: List<CsCandidate>): CsEmptyReason? = when {
    candidates.isNotEmpty() -> null
    phase == CsPhase.CONNECTING || phase == CsPhase.BONDING || phase.ranging -> CsEmptyReason.PICKED
    phase != CsPhase.SCANNING -> CsEmptyReason.NOT_STARTED
    scan == BleScanState.WAITING -> CsEmptyReason.THROTTLED
    scan == BleScanState.FAILED -> CsEmptyReason.FAILED
    scan == BleScanState.LOCATION_OFF -> CsEmptyReason.BLOCKED
    scan == BleScanState.SCANNING -> CsEmptyReason.SCANNING
    else -> CsEmptyReason.STARTING
}

/** 一次测距读数。 */
data class CsReading(
    /** 距离（m）；这一条没有距离时为 null。 */
    val meters: Double?,
    /** 置信度：0 低、1 中、2 高；没有时为 null。 */
    val confidence: Int?,
    /** 收到的时刻（`SystemClock.elapsedRealtimeNanos()` 基准）。 */
    val receivedNanos: Long,
)

/** 置信度的三档。 */
enum class CsConfidence { LOW, MEDIUM, HIGH }

/** `RangingMeasurement.CONFIDENCE_*` → 三档；不认识的为 null。 */
fun csConfidence(value: Int?): CsConfidence? = when (value) {
    0 -> CsConfidence.LOW
    1 -> CsConfidence.MEDIUM
    2 -> CsConfidence.HIGH
    else -> null
}

/** 测距服务、连接和配对报来的事（CsRanger 发出，ViewModel 交给 [CsSession]）。 */
sealed interface CsEvent {
    /** 测距服务报的 Channel Sounding 可用性；拿不到测距服务时为 null。 */
    data class Availability(val value: Int?) : CsEvent

    /** `onOpened`：会话建好了。 */
    data object Opened : CsEvent

    /** `onStarted`：系统开始和这台对端测距（不等对端回应就报）。 */
    data object Started : CsEvent

    /** `onResults`：一条读数。 */
    data class Result(val reading: CsReading) : CsEvent

    /** `onStopped`：系统停了和这台对端的测距，会话还在。 */
    data object Stopped : CsEvent

    /** `onOpenFailed(reason)`。 */
    data class OpenFailed(val reason: Int) : CsEvent

    /** `onClosed(reason)`。 */
    data class Closed(val reason: Int) : CsEvent
}

/** 连接加配对的结果。 */
enum class BondResult {
    BONDED,

    /** GATT 没连上（超时、对方断开、地址不对）。 */
    CONNECT_FAILED,

    /** 配对被拒（状态从「正在配对」回到「未配对」）。 */
    REJECTED,

    /** 30 秒没有配对结果。 */
    TIMEOUT,

    /** 系统没能发起配对。 */
    FAILED,

    /** 权限中途被收回。 */
    NO_PERMISSION,
}

/**
 * 系统测距服务、GATT 连接和配对的那一侧。实现见 CsRanger（只在 Android 16 起建）；测试里换假的。
 * 所有方法在主线程上调，调用方先取得权限。
 */
interface CsPort {
    /** 可用性和测距回调，在主线程上发出。 */
    val events: Flow<CsEvent>

    /** 开始听测距服务的能力（会先报一次当前的可用性）。 */
    fun watchAvailability()

    /** 不再听。 */
    fun unwatchAvailability()

    /**
     * 连上 [address] 并配好对；连上时调一次 [onConnected]。没连上（包括超时）作为结果返回，
     * 只有被取消才抛出；取消时释放连接。
     */
    suspend fun connectAndBond(address: String, onConnected: () -> Unit): BondResult

    /** 在已连接、已配对的这台上开测距会话；系统拒绝时返回 false。 */
    fun startRanging(address: String): Boolean

    /** 停测距、关会话、断开连接。可以重复调用。 */
    fun stop()
}

/** 会话进行到哪一步。 */
enum class CsPhase {
    IDLE,

    /** 发起方：在扫描，等用户在列表里点一台。 */
    SCANNING,

    /** 发起方：正在建立 GATT 连接。 */
    CONNECTING,

    /** 发起方：等两台的系统配对框。 */
    BONDING,

    /** 发起方：已连上、已配对，测距会话开了，还没有读数。 */
    STARTING,
    RANGING,

    /** 测距中超过 3 秒没有新读数，或系统报停了这台对端；会话还在，读数回来就恢复。 */
    PEER_LOST,

    /** 响应方：在发可连接的广播，等发起方来连。 */
    ADVERTISING,

    /** 这一轮失败，见 [CsSession.failure]。 */
    FAILED,
    ;

    /** 占着蓝牙（扫描、连接、广播或测距）。 */
    val running: Boolean get() = this != IDLE && this != FAILED

    /** 测距会话已经开了。 */
    val ranging: Boolean get() = this == STARTING || this == RANGING || this == PEER_LOST
}

/** 这一轮为什么失败。 */
enum class CsFailure {
    CONNECT_FAILED,
    BOND_REJECTED,
    BOND_TIMEOUT,
    BOND_FAILED,

    /** 系统没能建立测距会话（`createRangingSession` 返回 null 或抛异常）。 */
    SESSION_UNAVAILABLE,

    /** 权限中途被收回。 */
    NO_PERMISSION,

    /** 对端结束了测距（原因 2）。 */
    REMOTE_ENDED,

    /** 对端或本机不支持这组参数（原因 3）。 */
    UNSUPPORTED,

    /** 系统停的：蓝牙关了、飞行模式、省电（原因 4）。 */
    SYSTEM_POLICY,

    /** 没找到对端（原因 5）。 */
    NO_PEERS,

    /** 原因未知（原因 0 和不认识的）。 */
    UNKNOWN,

    /** 响应方：广播没发出去，见 [CsSession.advertiseFailure]。 */
    ADVERTISE_FAILED,
}

/** `onOpenFailed` / `onClosed` 的原因 → 失败；本机自己停的（原因 1）不算失败，为 null。 */
fun csFailureOf(reason: Int): CsFailure? = when (reason) {
    CS_REASON_LOCAL_REQUEST -> null
    CS_REASON_REMOTE_REQUEST -> CsFailure.REMOTE_ENDED
    CS_REASON_UNSUPPORTED -> CsFailure.UNSUPPORTED
    CS_REASON_SYSTEM_POLICY -> CsFailure.SYSTEM_POLICY
    CS_REASON_NO_PEERS_FOUND -> CsFailure.NO_PEERS
    else -> CsFailure.UNKNOWN
}

/**
 * GATT 连接这一步抛出的异常算哪种结果；返回 null 表示真被取消了（点了停止、离开页面），调用方原样往外抛。
 * GATT 请求超时抛的 [TimeoutCancellationException] 也是 [CancellationException]，要先挑出来算没连上，
 * 不然连接协程会像被取消一样悄悄结束，阶段停在「正在连接」。
 */
fun connectFailureOf(failure: Exception): BondResult? = when (failure) {
    is TimeoutCancellationException -> BondResult.CONNECT_FAILED
    is CancellationException -> null
    is SecurityException -> BondResult.NO_PERMISSION
    else -> BondResult.CONNECT_FAILED
}

/** 连接配对没成 → 失败。 */
fun BondResult.failure(): CsFailure? = when (this) {
    BondResult.BONDED -> null
    BondResult.CONNECT_FAILED -> CsFailure.CONNECT_FAILED
    BondResult.REJECTED -> CsFailure.BOND_REJECTED
    BondResult.TIMEOUT -> CsFailure.BOND_TIMEOUT
    BondResult.FAILED -> CsFailure.BOND_FAILED
    BondResult.NO_PERMISSION -> CsFailure.NO_PERMISSION
}

/**
 * 测距会话的阶段归约（纯数据）：发起方 `IDLE → SCANNING → CONNECTING → BONDING → STARTING → RANGING ⇄ PEER_LOST`，
 * 响应方 `IDLE → ADVERTISING`；任一步失败到 [CsPhase.FAILED]，停止回 [CsPhase.IDLE]。
 * 最后一次读数在停止、失败、对端丢失以后都留着。不在对应阶段收到的事一律不理（停掉以后才到的旧回调）。
 *
 * @property peer 发起方点的那台的地址。
 */
data class CsSession(
    val phase: CsPhase = CsPhase.IDLE,
    val failure: CsFailure? = null,
    val advertiseFailure: AdvertiseFailure? = null,
    val peer: String? = null,
    val reading: CsReading? = null,
) {
    /** 发起方点「找对端」。 */
    fun startScan(): CsSession =
        if (phase.running) this else CsSession(phase = CsPhase.SCANNING, reading = reading)

    /** 发起方在列表里点了一台。 */
    fun pick(address: String): CsSession =
        if (phase != CsPhase.SCANNING) this else copy(phase = CsPhase.CONNECTING, peer = address)

    /** GATT 连上了，开始配对。 */
    fun connected(): CsSession = if (phase != CsPhase.CONNECTING) this else copy(phase = CsPhase.BONDING)

    /** 连接加配对有了结果：成了就开测距会话，否则失败。 */
    fun bonded(result: BondResult): CsSession {
        if (phase != CsPhase.CONNECTING && phase != CsPhase.BONDING) return this
        val failure = result.failure() ?: return copy(phase = CsPhase.STARTING)
        return fail(failure)
    }

    /** 发起方开会话时系统就拒绝了。 */
    fun sessionUnavailable(): CsSession = if (phase != CsPhase.STARTING) this else fail(CsFailure.SESSION_UNAVAILABLE)

    /** 测距服务的回调。 */
    fun on(event: CsEvent): CsSession {
        if (!phase.ranging) return this
        return when (event) {
            // 系统一调蓝牙栈就报开始，不等对端；第一条读数才算测上了
            is CsEvent.Availability, CsEvent.Opened, CsEvent.Started -> this
            is CsEvent.Result -> copy(phase = CsPhase.RANGING, reading = event.reading)
            CsEvent.Stopped -> if (phase == CsPhase.RANGING) copy(phase = CsPhase.PEER_LOST) else this
            is CsEvent.OpenFailed -> ended(event.reason)
            is CsEvent.Closed -> ended(event.reason)
        }
    }

    /** 定时检查：测距中太久没有新读数算对端丢失。 */
    fun tick(nowNanos: Long): CsSession {
        if (phase != CsPhase.RANGING) return this
        val last = reading?.receivedNanos ?: return this
        return if (nowNanos - last > CS_PEER_LOST_NANOS) copy(phase = CsPhase.PEER_LOST) else this
    }

    /** 响应方点「开始」：交给广播器。 */
    fun advertise(): CsSession =
        if (phase.running) this else CsSession(phase = CsPhase.ADVERTISING, reading = reading)

    /**
     * 响应方的广播器状态变了：只有没发出去才算失败。
     * 发起方一连上，有的机型会暂停这组可连接广播（[AdvertiserState.Paused]），这正是配对和测距的时候，照常算在进行中。
     */
    fun onAdvertiser(state: AdvertiserState): CsSession {
        if (phase != CsPhase.ADVERTISING || state !is AdvertiserState.Failed) return this
        return copy(phase = CsPhase.FAILED, failure = CsFailure.ADVERTISE_FAILED, advertiseFailure = state.reason)
    }

    /** 这一步失败了。 */
    fun fail(failure: CsFailure): CsSession =
        if (!phase.running) this else copy(phase = CsPhase.FAILED, failure = failure)

    /** 用户停止、离开页面、蓝牙被关：回到未开始，留着最后一次读数。 */
    fun stop(): CsSession = CsSession(reading = reading)

    private fun ended(reason: Int): CsSession = when (val failure = csFailureOf(reason)) {
        null -> stop()
        else -> fail(failure)
    }
}

/**
 * 蓝牙测距的界面状态（纯数据）。
 *
 * @property bluetoothOn 系统蓝牙开关（每秒查一次）。
 * @property scan 扫描数据源的状态；发起方没在找对端时为 null。
 * @property peerName 点的那台的名称；没有名称、还没点为 null。
 * @property ageNanos 距最近一次读数多久。
 * @property rateHz 最近 2 秒的实测刷新率。
 */
data class CsUiState(
    val support: CsSupport = CsSupport.CHECKING,
    val bluetoothOn: Boolean = true,
    val role: CsRole = CsRole.INITIATOR,
    val session: CsSession = CsSession(),
    val scan: BleScanState? = null,
    val scanFailure: Int? = null,
    val candidates: List<CsCandidate> = emptyList(),
    val peerName: String? = null,
    val ageNanos: Long? = null,
    val rateHz: Double? = null,
) {
    val phase: CsPhase get() = session.phase
    val running: Boolean get() = session.phase.running

    /** 能点开始：本机可以测、蓝牙开着。 */
    val canStart: Boolean get() = support == CsSupport.READY && bluetoothOn
}

/** 信号强度的文字：负号用「−」。 */
fun csSignedDbm(value: Int): String = if (value < 0) "−${-value}" else value.toString()

/** 读数区下面放哪一种：选对端的列表、读数，或者什么都没有（响应方不出读数）。 */
enum class CsBelow { CANDIDATES, READINGS, NONE }

fun csBelow(state: CsUiState): CsBelow = when {
    state.role == CsRole.RESPONDER -> CsBelow.NONE
    state.phase == CsPhase.SCANNING -> CsBelow.CANDIDATES
    else -> CsBelow.READINGS
}

/** 数字的位置现在该不该写进行到哪一步：连上、测出第一个数之前，还有做响应方的时候。上一轮的旧读数这时不写。 */
val CsPhase.showsStep: Boolean
    get() = when (this) {
        CsPhase.SCANNING, CsPhase.CONNECTING, CsPhase.BONDING, CsPhase.STARTING, CsPhase.ADVERTISING -> true
        CsPhase.IDLE, CsPhase.RANGING, CsPhase.PEER_LOST, CsPhase.FAILED -> false
    }

/** 主读数区放哪一块。 */
enum class CsPanel { TOO_OLD, NO_HARDWARE, PROMPT, BLUETOOTH_OFF, UNAVAILABLE, READING }

/**
 * 主读数区放哪一块。
 *
 * @param permissionReady 权限闸门放行了没有；系统版本太低或没有硬件时不建闸门，为 null。
 */
fun csPanel(state: CsUiState, permissionReady: Boolean?): CsPanel = when {
    state.support == CsSupport.TOO_OLD -> CsPanel.TOO_OLD
    state.support == CsSupport.NO_HARDWARE -> CsPanel.NO_HARDWARE
    permissionReady != true -> CsPanel.PROMPT
    !state.bluetoothOn || state.support == CsSupport.BLUETOOTH_OFF -> CsPanel.BLUETOOTH_OFF
    state.support == CsSupport.UNAVAILABLE -> CsPanel.UNAVAILABLE
    else -> CsPanel.READING
}

/** 主按钮能不能点：进行中总能点「停止」；否则要权限、本机可用、蓝牙开着。 */
fun csToggleEnabled(state: CsUiState, permissionReady: Boolean?): Boolean =
    state.running || (permissionReady == true && state.canStart)
