package dev.toolbox.feature.blefinder

import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.macTail
import dev.toolbox.feature.blescan.BleIdentities
import dev.toolbox.feature.blescan.stableSignalOrder
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/*
 * 蓝牙寻物页面的状态和状态转换：选设备 ↔ 寻找、扫描快照 → 页面状态、提示的节拍循环。
 * 不碰 Android 的类，单元测试覆盖；ViewModel 只做接线。
 */

/** 页面在哪一步。 */
enum class FinderStage { PICK, SEEK }

/** 提示从哪里出来。顺序就是「提示方式」里选项的顺序，和节拍器一致。 */
enum class FinderMode(val sound: Boolean, val vibrate: Boolean) {
    SOUND(true, false),
    VIBRATION(false, true),
    BOTH(true, true),
}

/** 本机能用的提示方式：没有马达时去掉含振动的，没有扬声器时去掉含声音的；两样都没有时只留「声音」（选了也不响）。 */
fun availableModes(canVibrate: Boolean, canSound: Boolean): List<FinderMode> =
    FinderMode.entries.filter { (!it.vibrate || canVibrate) && (!it.sound || canSound) }.ifEmpty { listOf(FinderMode.SOUND) }

/** 默认的提示方式：能都用就都用，否则用能用的那一种。 */
fun defaultMode(canVibrate: Boolean, canSound: Boolean): FinderMode = availableModes(canVibrate, canSound).last()

/**
 * 选设备列表的一行。
 *
 * @property recognized 认出来的名称（广播翻译）、种类或厂商名；都没有为 null。
 */
data class FinderPickRow(val address: String, val name: String?, val tail: String, val recognized: String?, val rssiDbm: Int)

/** @param recognized [device] 认出来的名称（[BleIdentities]）。 */
fun finderPickRow(device: BleDevice, recognized: String?): FinderPickRow = FinderPickRow(
    address = device.address,
    name = device.name,
    tail = macTail(device.address),
    recognized = recognized,
    rssiDbm = device.rssiDbm.roundToInt(),
)

/**
 * 用户操作留下的状态。
 *
 * @property target 要找的设备的完整地址；null 时在选设备。
 * @property fromPicker 目标是在本页选的（返回键先回到选设备）；带地址进来的为 false。
 * @property scanning 选设备时扫描开着（「停止扫描」按下后为 false，列表停在那一刻）；寻找时总在扫描。
 * @property feedbackOn 提示开着（「暂停提示」按下后为 false）。
 */
data class FinderControls(
    val target: String? = null,
    val fromPicker: Boolean = false,
    val feedbackOn: Boolean = true,
    val mode: FinderMode = FinderMode.BOTH,
    val scanning: Boolean = true,
) {
    /** 寻找中、提示开着：要跑节拍循环。 */
    val wantsFeedback: Boolean get() = target != null && feedbackOn

    /** 要开声音输出。 */
    val wantsSound: Boolean get() = wantsFeedback && mode.sound
}

/** 选中一台（在本页的列表里点的）：开始找，提示打开。 */
fun FinderControls.picked(address: String): FinderControls = copy(target = address, fromPicker = true, feedbackOn = true, scanning = true)

/** 回到选设备。提示开关复位：下次选中时它不用再从关翻到开。 */
fun FinderControls.backToPick(): FinderControls = copy(target = null, fromPicker = false, feedbackOn = true, scanning = true)

/** 暂停提示（按钮、退到后台、离开页面）。选设备时没有提示，开关不动。 */
fun FinderControls.paused(): FinderControls = if (target == null) this else copy(feedbackOn = false)

/**
 * 节拍循环要不要跑：用户要提示，且权限到位（[active]）、扫描真的在进行。
 * 没过权限、蓝牙或定位被关、扫描在等额度或失败时不跑，声音输出也不开。
 */
fun feedbackLive(controls: FinderControls, active: Boolean, scan: BleScanState?): Boolean =
    controls.wantsFeedback && active && scan == BleScanState.SCANNING

/**
 * 声音输出要不要开着：节拍循环在跑、提示方式含声音，并且声音没有被系统停下后还在等用户操作（[held]）。
 *
 * 系统停下声音（耳机拔出、打不开等，见 [systemStop]）以后，扫描状态来回变（蓝牙关了又开、失败后自动重试）会让前两条
 * 再次成立；那时重开的话嗒声会改从扬声器出来。所以停下以后一直不开，等用户按暂停 / 继续、换提示方式或重新选设备。
 */
fun soundLive(controls: FinderControls, active: Boolean, scan: BleScanState?, held: Boolean = false): Boolean =
    feedbackLive(controls, active, scan) && controls.mode.sound && !held

/** 改找另一台（换了地址的候选）。从哪里进来的不变。 */
fun FinderControls.switchedTo(address: String): FinderControls = copy(target = address)

/**
 * 页面状态。
 *
 * @property present 本机有低功耗蓝牙。
 * @property scan 最近一份快照的扫描状态；还没有快照为 null。
 * @property scanning 选设备时扫描开着（[FinderControls.scanning]）。
 * @property rows 选设备列表（信号强的在前，带回差，最多 [FINDER_PICK_LIMIT] 行）。
 * @property target 要找的那台：地址尾、名称；选设备时为 null。
 * @property candidate 目标收不到时「可能是它换了地址」的那一台（[sameLooking]）。
 * @property audioStop 声音没开成或被停下的原因（耳机拔出等），振动照常。
 */
