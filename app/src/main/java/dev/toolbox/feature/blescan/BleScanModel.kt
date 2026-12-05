package dev.toolbox.feature.blescan

import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.EDDYSTONE_UUID
import dev.toolbox.core.source.bluetooth.EddystoneFrame
import dev.toolbox.core.source.bluetooth.IBeacon
import dev.toolbox.core.source.bluetooth.eddystoneFrameOf
import dev.toolbox.core.source.bluetooth.iBeaconOf
import dev.toolbox.core.source.bluetooth.macTail
import dev.toolbox.feature.blescan.translate.BleFact
import dev.toolbox.feature.blescan.translate.BleKindGroup
import dev.toolbox.feature.blescan.translate.FactLabel
import dev.toolbox.feature.blescan.translate.BleTranslation
import dev.toolbox.feature.blescan.translate.translate
import dev.toolbox.feature.blescan.translate.translationKeywords
import java.text.Collator
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/*
 * 蓝牙扫描页的界面状态和纯计算：筛选、排序、表格行、每台设备最近 60 秒的信号、设备详情里的广播内容。
 * 不碰 Android 的类，单元测试覆盖。
 */

/** 排序方式。 */
enum class BleSort {
    /** 信号从强到弱。 */
    SIGNAL,

    /** 按名称（中文按拼音），没有名称的排在最后、按信号。 */
    NAME,

    /** 最近才出现的在前：刚打开的设备一眼能找到。 */
    RECENT,
}

/** 信号门槛的几档：全部、−90、−80、−70 dBm 及以上。 */
val BLE_SIGNAL_THRESHOLDS: List<Int?> = listOf(null, -90, -80, -70)

/**
 * 筛选条件。
 *
 * @property query 搜索词：匹配名称、厂商（或信标类型）、认出来的名称和种类、地址尾，不分大小写。
 * @property minRssiDbm 只看信号不低于这个值的（取整后比较）；null 为全部。
 * @property connectableOnly 只看发过可连接广播的。
 * @property group 只看认出来是这一组的（[translate]）；null 为全部。
 */
data class BleFilter(
    val query: String = "",
    val minRssiDbm: Int? = null,
    val connectableOnly: Boolean = false,
    val group: BleKindGroup? = null,
) {
    val isActive: Boolean get() = query.isNotBlank() || minRssiDbm != null || connectableOnly || group != null
}

/** 「种类」筛选的几档，第一档（null）是全部。 */
val BLE_KIND_GROUPS: List<BleKindGroup?> =
    listOf(null, BleKindGroup.AUDIO, BleKindGroup.TRACKER, BleKindGroup.SENSOR, BleKindGroup.BROADCAST_AUDIO)

/**
 * 一台设备的「品牌」：是 iBeacon / Eddystone 信标时写信标类型（比公司名更能说明它是什么），
 * 否则是厂商数据里认得出的第一个公司名；都没有为 null。
 */
fun brandOf(device: BleDevice): String? {
    val ad = device.advertising ?: return null
    if (ad.manufacturerData.any { iBeaconOf(it) != null }) return BRAND_IBEACON
    if (ad.serviceData.any { eddystoneFrameOf(it) != null } || EDDYSTONE_UUID in ad.serviceUuids) return BRAND_EDDYSTONE
    return ad.manufacturerData.firstNotNullOfOrNull { BleNames.company(it.companyId) }
}

const val BRAND_IBEACON = "iBeacon"
const val BRAND_EDDYSTONE = "Eddystone"

fun matchesFilter(device: BleDevice, filter: BleFilter): Boolean {
    if (filter.connectableOnly && !device.connectable) return false
    val min = filter.minRssiDbm
    if (min != null && device.rssiDbm.roundToInt() < min) return false
    val q = filter.query.trim()
    val group = filter.group
    if (q.isEmpty() && group == null) return true
    val translations = translate(device)
    if (group != null && translations.none { it.kind.group == group }) return false
    if (q.isEmpty()) return true
    return (listOfNotNull(device.name, brandOf(device), macTail(device.address)) + translationKeywords(translations))
        .any { it.contains(q, ignoreCase = true) }
}

/** 名称的排序：中文按拼音。每次新建一个（`Collator` 不是线程安全的）。 */
fun chineseOrder(): Comparator<in String> = Collator.getInstance(Locale.CHINA)

// ── 稳定的信号排序 ──

