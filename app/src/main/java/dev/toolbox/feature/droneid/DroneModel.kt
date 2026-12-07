package dev.toolbox.feature.droneid

import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.BleServiceScan
import dev.toolbox.feature.track.GeoPoint
import dev.toolbox.feature.track.TrackMath
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/*
 * 无人机识别的归并和页面状态：每架无人机记各种消息最近的一份，信号断了标出来，久了拿掉。
 * 只在内存里，离开页面即丢；不碰 Android 的类，单元测试覆盖。
 */

/** 这么久没收到就在卡片上标「信号断了」：10 秒。 */
const val DRONE_STALE_NANOS = 10L * 1_000_000_000L

/** 这么久没收到就拿掉：120 秒。 */
const val DRONE_DROP_NANOS = 120L * 1_000_000_000L

/** 最多几架（几张卡）。 */
const val DRONE_MAX_ITEMS = 10

/** 标题用哪种编号：序列号最稳，其次民航登记号、UTM 编号，会话编号最后。 */
private val ID_TYPE_PREFERENCE = listOf(1, 2, 3, 4)

/**
 * 一架无人机，给页面显示。
 *
 * @property key 行的键（这一项的完整地址），不上屏。
 * @property basicId 标题用的身份（见 [ID_TYPE_PREFERENCE]）；没收到为 null。
 * @property rssiDbm 信号：最近一条广播之前 10 秒内收到过的主信道（蓝牙 4 的 1M、长距离）里，各自最近一条中强的那个。
 * @property secondsAgo 最近一次收到距现在几秒。
 * @property stale 超过 10 秒没收到。
 * @property longRange 最近一条广播之前 10 秒内在长距离（蓝牙 5 Coded PHY）上收到过。
 */
data class DroneRow(
    val key: String,
    val basicId: DroneMessage.BasicId? = null,
    val location: DroneMessage.Location? = null,
    val selfId: DroneMessage.SelfId? = null,
    val system: DroneMessage.System? = null,
    val operatorId: DroneMessage.OperatorId? = null,
    val rssiDbm: Int,
    val secondsAgo: Int,
    val stale: Boolean = false,
    val longRange: Boolean = false,
) {
    /** 无人机到操作者的距离（m），两个坐标都来自广播；缺一个为 null。不是离你多远。 */
    val operatorDistanceMeters: Double?
        get() = droneOperatorDistance(location, system)
}

/** 一种主信道上最近一条广播的信号和时间。 */
private class PhySignal(val rssiDbm: Int, val atNanos: Long)

/**
 * 按地址归并的无人机表。不是线程安全的，只在一个协程里用。
 *
 * - 每个地址一项，记每种消息最近的一份（身份按编号类型各留一份）、第一次和最近收到的时间、两种主信道各自最近的信号。
 * - 两项报了同一个编号（无人机换了地址）时并进最近收到的那一项；被并掉的地址记下来，之后它的广播（多半不带编号）
 *   直接进合并后的那一项。同一台发射端同时用两个地址发蓝牙 4 和长距离广播时，不会每次都多出一张「未报编号」的卡。
 * - 同一个地址轮流发蓝牙 4 和长距离广播时，标签和信号不跟着最后一条来回变（见 [DroneRow.longRange]、[DroneRow.rssiDbm]）。
 * - 超过 [DRONE_DROP_NANOS] 没收到的拿掉；超过 [DRONE_MAX_ITEMS] 项时只留最近收到的。
 */
class DroneTable(private val maxItems: Int = DRONE_MAX_ITEMS) {
    /** [firstHeardNanos] 是第一次收到（合并后取各项里最早的），排序用。 */
    private class Entry(val address: String, var firstHeardNanos: Long) {
        val basicIds = LinkedHashMap<Int, DroneMessage.BasicId>()
        var location: DroneMessage.Location? = null
        var selfId: DroneMessage.SelfId? = null
        var system: DroneMessage.System? = null
        var operatorId: DroneMessage.OperatorId? = null
        var lastHeardNanos = 0L
        var legacy: PhySignal? = null
        var coded: PhySignal? = null

        /** 标识这架无人机的编号（类型和内容）：用来认出换了地址的同一架。 */
        fun idKeys(): Set<Pair<Int, String>> = basicIds.values.mapNotNullTo(HashSet()) { b -> b.id?.let { b.idType to it } }

        /** 把 [older] 有、自己没有的补上；信号各取较新的一条。 */
        fun absorb(older: Entry) {
            older.basicIds.forEach { (type, id) -> basicIds.putIfAbsent(type, id) }
            location = location ?: older.location
            selfId = selfId ?: older.selfId
            system = system ?: older.system
            operatorId = operatorId ?: older.operatorId
            firstHeardNanos = minOf(firstHeardNanos, older.firstHeardNanos)
            legacy = newer(legacy, older.legacy)
            coded = newer(coded, older.coded)
        }

