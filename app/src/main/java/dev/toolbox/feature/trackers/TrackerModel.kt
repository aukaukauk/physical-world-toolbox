package dev.toolbox.feature.trackers

import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.macTail
import dev.toolbox.feature.blescan.translate.AppleKind
import dev.toolbox.feature.blescan.translate.TrackerSighting
import dev.toolbox.feature.blescan.translate.TrackerState
import dev.toolbox.feature.blescan.translate.trackerOf
import kotlin.math.roundToInt

/*
 * 跟踪器雷达的会话记账和页面状态：这一页开着时见过哪些查找网络设备、各在附近待了多久、哪些一直跟着。
 * 只在内存里，离开页面即丢；不碰 Android 的类，单元测试覆盖。
 */

/** 连续在附近这么久（只算扫描着的时间）才可能标「一直在附近」：10 分钟，足够排除擦肩而过，又短到一次通勤里用得上。 */
const val TRACKER_LINGER_NANOS = 10L * 60 * 1_000_000_000L

/** 不在快照里的项再留这么久（行上写「几分钟前消失」），然后删掉：5 分钟。 */
const val TRACKER_KEEP_GONE_NANOS = 5L * 60 * 1_000_000_000L

/** 最多记这么多项，超出时删最久没见的。 */
const val TRACKER_MAX_ITEMS = 50

/** 「一直在附近」要求出现在这段时间里至少这个比例的快照里：偶尔路过两次的不算。 */
const val TRACKER_LINGER_PRESENCE = 0.8

/** 第二张卡最多列几行。 */
const val TRACKER_OTHER_ROWS = 20

/** 算进第一张卡、主读数的那种：自己报了已和主人分开，而且不是离线的苹果手机、平板、电脑。 */
fun countsAsSeparated(s: TrackerSighting): Boolean = s.state == TrackerState.SEPARATED && s.appleKind != AppleKind.DEVICE

/**
 * 表上的一行。
 *
 * @property address 完整地址，只用作行的键和「去找它」的目标，不上屏。
 * @property tail 地址末两段。
 * @property rssiDbm 平滑后的信号（取整）；已经不在附近为 null。
 * @property nearbySeconds 这一页第一次见到它到最近一次见到，扫描着的时间（停下的那段不算）。
 * @property goneSeconds 已经从快照里消失多久；还在为 null。
 * @property lingering 一直在附近（[TrackerLog] 里四条都成立）。
 */
data class TrackerRow(
    val address: String,
    val tail: String,
    val sighting: TrackerSighting,
    val rssiDbm: Int?,
    val nearbySeconds: Int,
    val goneSeconds: Int? = null,
    val lingering: Boolean = false,
) {
    val present: Boolean get() = goneSeconds == null
}

/**
 * 页面状态。纯数据，预览可以直接构造。
 *
 * @property present 本机有没有低功耗蓝牙。
 * @property running 「停止扫描」没按下。
 * @property scan 最近一份快照的扫描状态；还没有快照为 null。
 * @property separatedNow 主读数：第一张卡里现在还在附近的个数。
 * @property nearby 现在附近一共几个查找网络设备（两张卡合起来，只数还在的）。
 * @property watchedSeconds 这一页一共扫描了多久（停下的时间不算）。
 * @property separated 第一张卡：已和主人分开的，待得最久的在最上。
 * @property others 第二张卡：其余的，信号强的在前，最多 [TRACKER_OTHER_ROWS] 行。
 * @property othersTotal 第二张卡一共有几个（可能比 [others] 多）。
 */