/**
 * 按信号排序时的回差（dB）。平滑后的 RSSI 每秒还会抖几个 dB，直接按它排，信号差不多的几台每秒都在换位置，
 * 行一直在跳、手指点不准。所以信号顺序带回差（[stableSignalOrder]）：相邻的两台，后面的比前面的强过这么多才交换。
 *
 * 取 5：平滑后同一位置每秒的抖动（±3–4 dB）不会让行换位置；差 6 dB 及以上（自由空间里约等于距离差一倍）才换。
 * 代价是表格上相邻两行最多「排反」5 dB、任意两行最多 10 dB（[stableSignalOrder] 保证），整体仍然是强的在前。
 * 表格上每行照旧写真实的 RSSI，排序只是不再为一两个 dB 抖动。
 */
const val BLE_SORT_HYSTERESIS_DB = 5

/**
 * 带回差的信号顺序（从强到弱的地址）。[previous] 是上一份快照的结果（第一次为空）。
 *
 * 1. 上一次就在的设备保持上一次的先后；新出现的按现在的信号插进去（排在第一台比它弱的前面）；不在 [devices] 里的去掉。
 * 2. 然后反复调整，直到不再变：一台设备往前越过紧挨着的、比它弱的那些设备，
 *    条件是紧挨着的那一台比它弱超过 [hysteresisDb]，或者再往前某一台比它弱超过两倍 [hysteresisDb]
 *    （防止好几台各差一点、连起来差很多）。每一步都只让强的越过弱的，所以一定会停。
 *
 * 结果：任何一台都不会比排在它前面紧挨着的那台强过 [hysteresisDb]，也不会比前面任何一台强过两倍 [hysteresisDb]。
 * 信号用取整的 dBm（和表格上写的一样）。
 */
fun stableSignalOrder(previous: List<String>, devices: List<BleDevice>, hysteresisDb: Int = BLE_SORT_HYSTERESIS_DB): List<String> {
    val rssi = HashMap<String, Int>(devices.size * 2)
    for (d in devices) rssi[d.address] = d.rssiDbm.roundToInt()
    val newcomers = devices.sortedWith(compareByDescending<BleDevice> { it.rssiDbm }.thenBy { it.address }).map { it.address }
    return orderWithHysteresis(previous, rssi, newcomers, hysteresisDb)
}

/** 同上，信号直接给（地址 → 取整的 dBm）：不是从设备表来的列表（跟踪器雷达的记账）用这个。 */
fun stableSignalOrder(previous: List<String>, rssiDbm: Map<String, Int>, hysteresisDb: Int = BLE_SORT_HYSTERESIS_DB): List<String> {
    val newcomers = rssiDbm.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).map { it.key }
    return orderWithHysteresis(previous, rssiDbm, newcomers, hysteresisDb)
}

/** [stableSignalOrder] 的做法。[newcomers] 是全部地址、按插进去的先后（信号从强到弱）排好，上一次就在的跳过。 */
private fun orderWithHysteresis(previous: List<String>, rssi: Map<String, Int>, newcomers: List<String>, hysteresisDb: Int): List<String> {
    val order = ArrayList<String>(rssi.size)
    for (a in previous) if (a in rssi && a !in order) order += a
    val known = order.toHashSet()
    newcomers.filter { it !in known }.forEach { address ->
        val r = rssi.getValue(address)
        val at = order.indexOfFirst { rssi.getValue(it) < r }
        order.add(if (at < 0) order.size else at, address)
    }
    var changed = true
    while (changed) {
        changed = false
        for (j in 1 until order.size) {
            val r = rssi.getValue(order[j])
            // 往前越过紧挨着的、比它弱的那一串，找最远的一台够条件的
            var target = -1
            var i = j - 1
            while (i >= 0 && rssi.getValue(order[i]) < r) {
                val margin = if (i == j - 1) hysteresisDb else 2 * hysteresisDb
                if (r - rssi.getValue(order[i]) > margin) target = i
                i--
            }
            if (target >= 0) {
                order.add(target, order.removeAt(j))
                changed = true
            }
        }
    }
    return order
}

/**
 * 排序。每种方式最后都按信号、地址兜底，顺序每次都一样，表格不会无故换行。
 *
 * @param signalOrder 带回差的信号顺序（[stableSignalOrder]）：给了就按它排信号，不在里面的排在后面；
 *   空的就直接按 RSSI 排。
 */