        /** 最近一条之前 [DRONE_STALE_NANOS] 内在长距离上收到过。 */
        val longRange: Boolean get() = recent(coded)

        /** 最近一条之前 [DRONE_STALE_NANOS] 内收到过的主信道里，各自最近一条中强的那个。 */
        val rssiDbm: Int get() = listOfNotNull(legacy, coded).filter(::recent).maxOfOrNull { it.rssiDbm } ?: 0

        private fun recent(signal: PhySignal?): Boolean = signal != null && lastHeardNanos - signal.atNanos <= DRONE_STALE_NANOS

        private fun newer(a: PhySignal?, b: PhySignal?): PhySignal? = if (a == null || (b != null && b.atNanos > a.atNanos)) b else a
    }

    private val entries = LinkedHashMap<String, Entry>()

    /** 被并掉的地址 → 并进去的那一项的地址。 */
    private val aliases = HashMap<String, String>()

    val size: Int get() = entries.size

    /** 收到一条广播，解出了 [messages]。一条都没有（不合法的帧）就什么都不做。 */
    fun add(address: String, rssiDbm: Int, timestampNanos: Long, longRange: Boolean, messages: List<DroneMessage>) {
        if (messages.isEmpty()) return
        val key = aliases[address] ?: address
        val entry = entries.getOrPut(key) { Entry(key, timestampNanos) }
        // 回调可能乱序：旧的一条不覆盖信号和时间
        if (timestampNanos >= entry.lastHeardNanos) {
            entry.lastHeardNanos = timestampNanos
            val signal = PhySignal(rssiDbm, timestampNanos)
            if (longRange) entry.coded = signal else entry.legacy = signal
        }
        for (m in messages) {
            when (m) {
                is DroneMessage.BasicId -> entry.basicIds[m.idType] = m
                is DroneMessage.Location -> entry.location = m
                is DroneMessage.SelfId -> entry.selfId = m
                is DroneMessage.System -> entry.system = m
                is DroneMessage.OperatorId -> entry.operatorId = m
                is DroneMessage.Other -> Unit
            }
        }
        if (messages.any { it is DroneMessage.BasicId }) mergeSameId(entry)
        trim()
    }

    /** [entry] 刚报了编号：别的地址下报过同一个编号的，并进收到得最晚的那一项。 */
    private fun mergeSameId(entry: Entry) {
        val keys = entry.idKeys()
        if (keys.isEmpty()) return
        val same = entries.values.filter { it !== entry && it.idKeys().any(keys::contains) }
        if (same.isEmpty()) return
        val group = (same + entry).sortedByDescending { it.lastHeardNanos }
        val newest = group.first()
        group.drop(1).forEach { older ->
            newest.absorb(older)
            entries.remove(older.address)
            aliases.replaceAll { _, target -> if (target == older.address) newest.address else target }
            aliases[older.address] = newest.address
        }
    }

    private fun trim() {
        if (entries.size <= maxItems) return
        entries.values.sortedBy { it.lastHeardNanos }.take(entries.size - maxItems).forEach { entries.remove(it.address) }
        dropStaleAliases()
    }

    /** 拿掉 [DRONE_DROP_NANOS] 没收到的。 */
    fun prune(nowNanos: Long) {
        entries.values.removeAll { nowNanos - it.lastHeardNanos > DRONE_DROP_NANOS }
        dropStaleAliases()
    }

    fun clear() {
        entries.clear()
        aliases.clear()
    }

    /** 指向已经拿掉的项的别名一起拿掉：那个地址再出现时是新的一项。 */
    private fun dropStaleAliases() {
        aliases.values.removeAll { it !in entries }
    }

    /**
     * 给页面的行：还收得到的在前、信号断了的在后，各自按第一次收到的先后。
     * 不按最近收到排：几架同时在广播时，谁的最后一条赶在刷新前到是随机的，卡片会每秒换位置。
     */
    fun rows(nowNanos: Long): List<DroneRow> = entries.values
        .sortedWith(compareBy<Entry> { nowNanos - it.lastHeardNanos > DRONE_STALE_NANOS }.thenBy { it.firstHeardNanos }.thenBy { it.address })
        .map { e ->
            val age = (nowNanos - e.lastHeardNanos).coerceAtLeast(0L)
            DroneRow(
                key = e.address,
                basicId = ID_TYPE_PREFERENCE.firstNotNullOfOrNull { t -> e.basicIds[t]?.takeIf { it.id != null } }
                    ?: e.basicIds.values.firstOrNull(),
                location = e.location,
                selfId = e.selfId,
                system = e.system,
                operatorId = e.operatorId,
                rssiDbm = e.rssiDbm,
                secondsAgo = (age / 1_000_000_000L).toInt(),
                stale = age > DRONE_STALE_NANOS,
                longRange = e.longRange,
            )
        }
}