data class TrackersUiState(
    val present: Boolean = true,
    val running: Boolean = true,
    val scan: BleScanState? = null,
    val failureCode: Int? = null,
    val separatedNow: Int = 0,
    val nearby: Int = 0,
    val watchedSeconds: Int = 0,
    val separated: List<TrackerRow> = emptyList(),
    val others: List<TrackerRow> = emptyList(),
    val othersTotal: Int = 0,
) {
    val scanning: Boolean get() = scan == BleScanState.SCANNING

    /** 扫描被系统拦住（蓝牙关着、定位关着、没有权限）：这时「停止扫描」没有意义，按钮不可点。 */
    val blocked: Boolean
        get() = scan == BleScanState.BLUETOOTH_OFF || scan == BleScanState.LOCATION_OFF || scan == BleScanState.NO_PERMISSION

    /** 底部扫描开关可点：在扫描就要能停；已经停下时总能继续。 */
    val canToggle: Boolean get() = present && (!running || !blocked)

    /** 主读数有没有意义：在扫，或者停下时停在那一刻的数。 */
    val showsCount: Boolean get() = scanning || !running

    /** 第一张卡为空时说什么；有行时为 null。 */
    val separatedEmpty: TrackersEmpty?
        get() = when {
            separated.isNotEmpty() -> null
            !running -> TrackersEmpty.STOPPED
            scan == null -> TrackersEmpty.STARTING
            scan == BleScanState.WAITING -> TrackersEmpty.WAITING
            scan == BleScanState.FAILED -> TrackersEmpty.FAILED
            else -> TrackersEmpty.NONE
        }

    val chip: TrackersChip
        get() = when {
            !running -> TrackersChip.STOPPED
            scan == null -> TrackersChip.STARTING
            scan == BleScanState.SCANNING -> TrackersChip.SCANNING
            scan == BleScanState.WAITING -> TrackersChip.WAITING
            scan == BleScanState.FAILED -> TrackersChip.FAILED
            else -> TrackersChip.BLOCKED
        }
}

/** 读数区左上角的状态。 */
enum class TrackersChip { STARTING, SCANNING, STOPPED, WAITING, FAILED, BLOCKED }

/** 第一张卡为空的几种原因。 */
enum class TrackersEmpty {
    /** 按了「停止扫描」。 */
    STOPPED,
    STARTING,
    WAITING,
    FAILED,

    /** 在扫，没有和主人分开的。 */
    NONE,
}

/**
 * 这一页的记账：每份扫描快照里认得出的查找网络设备按地址记一项（[trackerOf]）。
 *
 * 时长都按「扫描着的时间」算：只在扫描状态的快照之间累加，两份之间最多算 [MAX_TICK_NANOS]；
 * 按了「停止扫描」（[onPaused]）、退到后台、蓝牙被关的那些时间不算，回来以后接着算。
 *
 * - 状态取最新一次的；不在快照里的项留 [keepGoneNanos]，再久删掉；总数封顶 [maxItems]（删最久没见的）。
 * - 「一直在附近」要四条都成立：已和主人分开且不是离线的苹果设备（[countsAsSeparated]）；
 *   第一次到最近一次见到至少 [lingerNanos]；这段时间里至少 [TRACKER_LINGER_PRESENCE] 的快照里有它；现在还在。
 *   只是给行加一个标签：没有位置、只有时长，把握不够大，不变色、不弹警告、不振动。
 *
 * 不是线程安全的：所有调用都在同一个协程里按顺序来（ViewModel 把几路输入合并成一条流）。
 */