fun sortDevices(
    devices: List<BleDevice>,
    sort: BleSort,
    names: Comparator<in String> = chineseOrder(),
    signalOrder: List<String> = emptyList(),
): List<BleDevice> {
    val rank = HashMap<String, Int>(signalOrder.size * 2)
    signalOrder.forEachIndexed { i, a -> rank[a] = i }
    val bySignal = compareBy<BleDevice> { rank[it.address] ?: Int.MAX_VALUE }
        .thenByDescending { it.rssiDbm }
        .thenBy { it.address }
    val comparator = when (sort) {
        BleSort.SIGNAL -> bySignal
        BleSort.NAME -> compareBy<BleDevice> { it.name == null }.thenBy(nullsLast(names)) { it.name }.then(bySignal)
        BleSort.RECENT -> compareByDescending<BleDevice> { it.firstSeenNanos }.then(bySignal)
    }
    return devices.sortedWith(comparator)
}

/** 先筛选再排序。 */
fun filterAndSort(
    devices: List<BleDevice>,
    filter: BleFilter,
    sort: BleSort,
    names: Comparator<in String> = chineseOrder(),
    signalOrder: List<String> = emptyList(),
): List<BleDevice> = sortDevices(devices.filter { matchesFilter(it, filter) }, sort, names, signalOrder)

/**
 * 表格的一行。
 *
 * @property key 完整地址，只用作行的键和选中的设备，不上屏。
 * @property name 广播名称；没有为 null，界面写「未命名」。
 * @property tail 地址末两段（「3A:9F」）。
 * @property fraction 信号条的长度（0.04–1）：−100 dBm 最短，−40 dBm 满格（同设计稿）。
 * @property brand 认出来的名称（[translate] 的第一条），认不出时是公司名或信标类型（[brandOf]）。
 * @property facts 行里跟在名称后面的读数（电量、温湿度、跟踪器状态），最多 [BLE_ROW_FACTS] 项。
 */
data class BleRow(
    val key: String,
    val name: String?,
    val tail: String,
    val rssiDbm: Int,
    val fraction: Float,
    val connectable: Boolean,
    val brand: String?,
    val facts: List<BleFact> = emptyList(),
)

/** 行里最多写几项读数：再多一行就放不下了。 */
const val BLE_ROW_FACTS = 2

fun signalFraction(rssiDbm: Int): Float = ((rssiDbm + 100) / 60f).coerceIn(0.04f, 1f)

fun bleRow(device: BleDevice): BleRow {
    val rssi = device.rssiDbm.roundToInt()
    val first = translate(device).firstOrNull()
    return BleRow(
        key = device.address,
        name = device.name,
        tail = macTail(device.address),
        rssiDbm = rssi,
        fraction = signalFraction(rssi),
        connectable = device.connectable,
        brand = first?.rowTitle ?: brandOf(device),
        facts = rowFacts(first?.facts.orEmpty()),
    )
}

/**
 * 行里写哪几项：单独的电量排到最后（稳定排序，其余保持解码时的先后）。BTHome、米家的对象常常先发电量，
 * 照原顺序取前两项，温湿度计就只剩「电量 · 温度」，把说明它是什么的湿度挤掉了。
 */
internal fun rowFacts(facts: List<BleFact>): List<BleFact> =
    facts.filter { it.inRow }.sortedBy { it.label == FactLabel.BATTERY }.take(BLE_ROW_FACTS)

/** 表格最多画多少行；再多的用筛选缩小范围（整页是普通的滚动列，行太多每秒刷新会卡）。 */
const val BLE_MAX_ROWS = 100

// ── 信号历史 ──

/** 曲线上的一个点（毫秒、dBm）。值为 NaN 时曲线在这里断开。 */
data class RssiPoint(val timeMillis: Long, val value: Float)

/** 曲线窗口：60 秒。 */
const val BLE_HISTORY_WINDOW_NANOS = 60_000_000_000L
const val BLE_HISTORY_WINDOW_MILLIS = 60_000L

/**
 * 每台设备最近 [windowNanos] 的信号（平滑后的 RSSI），每份快照（每秒）最多一个点。
 *
 * - 自上一个点以来又收到过它的广播才记点；广播得慢的设备（信标常常一两秒一次）点就稀一些，线照样连着。
 * - 从设备表里消失（10 秒没有广播）时记一个断点，再出现时另起一段。
 * - 一个有效点都不剩、也不在表里的设备整个去掉。
 *
 * 不是线程安全的，只在收集快照的那一个协程里用。
 */
class BleSignalHistory(private val windowNanos: Long = BLE_HISTORY_WINDOW_NANOS) {

    private class Track {
        val times = ArrayDeque<Long>()
        val values = ArrayDeque<Float>()
        var heardNanos = Long.MIN_VALUE
        var device: BleDevice? = null