// ── 页面状态 ──

/**
 * 页面状态。纯数据，预览可以直接构造。
 *
 * @property present 本机有没有低功耗蓝牙。
 * @property running 「停止接收」没按下。
 * @property scan 最近的扫描状态；还没有为 null。
 * @property longRange 在扫时：也在听长距离广播。
 * @property drones 卡片，还收得到的在前、各自按第一次收到的先后，最多 [DRONE_MAX_ITEMS] 张。
 */
data class DroneIdUiState(
    val present: Boolean = true,
    val running: Boolean = true,
    val scan: BleScanState? = null,
    val longRange: Boolean = false,
    val failureCode: Int? = null,
    val drones: List<DroneRow> = emptyList(),
) {
    val scanning: Boolean get() = scan == BleScanState.SCANNING

    /** 扫描被开关或权限拦住：这时「停止接收」没有意义。 */
    val blocked: Boolean
        get() = scan == BleScanState.BLUETOOTH_OFF || scan == BleScanState.LOCATION_OFF || scan == BleScanState.NO_PERMISSION

    /** 底部开关可点：在扫就要能停；已经停下时总能继续。 */
    val canToggle: Boolean get() = present && (!running || !blocked)

    /** 主读数：现在还收得到的架数（标了「信号断了」的不算）。 */
    val heardNow: Int get() = drones.count { !it.stale }

    /** 主读数有没有意义：在扫，或者停在停下那一刻。 */
    val showsCount: Boolean get() = scanning || !running

    val chip: DroneChip
        get() = when {
            !running -> DroneChip.STOPPED
            scan == null -> DroneChip.STARTING
            scan == BleScanState.SCANNING -> DroneChip.LISTENING
            scan == BleScanState.WAITING -> DroneChip.WAITING
            scan == BleScanState.FAILED -> DroneChip.FAILED
            else -> DroneChip.BLOCKED
        }

    /** 一张卡都没有时说明卡说什么（为什么空、接下来会怎样）；有卡时为 null。 */
    val empty: DroneEmpty?
        get() = when {
            drones.isNotEmpty() -> null
            else -> when (chip) {
                DroneChip.LISTENING -> DroneEmpty.LISTENING
                DroneChip.STOPPED -> DroneEmpty.STOPPED
                // 被开关或权限拦住时正文换成别的面板，说明卡不上屏；按「正在开始」算
                DroneChip.STARTING, DroneChip.BLOCKED -> DroneEmpty.STARTING
                DroneChip.WAITING -> DroneEmpty.WAITING
                DroneChip.FAILED -> DroneEmpty.FAILED
            }
        }

    /** 读数区里那一行说什么。 */
    val line: DroneLine
        get() = when (chip) {
            DroneChip.LISTENING -> if (longRange) DroneLine.LONG_RANGE else DroneLine.LEGACY_ONLY
            DroneChip.STOPPED -> DroneLine.STOPPED
            DroneChip.STARTING, DroneChip.BLOCKED -> DroneLine.STARTING
            DroneChip.WAITING -> DroneLine.WAITING
            DroneChip.FAILED -> DroneLine.FAILED
        }
}

/** 读数区左上角的状态。 */
enum class DroneChip { STARTING, LISTENING, STOPPED, WAITING, FAILED, BLOCKED }

/** 列表为空的原因。 */
enum class DroneEmpty {
    /** 在听，只是没收到。 */
    LISTENING,

    /** 按了「停止接收」，停下时一架也没有。 */
    STOPPED,
    STARTING,

    /** 系统的扫描次数额度用完了。 */
    WAITING,
    FAILED,
}

/** 读数区里的一行说明。 */
enum class DroneLine { LONG_RANGE, LEGACY_ONLY, STARTING, STOPPED, WAITING, FAILED }

/** 交给 [DroneIdReducer] 的事件。 */
sealed interface DroneInput {
    /** 「停止接收」按下或松开。 */
    data class Running(val value: Boolean) : DroneInput

    /** 数据源发来的状态或广播。 */
    data class Scan(val value: BleServiceScan) : DroneInput

    /** 每秒一次：刷新「几秒前」、信号断了、拿掉太旧的。 */
    data class Tick(val nowNanos: Long) : DroneInput