class TrackerLog(
    private val lingerNanos: Long = TRACKER_LINGER_NANOS,
    private val keepGoneNanos: Long = TRACKER_KEEP_GONE_NANOS,
    private val maxItems: Int = TRACKER_MAX_ITEMS,
) {
    private class Item(val address: String, var sighting: TrackerSighting, var rssi: Int, val firstSeen: Long, val firstSnapshot: Int) {
        var lastSeen: Long = firstSeen
        var seenSnapshots: Int = 0
        var present: Boolean = true
    }

    private val items = HashMap<String, Item>()

    /** 扫描着的时间（纳秒），只增不减。 */
    private var clock = 0L
    private var lastScanningNanos: Long? = null
    private var lastTimestamp = Long.MIN_VALUE

    /** 一共处理了几份扫描状态的快照。 */
    private var snapshots = 0
    private var scan: BleScanState? = null
    private var failureCode: Int? = null

    /** 记着几项。 */
    val size: Int get() = items.size

    /** 新的一份快照（每秒一份）。时间戳不比上一份新的（数据源重放的同一份）不要。 */
    fun onSnapshot(s: BleScanSnapshot) {
        if (s.timestampNanos <= lastTimestamp) return
        lastTimestamp = s.timestampNanos
        scan = s.state
        failureCode = s.failureCode
        if (s.state != BleScanState.SCANNING) {
            // 没在扫：表停在上一份，时间也不走
            lastScanningNanos = null
            return
        }
        lastScanningNanos?.let { clock += (s.timestampNanos - it).coerceIn(0L, MAX_TICK_NANOS) }
        lastScanningNanos = s.timestampNanos
        snapshots++
        val seen = HashSet<String>()
        for (d in s.devices) {
            val sighting = d.advertising?.let(::trackerOf) ?: continue
            if (!seen.add(d.address)) continue
            val item = items.getOrPut(d.address) { Item(d.address, sighting, 0, clock, snapshots) }
            item.sighting = sighting
            item.rssi = d.rssiDbm.roundToInt()
            item.lastSeen = clock
            item.seenSnapshots++
            item.present = true
        }
        val it = items.values.iterator()
        while (it.hasNext()) {
            val item = it.next()
            if (item.address in seen) continue
            item.present = false
            if (clock - item.lastSeen > keepGoneNanos) it.remove()
        }
        while (items.size > maxItems) {
            // 最久没见的先走；一样久时信号弱的先走
            val oldest = items.values.minWith(compareBy<Item> { it.lastSeen }.thenBy { it.rssi }.thenBy { it.address })
            items.remove(oldest.address)
        }
    }

    /** 按了「停止扫描」：停下的这段时间不算。 */
    fun onPaused() {
        lastScanningNanos = null
    }

    /** 权限没了：全部清掉。 */
    fun reset() {
        items.clear()
        clock = 0L
        lastScanningNanos = null
        lastTimestamp = Long.MIN_VALUE
        snapshots = 0
        scan = null
        failureCode = null
    }

    private fun lingering(item: Item): Boolean {
        if (!item.present || !countsAsSeparated(item.sighting)) return false
        if (item.lastSeen - item.firstSeen < lingerNanos) return false
        val possible = snapshots - item.firstSnapshot + 1
        return item.seenSnapshots >= TRACKER_LINGER_PRESENCE * possible
    }

    private fun row(item: Item): TrackerRow = TrackerRow(
        address = item.address,
        tail = macTail(item.address),
        sighting = item.sighting,
        rssiDbm = item.rssi.takeIf { item.present },
        nearbySeconds = ((item.lastSeen - item.firstSeen) / NANOS_PER_SECOND).toInt(),
        goneSeconds = if (item.present) null else ((clock - item.lastSeen) / NANOS_PER_SECOND).toInt(),
        lingering = lingering(item),
    )

    fun state(present: Boolean, running: Boolean): TrackersUiState {
        val (first, rest) = items.values.partition { countsAsSeparated(it.sighting) }
        val separated = first.sortedWith(compareBy<Item> { it.firstSeen }.thenBy { it.address })
        val others = rest.sortedWith(
            compareByDescending<Item> { it.present }.thenByDescending { it.rssi }.thenBy { it.address },
        )
        return TrackersUiState(
            present = present,
            running = running,
            scan = scan,
            failureCode = failureCode,
            separatedNow = first.count { it.present },
            nearby = items.values.count { it.present },
            watchedSeconds = (clock / NANOS_PER_SECOND).toInt(),
            separated = separated.map(::row),
            others = others.take(TRACKER_OTHER_ROWS).map(::row),
            othersTotal = others.size,
        )
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000L

        /** 两份快照之间最多算 2 秒：中间断过（退到后台、停下）的时间不算。 */
        const val MAX_TICK_NANOS = 2_000_000_000L
    }
}

// ── 格式 ──

/** 整数 dBm，负号用「−」。 */
internal fun trackerDbm(value: Int): String = if (value < 0) "−${-value}" else value.toString()

/** 整分钟数（不足一分钟为 0）。 */
internal fun wholeMinutes(seconds: Int): Int = seconds.coerceAtLeast(0) / 60