        fun append(timeNanos: Long, value: Float) {
            times.addLast(timeNanos)
            values.addLast(value)
        }

        fun gap(timeNanos: Long) {
            if (values.isNotEmpty() && !values.last().isNaN()) append(timeNanos, Float.NaN)
        }

        fun prune(nowNanos: Long, windowNanos: Long) {
            while (times.isNotEmpty() && (nowNanos - times.first() > windowNanos || values.first().isNaN())) {
                times.removeFirst()
                values.removeFirst()
            }
        }
    }

    private val tracks = HashMap<String, Track>()
    private var lastNanos = Long.MIN_VALUE

    /** 记着几台设备。 */
    val size: Int get() = tracks.size

    fun add(nowNanos: Long, devices: List<BleDevice>) {
        // 时间倒退只可能是换了时间基准，旧的不要了
        if (nowNanos < lastNanos) clear()
        lastNanos = nowNanos
        val present = HashSet<String>(devices.size * 2)
        for (d in devices) {
            present += d.address
            val t = tracks.getOrPut(d.address) { Track() }
            t.device = d
            if (d.lastSeenNanos > t.heardNanos) {
                t.heardNanos = d.lastSeenNanos
                t.append(nowNanos, d.rssiDbm)
            }
        }
        val it = tracks.entries.iterator()
        while (it.hasNext()) {
            val (address, t) = it.next()
            val inTable = address in present
            if (!inTable) t.gap(nowNanos)
            t.prune(nowNanos, windowNanos)
            if (!inTable && t.values.isEmpty()) it.remove()
        }
    }

    /** 一台设备的点（时间是毫秒，0 最旧）；没有记录为空。 */
    fun points(address: String): List<RssiPoint> {
        val t = tracks[address] ?: return emptyList()
        return t.times.indices.map { RssiPoint(t.times[it] / 1_000_000L, t.values[it]) }
    }

    /** 最近一次在表里时的样子；已经整个去掉的为 null。 */
    fun lastKnown(address: String): BleDevice? = tracks[address]?.device

    fun clear() {
        tracks.clear()
        lastNanos = Long.MIN_VALUE
    }
}

/** 曲线纵轴：平时 −100 到 −40 dBm；读数超出时按 10 dB 往外扩。 */
data class RssiSpan(val lo: Float, val hi: Float)

val BLE_BASE_SPAN = RssiSpan(-100f, -40f)

fun rssiSpan(points: List<RssiPoint>, base: RssiSpan = BLE_BASE_SPAN, step: Float = 10f): RssiSpan {
    val finite = points.map { it.value }.filter { it.isFinite() }
    if (finite.isEmpty()) return base
    return RssiSpan(
        lo = minOf(base.lo, floor(finite.min() / step) * step),
        hi = maxOf(base.hi, ceil(finite.max() / step) * step),
    )
}

// ── 设备详情 ──

/**
 * 厂商数据的一项。
 *
 * @property company 认得出的公司名；不认识为 null（界面只写编号）。
 * @property dataHex 公司编号之后的数据，十六进制（太长的截断，见 [hexPreview]）。
 */
data class ManufacturerItem(val companyId: Int, val company: String?, val dataHex: String, val iBeacon: IBeacon?)

/**
 * 服务的一项：广播里列出的服务 UUID，以及带服务数据的 UUID（两者合并）。
 *
 * @property name 认得出的服务名称。
 * @property dataHex 这个服务的服务数据；没有为 null。
 */
data class ServiceItem(val uuid: String, val name: String?, val dataHex: String?, val eddystone: EddystoneFrame?)

/** 十六进制最多显示的字节数，再多的写「…」。 */
const val HEX_PREVIEW_BYTES = 24

fun hexPreview(bytes: BleBytes, max: Int = HEX_PREVIEW_BYTES): String =
    if (bytes.size <= max) bytes.hex() else bytes.slice(0, max).hex() + " …"

fun manufacturerItems(ad: BleAdData?): List<ManufacturerItem> = ad?.manufacturerData.orEmpty().map {
    ManufacturerItem(it.companyId, BleNames.company(it.companyId), hexPreview(it.data), iBeaconOf(it))
}