    /** 权限没了（页面不再订阅）：清空。 */
    data object Reset : DroneInput
}

/**
 * 事件 → 页面状态。广播只记进表、不出新状态（一秒可能十几条，界面每秒刷一次就够）；
 * 每秒的 tick、扫描状态变化、开关变化才出新状态。只在一个协程里用。
 */
class DroneIdReducer(private val table: DroneTable = DroneTable()) {
    private var running = true
    private var scan: BleScanState? = null
    private var longRange = false
    private var failureCode: Int? = null
    private var nowNanos = 0L

    /** 处理一个事件；要刷新界面时返回新状态，否则 null。 */
    fun reduce(input: DroneInput): DroneIdUiState? {
        when (input) {
            is DroneInput.Running -> {
                if (input.value == running) return null
                running = input.value
                // 重新开始时是一次新的扫描，先显示「正在开始」
                if (running) scan = null
            }
            is DroneInput.Tick -> {
                nowNanos = maxOf(nowNanos, input.nowNanos)
                table.prune(nowNanos)
            }
            DroneInput.Reset -> {
                table.clear()
                scan = null
                longRange = false
                failureCode = null
            }
            is DroneInput.Scan -> when (val v = input.value) {
                is BleServiceScan.Advert -> {
                    table.add(v.address, v.rssiDbm, v.timestampNanos, v.longRange, parseDroneFrame(v.data))
                    return null
                }
                is BleServiceScan.State -> {
                    scan = v.state
                    longRange = v.longRange
                    failureCode = v.failureCode
                    // 蓝牙关了、权限没了：之前的都不作数
                    if (v.state == BleScanState.BLUETOOTH_OFF || v.state == BleScanState.NO_PERMISSION || v.state == BleScanState.LOCATION_OFF) {
                        table.clear()
                    }
                }
            }
        }
        return state()
    }

    fun state(): DroneIdUiState = DroneIdUiState(
        present = true,
        running = running,
        scan = scan,
        longRange = longRange,
        failureCode = failureCode,
        drones = table.rows(nowNanos),
    )
}

// ── 格式化（纯函数，Locale.ROOT） ──

/** 「31.23040, 121.47370」：5 位小数（约 1 m）。缺一个为 null。 */
fun formatDronePosition(latitude: Double?, longitude: Double?): String? {
    if (latitude == null || longitude == null) return null
    return String.format(Locale.ROOT, "%.5f, %.5f", latitude, longitude).replace("-", "−")
}

/** 高度取整：「50 m」「−12 m」。 */
fun formatDroneMeters(meters: Double?): String? = meters?.let { "${signed(it.roundToLong())}\u00A0m" }

/** 水平速度一位小数：「10.0 m/s」。 */
fun formatDroneSpeed(speed: Double?): String? = speed?.let { String.format(Locale.ROOT, "%.1f\u00A0m/s", it) }

/** 升降速度一位小数带正负号：「+2.0 m/s」「−1.5 m/s」；0 写「0.0 m/s」（不带负号）。 */
fun formatDroneVerticalSpeed(speed: Double?): String? {
    if (speed == null) return null
    val text = String.format(Locale.ROOT, "%.1f", abs(speed))
    val sign = when {
        text.toDouble() == 0.0 -> ""
        speed > 0 -> "+"
        else -> "−"
    }
    return "$sign$text\u00A0m/s"
}

/** 航向取整：「215°」。 */
fun formatDroneDirection(degrees: Double?): String? = degrees?.let { "${it.roundToInt()}°" }

/** 信号：「−78 dBm」。 */
fun formatDroneRssi(dbm: Int): String = "${signed(dbm.toLong())}\u00A0dBm"

/** 距离：不足 1 km 写整数米（「111 m」），以上写一位小数的千米（「1.5 km」）。null 原样返回 null。 */
fun formatDroneDistance(meters: Double?): String? {
    if (meters == null) return null
    val whole = meters.roundToLong()
    return if (whole < 1_000) "$whole\u00A0m" else String.format(Locale.ROOT, "%.1f\u00A0km", meters / 1_000)
}

/** 无人机到操作者的距离（m）：两个坐标都来自广播，缺一个为 null。 */
fun droneOperatorDistance(location: DroneMessage.Location?, system: DroneMessage.System?): Double? {
    val lat = location?.latitude ?: return null
    val lon = location.longitude ?: return null
    val opLat = system?.operatorLatitude ?: return null
    val opLon = system.operatorLongitude ?: return null
    return TrackMath.distanceMeters(GeoPoint(lat, lon), GeoPoint(opLat, opLon))
}

private fun signed(value: Long): String = if (value < 0) "−${-value}" else value.toString()