data class BleFinderUiState(
    val present: Boolean = true,
    val stage: FinderStage = FinderStage.PICK,
    val fromPicker: Boolean = false,
    val scan: BleScanState? = null,
    val failureCode: Int? = null,
    val scanning: Boolean = true,
    val rows: List<FinderPickRow> = emptyList(),
    val rowsCapped: Boolean = false,
    val target: FinderTarget? = null,
    val reading: FinderReading = FinderReading(),
    val candidate: FinderPickRow? = null,
    val feedbackOn: Boolean = true,
    val mode: FinderMode = FinderMode.BOTH,
    val modes: List<FinderMode> = FinderMode.entries,
    val audioStop: StopReason? = null,
) {
    val seeking: Boolean get() = stage == FinderStage.SEEK

    /** 现在正在一下一下地提示。 */
    val hinting: Boolean get() = seeking && feedbackOn && reading.intervalMillis != null

    /** 收不到超过 [LOST_HINT_SECONDS]：读数区下面说可能的原因。 */
    val lostLong: Boolean get() = seeking && !reading.heard && reading.silentSeconds > LOST_HINT_SECONDS

    /** 读数区下面那块要说的（收不到很久、换了地址的候选）；都没有为 null。 */
    val lostNote: FinderLostNote? get() = FinderLostNote(lostLong, candidate).takeIf { it.lostLong || it.candidate != null }
}

/**
 * 读数区下面「无信号」那一块的内容。整份交给页面：收起的过程中照旧画最后一份，不会先变成一条空的说明再缩掉。
 *
 * @property lostLong 收不到超过 [LOST_HINT_SECONDS]。
 * @property candidate 「可能是它换了地址」的那一台。
 */
data class FinderLostNote(val lostLong: Boolean, val candidate: FinderPickRow?)

/** 要找的那台。[name] 是广播名，没有时用认出来的名称；都没有为 null。 */
data class FinderTarget(val address: String, val tail: String, val name: String?)

/**
 * 把扫描快照和用户操作合成页面状态，同时记着选设备列表的顺序和目标的读数。
 * [initialTarget] 是带地址进来时的目标：第一份快照可能比第一次 [state] 先到，也要算进去。
 * 不是线程安全的：所有调用都在同一个协程里按顺序来（ViewModel 把几路输入合并成一条流）。
 */
class FinderModel(initialTarget: String? = null) {
    private var snapshot: BleScanSnapshot? = null
    private var pickOrder: List<String> = emptyList()
    private val identities = BleIdentities()
    private var target: String? = initialTarget
    private var tracker = FinderTracker()
    private var reading = FinderReading()

    /** 停过扫描、还没有新快照：手上这一份是旧的，不拿它算信号。 */
    private var frozen = false

    /** 新的一份快照（每秒一份）。 */
    fun onSnapshot(s: BleScanSnapshot) {
        snapshot = s
        frozen = false
        pickOrder = stableSignalOrder(pickOrder, s.devices)
        identities.retain(s.devices)
        target?.let { reading = tracker.onSnapshot(s, it) }
    }

    /** 换了目标（或回到选设备）：从头跟；已经有新的快照的话马上算一次，不用等下一秒。 */
    fun setTarget(address: String?) {
        if (address == target) return
        target = address
        tracker = FinderTracker()
        reading = FinderReading()
        val s = snapshot
        if (address != null && s != null && !frozen) reading = tracker.onSnapshot(s, address)
    }

    /** 权限没了：全部清掉，目标保留。 */
    fun reset() {
        snapshot = null
        pickOrder = emptyList()
        identities.clear()
        tracker = FinderTracker()
        reading = FinderReading()
    }

    fun state(controls: FinderControls, present: Boolean, modes: List<FinderMode>): BleFinderUiState {
        if (!controls.scanning) frozen = true
        setTarget(controls.target)
        val s = snapshot
        val devices = s?.devices.orEmpty()
        val address = controls.target
        val common = BleFinderUiState(
            present = present,
            scan = s?.state,
            failureCode = s?.failureCode,
            scanning = controls.scanning,
            feedbackOn = controls.feedbackOn,
            mode = controls.mode.takeIf { it in modes } ?: modes.first(),
            modes = modes,
        )
        if (address == null) {
            val rank = HashMap<String, Int>(pickOrder.size * 2)
            pickOrder.forEachIndexed { i, a -> rank[a] = i }
            val sorted = devices.sortedWith(
                compareBy<BleDevice> { rank[it.address] ?: Int.MAX_VALUE }.thenByDescending { it.rssiDbm }.thenBy { it.address },
            )
            return common.copy(
                rows = sorted.take(FINDER_PICK_LIMIT).map { finderPickRow(it, identities.of(it).name) },
                rowsCapped = sorted.size > FINDER_PICK_LIMIT,
            )
        }
        val heard = reading.device
        // 还没收到过时名称先用列表里的
        val device = heard ?: devices.firstOrNull { it.address == address }
        // 扫描刚重新开始时表是空的、各设备陆续回来，同款先回来不说明目标换了地址
        val candidate = if (!reading.heard && !reading.resuming && heard != null && s != null) sameLooking(heard, s) else null
        return common.copy(
            stage = FinderStage.SEEK,
            fromPicker = controls.fromPicker,
            target = FinderTarget(
                address = address,
                tail = macTail(address),
                name = device?.name ?: device?.let { identities.of(it).name },
            ),
            reading = reading,
            candidate = candidate?.let { finderPickRow(it, identities.of(it).name) },
        )
    }
}