fun serviceItems(ad: BleAdData?): List<ServiceItem> {
    if (ad == null) return emptyList()
    val data = ad.serviceData.associateBy { it.uuid }
    val uuids = (ad.serviceUuids + ad.serviceData.map { it.uuid }).distinct()
    return uuids.map { uuid ->
        val d = data[uuid]
        ServiceItem(
            uuid = uuid,
            name = BleNames.service(uuid),
            dataHex = d?.takeUnless { it.data.isEmpty() }?.let { hexPreview(it.data) },
            eddystone = d?.let(::eddystoneFrameOf),
        )
    }
}

/**
 * 选中的设备。
 *
 * @property inRange 还在设备表里（最近 10 秒收到过它的广播）。
 * @property silentSeconds 距最近一次收到广播多少秒。
 * @property seenSeconds 这一次出现以来多少秒（第一次到最近一次收到）。
 * @property history 最近 60 秒的信号。
 */
data class BleDetail(
    val device: BleDevice,
    val inRange: Boolean,
    val silentSeconds: Int,
    val seenSeconds: Int,
    val history: List<RssiPoint>,
) {
    val span: RssiSpan get() = rssiSpan(history)
    val manufacturers: List<ManufacturerItem> get() = manufacturerItems(device.advertising)
    val services: List<ServiceItem> get() = serviceItems(device.advertising)
    val translations: List<BleTranslation> get() = translate(device)
}

// ── 页面状态 ──

/**
 * 页面上的操作：扫描开关、排序、筛选、选中的设备。
 *
 * @property running 「停止扫描」没按下。停下时停止扫描（不占用蓝牙、不耗电），表格停在停下那一刻。
 * @property selected 选中的设备地址（详情模式）；null 为列表模式。
 */
data class BleControls(
    val running: Boolean = true,
    val sort: BleSort = BleSort.SIGNAL,
    val filter: BleFilter = BleFilter(),
    val selected: String? = null,
)

/**
 * 蓝牙扫描页的状态。纯数据，预览可以直接构造。
 *
 * @property present 本机有没有低功耗蓝牙。
 * @property scan 扫描状态；还没收到快照（刚进页面、没有权限）为 null。
 * @property total 附近设备（最近 10 秒内有广播的）台数，不受筛选影响。
 * @property strongestDbm 最强的 RSSI（取整）。
 * @property scannedSeconds 一共扫描了多少秒（停下的时间不算）。
 * @property rows 筛选、排序后的行，最多 [BLE_MAX_ROWS] 行。
 * @property matched 筛选后一共几台（可能比 [rows] 多）。
 * @property detail 选中的设备；null 为列表模式。
 * @property extendedScan 最近一次扫描收不收扩展广播（[BleScanSnapshot.extendedScan]）；还不知道为 null。
 */
data class BleScanUiState(
    val present: Boolean = true,
    val running: Boolean = true,
    val scan: BleScanState? = null,
    val failureCode: Int? = null,
    val total: Int = 0,
    val connectable: Int = 0,
    val strongestDbm: Int? = null,
    val scannedSeconds: Int = 0,
    val rows: List<BleRow> = emptyList(),
    val matched: Int = 0,
    val sort: BleSort = BleSort.SIGNAL,
    val filter: BleFilter = BleFilter(),
    val detail: BleDetail? = null,
    val extendedScan: Boolean? = null,
) {
    /** 扫描被系统拦住（蓝牙关着、定位关着、没有权限）：这时「停止扫描」没有意义，按钮不可点。 */
    val blocked: Boolean
        get() = scan == BleScanState.BLUETOOTH_OFF || scan == BleScanState.LOCATION_OFF || scan == BleScanState.NO_PERMISSION

    /** 底部扫描开关可点：在扫描就要能停；已经停下时总能继续。 */
    val canToggle: Boolean get() = present && (!running || !blocked)

    /** 设备列表为空时说什么；有行时为 null。 */
    val emptyReason: BleEmpty?
        get() {
            val broadcastOnly = filter.group == BleKindGroup.BROADCAST_AUDIO
            return when {
                rows.isNotEmpty() -> null
                !running -> BleEmpty.STOPPED
                scan == BleScanState.WAITING -> BleEmpty.WAITING
                scan == BleScanState.FAILED -> BleEmpty.FAILED
                scan == null -> BleEmpty.STARTING
                // 选了「广播音频」而这台手机收不了扩展广播：换个地方也不会有，直接说原因
                broadcastOnly && extendedScan == false -> BleEmpty.BROADCAST_UNSUPPORTED
                // 只按「广播音频」筛、附近有设备但没有一台是：说它本来就少见。还叠了别的筛选条件时照常说「没有符合的」
                broadcastOnly && total > 0 && !filter.copy(group = null).isActive -> BleEmpty.NO_BROADCAST
                total > 0 -> BleEmpty.NO_MATCH
                else -> BleEmpty.NOTHING_YET
            }
        }
}