/**
 * 现在的状态，「趋势」一格按它写。
 *
 * 扫描没在进行时说扫描的状态；收不到目标时说多久没收到（扫描刚开始、刚重新开始还没收到过时说「正在开始」）；
 * 然后是暂停；最后是远近（「就在附近」优先于趋势）。
 */
enum class FinderChip { STARTING, WAITING, FAILED, BLOCKED, SILENT, PAUSED, NEAR, SETTLING, WARMER, COLDER, STEADY }

fun finderChip(state: BleFinderUiState): FinderChip = when {
    state.scan == null -> FinderChip.STARTING
    state.scan == BleScanState.WAITING -> FinderChip.WAITING
    state.scan == BleScanState.FAILED -> FinderChip.FAILED
    state.scan != BleScanState.SCANNING -> FinderChip.BLOCKED
    !state.reading.heard -> if (state.reading.resuming) FinderChip.STARTING else FinderChip.SILENT
    !state.feedbackOn -> FinderChip.PAUSED
    state.reading.near -> FinderChip.NEAR
    else -> when (state.reading.trend) {
        FinderTrend.SETTLING -> FinderChip.SETTLING
        FinderTrend.WARMER -> FinderChip.WARMER
        FinderTrend.COLDER -> FinderChip.COLDER
        FinderTrend.STEADY -> FinderChip.STEADY
    }
}

/** 声音是被系统停下的（耳机拔出、打不开、放到一半出错）：返回原因；没停过、正在放、或是自己停的为 null。 */
fun systemStop(output: AudioOutputState): StopReason? =
    (output as? AudioOutputState.Idle)?.lastStop?.takeIf { it != StopReason.REQUESTED }

/** 页面上要说明的声音停止原因：想要声音、声音却停着，且不是自己停的。 */
fun audioStopShown(output: AudioOutputState, wantsSound: Boolean): StopReason? = if (wantsSound) systemStop(output) else null

/** 快照的时间戳早于订阅时刻这么多就不要：数据源会先重放上一份，可能是很久以前别的页面留下的。 */
const val REPLAY_GRACE_NANOS = 2_000_000_000L

fun freshSnapshot(timestampNanos: Long, subscribedNanos: Long): Boolean = timestampNanos >= subscribedNanos - REPLAY_GRACE_NANOS

/** 收不到目标时隔多久再看一次。 */
const val FEEDBACK_POLL_MILLIS = 200L

/**
 * 提示的节拍循环，一直跑到被取消。每次醒来读最新的间隔（[interval]，收不到为 null）：到点了就按 [mode]
 * 放一声（[beep]）、振一下（[vibrate]，两次之间至少 [VIBRATE_MIN_GAP_MILLIS]），没到点就睡到点，
 * 但一次最多睡 [FEEDBACK_POLL_MILLIS]，间隔变短时最多晚这么久跟上。收不到时不提示，重新收到时马上响一下。
 *
 * 只振动时拍子本身不快过 [VIBRATE_MIN_GAP_MILLIS]：按更快的间隔排拍、再跳过离上次振动太近的那几拍，
 * 振动周期会变成间隔的两三倍，越靠近反而振得越慢。有声音时按间隔排拍，振动跟着拍子、跳过太近的那几拍，
 * 快慢由嗒声来听。
 *
 * 用协程的 `delay` 排，不按音频的采样位置排（见 [FinderBeeper]）。
 */
suspend fun runFinderFeedback(
    interval: () -> Int?,
    mode: () -> FinderMode,
    nowMillis: () -> Long,
    beep: () -> Unit,
    vibrate: () -> Unit,
) {
    var lastBeep: Long? = null
    var lastVibrate: Long? = null
    while (true) {
        val i = interval()
        val now = nowMillis()
        if (i == null) {
            lastBeep = null
            delay(FEEDBACK_POLL_MILLIS)
            continue
        }
        val m = mode()
        val step = if (m.sound) i.toLong() else maxOf(i.toLong(), VIBRATE_MIN_GAP_MILLIS)
        val due = lastBeep?.plus(step) ?: now
        if (now >= due) {
            if (m.sound) beep()
            if (m.vibrate && shouldVibrate(now, lastVibrate)) {
                vibrate()
                lastVibrate = now
            }
            lastBeep = now
            delay(minOf(step, FEEDBACK_POLL_MILLIS))
        } else {
            delay(minOf(due - now, FEEDBACK_POLL_MILLIS))
        }
    }
}