/** 设备列表为空的几种原因。 */
enum class BleEmpty {
    /** 按了「停止扫描」。 */
    STOPPED,
    WAITING,
    FAILED,
    STARTING,

    /** 选了「广播音频」，本机收不了扩展广播。 */
    BROADCAST_UNSUPPORTED,

    /** 选了「广播音频」，附近有设备但没有广播音频。 */
    NO_BROADCAST,

    /** 附近有设备，都不符合筛选条件。 */
    NO_MATCH,

    /** 正在扫，还没收到任何广播。 */
    NOTHING_YET,
}

/**
 * 把扫描快照和页面操作合成页面状态，同时记着每台设备的信号历史和一共扫描了多久。
 * 不是线程安全的：所有调用都在同一个协程里按顺序来（ViewModel 里把两路输入合并成一条流）。
 */
class BleScanTracker(windowNanos: Long = BLE_HISTORY_WINDOW_NANOS) {
    private val history = BleSignalHistory(windowNanos)
    private var snapshot: BleScanSnapshot? = null
    private var scannedNanos = 0L
    private var lastScanningNanos: Long? = null
    private var selectedCache: BleDevice? = null

    /** 带回差的信号顺序（[stableSignalOrder]），每份快照更新一次。 */
    private var signalOrder: List<String> = emptyList()

    /** 新的一份快照（每秒一份）。 */
    fun onSnapshot(s: BleScanSnapshot) {
        val previous = lastScanningNanos
        if (s.state == BleScanState.SCANNING) {
            if (previous != null) scannedNanos += (s.timestampNanos - previous).coerceIn(0L, MAX_TICK_NANOS)
            lastScanningNanos = s.timestampNanos
        } else {
            lastScanningNanos = null
        }
        snapshot = s
        signalOrder = stableSignalOrder(signalOrder, s.devices)
        history.add(s.timestampNanos, s.devices)
    }

    /** 按了「停止扫描」：停下的这段时间不算进扫描时长。 */
    fun onPaused() {
        lastScanningNanos = null
    }

    /** 权限没了：全部清掉。 */
    fun reset() {
        history.clear()
        snapshot = null
        scannedNanos = 0L
        lastScanningNanos = null
        selectedCache = null
        signalOrder = emptyList()
    }

    fun state(present: Boolean, controls: BleControls, names: Comparator<in String> = chineseOrder()): BleScanUiState {
        val s = snapshot
        val devices = s?.devices.orEmpty()
        val matched = filterAndSort(devices, controls.filter, controls.sort, names, signalOrder)
        return BleScanUiState(
            present = present,
            running = controls.running,
            scan = s?.state,
            failureCode = s?.failureCode,
            total = devices.size,
            connectable = devices.count { it.connectable },
            strongestDbm = devices.maxOfOrNull { it.rssiDbm }?.roundToInt(),
            scannedSeconds = (scannedNanos / NANOS_PER_SECOND).toInt(),
            rows = matched.take(BLE_MAX_ROWS).map(::bleRow),
            matched = matched.size,
            sort = controls.sort,
            filter = controls.filter,
            detail = controls.selected?.let { detail(it, s) },
            extendedScan = s?.extendedScan,
        )
    }

    private fun detail(address: String, s: BleScanSnapshot?): BleDetail? {
        if (s == null) return null
        val live = s.devices.firstOrNull { it.address == address }
        // 离开设备表后先用历史里记着的，历史也过期了用选中时记下的那份
        val device = live ?: history.lastKnown(address) ?: selectedCache?.takeIf { it.address == address } ?: return null
        selectedCache = device
        return BleDetail(
            device = device,
            inRange = live != null,
            silentSeconds = ((s.timestampNanos - device.lastSeenNanos) / NANOS_PER_SECOND).toInt().coerceAtLeast(0),
            seenSeconds = ((device.lastSeenNanos - device.firstSeenNanos) / NANOS_PER_SECOND).toInt().coerceAtLeast(0),
            history = history.points(address),
        )
    }

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000L

        /** 两份快照之间最多算 2 秒：中间断过（退到后台、蓝牙关过）的时间不算扫描时长。 */
        const val MAX_TICK_NANOS = 2_000_000_000L
    }
}

/** 整数 dBm，负号用「−」。 */
fun signed(value: Int): String = if (value < 0) "−${-value}" else value.toString()
