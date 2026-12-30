package dev.toolbox.feature.blescan

import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.EDDYSTONE_UUID
import dev.toolbox.core.source.bluetooth.bleSignalComparator
import dev.toolbox.core.source.bluetooth.eddystoneFrameOf
import dev.toolbox.core.source.bluetooth.iBeaconOf
import dev.toolbox.core.source.bluetooth.macTail
import dev.toolbox.feature.blescan.translate.BleFact
import dev.toolbox.feature.blescan.translate.BleKindGroup
import dev.toolbox.feature.blescan.translate.BleTranslation
import dev.toolbox.feature.blescan.translate.FactLabel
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

/** 页面的三档：周围在广播的低功耗设备；等着配对的经典蓝牙设备（本机没有经典蓝牙时没有这一档）；手机自己当一台设备。 */
enum class BleTab { AROUND, PAIRABLE, SIMULATE }

/** 「种类」筛选的几档，第一档（null）是全部。 */
val BLE_KIND_GROUPS: List<BleKindGroup?> =
    listOf(null, BleKindGroup.AUDIO, BleKindGroup.TRACKER, BleKindGroup.SENSOR, BleKindGroup.BROADCAST_AUDIO)

/**
 * 一台设备的「品牌」：是 iBeacon / Eddystone 信标时写信标类型（比公司名更能说明它是什么），
 * 否则是厂商数据里认得出的第一个公司名，再没有就看服务 UUID 分给了哪家公司；都没有为 null。
 */
fun brandOf(device: BleDevice): String? {
    val ad = device.advertising ?: return null
    if (ad.manufacturerData.any { iBeaconOf(it) != null }) return BRAND_IBEACON
    if (ad.serviceData.any { eddystoneFrameOf(it) != null } || EDDYSTONE_UUID in ad.serviceUuids) return BRAND_EDDYSTONE
    return ad.manufacturerData.firstNotNullOfOrNull { BleNames.company(it.companyId) }
        ?: (ad.serviceUuids + ad.serviceData.map { it.uuid }).firstNotNullOfOrNull(BleNames::member)
}

/** 设备自己说的种类（外观编号），没说时按它提供的服务猜；都没有为 null。 */
fun kindOf(device: BleDevice): String? {
    val ad = device.advertising ?: return null
    return ad.appearance?.let(BleNames::appearance) ?: BleNames.kindOfServices(ad.serviceUuids)
}

const val BRAND_IBEACON = "iBeacon"
const val BRAND_EDDYSTONE = "Eddystone"

/**
 * 一台设备的广播认出来了什么。
 *
 * @property translations 见 [translate]。
 * @property kind 见 [kindOf]。
 * @property brand 见 [brandOf]。
 */
class BleIdentity(val translations: List<BleTranslation>, val kind: String?, val brand: String?) {
    /** 没有名称时用它当名称：认出来的格式、种类、品牌，依次取第一个有的；都没有就是「未识别」，为 null。 */
    val name: String? get() = translations.firstOrNull()?.rowTitle ?: kind ?: brand
}

fun identify(device: BleDevice): BleIdentity = BleIdentity(translate(device), kindOf(device), brandOf(device))

/**
 * 记着每台设备认出来的东西和它在表格里的那一行。快照每秒一份，多数设备只是信号变了、广播内容没变：
 * 认出来的照旧用上次的，不用每秒把几十台重新翻译一遍；行写出来和上次一样时给同一个对象，界面比一下引用就知道不用动它。
 *
 * 不是线程安全的，和 [BleScanTracker] 一样只在收集快照的那一个协程里用。
 */
class BleIdentities {
    private class Known(val content: BleAdData?, val name: String?, val interval: Int?, val identity: BleIdentity, var row: BleRow)

    private val known = HashMap<String, Known>()

    /** 记着几台设备。 */
    val size: Int get() = known.size

    fun of(device: BleDevice): BleIdentity = lookUp(device).identity

    fun row(device: BleDevice): BleRow {
        val k = lookUp(device)
        val rssi = device.rssiDbm.roundToInt()
        if (rssi != k.row.rssiDbm || device.connectable != k.row.connectable) {
            k.row = k.row.copy(rssiDbm = rssi, fraction = signalFraction(rssi), connectable = device.connectable)
        }
        return k.row
    }

    /** 不在 [devices] 里的忘掉。 */
    fun retain(devices: List<BleDevice>) {
        known.keys.retainAll(devices.mapTo(HashSet(devices.size * 2)) { it.address })
    }

    internal fun retainAddresses(addresses: Set<String>) {
        known.keys.retainAll(addresses)
    }

    fun clear() = known.clear()

    /** 认的时候只看广播内容、名称和周期广播间隔（[translate]、[kindOf]、[brandOf]），这三样没变就不用重认。 */
    private fun lookUp(device: BleDevice): Known {
        val k = known[device.address]
        if (k != null && k.content == device.advertising && k.name == device.name && k.interval == device.periodicIntervalMillis) return k
        val identity = identify(device)
        return Known(device.advertising, device.name, device.periodicIntervalMillis, identity, bleRow(device, identity))
            .also { known[device.address] = it }
    }
}

/** @param identity 从哪儿取认出来的东西；要按种类筛、按字搜时才取。 */
fun matchesFilter(device: BleDevice, filter: BleFilter, identity: (BleDevice) -> BleIdentity = ::identify): Boolean {
    if (filter.connectableOnly && !device.connectable) return false
    val min = filter.minRssiDbm
    if (min != null && device.rssiDbm.roundToInt() < min) return false
    val q = filter.query.trim()
    val group = filter.group
    if (q.isEmpty() && group == null) return true
    val known = identity(device)
    if (group != null && known.translations.none { it.kind.group == group }) return false
    if (q.isEmpty()) return true
    return (listOfNotNull(device.name, known.kind, known.brand, macTail(device.address)) + translationKeywords(known.translations))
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
    // 广播快照本来就按信号、地址排过；单测和其他调用方也可传未排序的列表。
    val sorted = if ((1 until devices.size).all { bleSignalComparator.compare(devices[it - 1], devices[it]) <= 0 }) {
        devices
    } else {
        devices.sortedWith(bleSignalComparator)
    }
    val rssi = HashMap<String, Int>(devices.size * 2)
    for (d in devices) rssi[d.address] = d.rssiDbm.roundToInt()
    val unchanged = previous.size == sorted.size && previous.indices.all { previous[it] == sorted[it].address }
    if (rssi.size == devices.size && (previous.isEmpty() || unchanged)) return sorted.map { it.address }

    val order = ArrayList<String>(devices.size)
    val level = IntArray(devices.size)
    val known = HashSet<String>(devices.size * 2)
    for (a in previous) {
        val r = rssi[a] ?: continue
        if (known.add(a)) {
            level[order.size] = r
            order.add(a)
        }
    }
    // 新来的从强到弱。上次插入点之前的都至少一样强，不用从头再找。
    var at = 0
    var last = Int.MAX_VALUE
    for (d in sorted) {
        val address = d.address
        if (address in known) continue
        val r = rssi.getValue(address)
        if (r > last) at = 0 // 外部列表有重复地址时，以该地址的最后一条为准。
        while (at < order.size && level[at] >= r) at++
        if (at < order.size) level.copyInto(level, at + 1, at, order.size)
        level[at] = r
        order.add(at, address)
        at++
        last = r
    }

    // 回差规则和调整次序保持不变；只比较已取整的信号，内层不用反复查地址表。
    var changed = true
    while (changed) {
        changed = false
        for (j in 1 until order.size) {
            val r = level[j]
            var target = -1
            var i = j - 1
            while (i >= 0 && level[i] < r) {
                val margin = if (i == j - 1) hysteresisDb else 2 * hysteresisDb
                if (r - level[i] > margin) target = i
                i--
            }
            if (target >= 0) {
                order.add(target, order.removeAt(j))
                level.copyInto(level, target + 1, target, j)
                level[target] = r
                changed = true
            }
        }
    }
    return order
}

/** 扫描和寻物共用。快照里的地址唯一，按回差顺序取设备即可，不必用名次再排一遍。 */
internal class SignalSequence {
    var addresses: List<String> = emptyList()
        private set
    var rows: List<BleDevice> = emptyList()
        private set

    // 重复地址在下一次计算时可能合并，只有地址唯一的快照可以整表复用。
    var reusable = false
        private set

    fun update(devices: List<BleDevice>, identities: BleIdentities) {
        addresses = stableSignalOrder(addresses, devices)
        val index = HashMap<String, BleDevice>(devices.size * 2)
        for (d in devices) index[d.address] = d
        identities.retainAddresses(index.keys)
        reusable = index.size == devices.size
        rows = when {
            // 外部输入若有重复地址，仍按原来的名次、信号和地址排序，保留所有行。
            !reusable -> sortDevices(devices, BleSort.SIGNAL, naturalOrder<String>(), addresses)
            devices.indices.all { devices[it].address == addresses[it] } -> devices
            else -> addresses.map { index.getValue(it) }
        }
    }

    fun clear() {
        reusable = false
        addresses = emptyList()
        rows = emptyList()
    }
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
    identity: (BleDevice) -> BleIdentity = ::identify,
): List<BleDevice> = sortDevices(devices.filter { matchesFilter(it, filter, identity) }, sort, names, signalOrder)

/**
 * 表格的一行。
 *
 * @property key 完整地址，只用作行的键和选中的设备，不上屏。
 * @property name 广播名称；没有为 null，界面写「未命名」。
 * @property tail 地址末两段（「3A:9F」）。
 * @property fraction 信号条的长度（0.04–1）：−100 dBm 最短，−40 dBm 满格（同设计稿）。
 * @property brand 认出来的是什么（[BleIdentity.name]）；null 就是未识别。
 * @property maker [brand] 写的是种类时，再写是哪家的。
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
    val maker: String? = null,
    val facts: List<BleFact> = emptyList(),
) {
    /** 没有名称，也认不出是什么。 */
    val unknown: Boolean get() = name == null && brand == null
}

/** 行里最多写几项读数：再多一行就放不下了。 */
const val BLE_ROW_FACTS = 2

fun signalFraction(rssiDbm: Int): Float = ((rssiDbm + 100) / 60f).coerceIn(0.04f, 1f)

fun bleRow(device: BleDevice, identity: BleIdentity = identify(device)): BleRow {
    val rssi = device.rssiDbm.roundToInt()
    val first = identity.translations.firstOrNull()
    return BleRow(
        key = device.address,
        name = device.name,
        tail = macTail(device.address),
        rssiDbm = rssi,
        fraction = signalFraction(rssi),
        connectable = device.connectable,
        brand = identity.name,
        maker = identity.brand.takeIf { first == null && identity.kind != null },
        facts = rowFacts(first?.facts.orEmpty()),
    )
}

/**
 * 行里写哪几项：单独的电量排到最后（稳定排序，其余保持解码时的先后）。BTHome、米家的对象常常先发电量，
 * 照原顺序取前两项，温湿度计就只剩「电量 · 温度」，把说明它是什么的湿度挤掉了。
 */
internal fun rowFacts(facts: List<BleFact>): List<BleFact> =
    facts.filter { it.inRow }.sortedBy { it.label == FactLabel.BATTERY }.take(BLE_ROW_FACTS)

/** 主读数区固定画几根柱子：设备来来去去时柱子的位置和宽度不变。 */
const val BLE_COLUMNS = 16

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
        // 仅按实际到达的点数扩容。间隔小于一秒、窗口自定义或同一时刻的多点都不会被截掉。
        private var times = LongArray(4)
        private var values = FloatArray(4)
        private var first = 0
        var size = 0
            private set
        var present = false
        var heardNanos = Long.MIN_VALUE
        var device: BleDevice? = null

        private fun index(offset: Int) = (first + offset) and (times.size - 1)

        fun append(timeNanos: Long, value: Float) {
            if (size == times.size) {
                val t = LongArray(size * 2)
                val v = FloatArray(size * 2)
                for (i in 0 until size) {
                    val old = index(i)
                    t[i] = times[old]
                    v[i] = values[old]
                }
                times = t
                values = v
                first = 0
            }
            val slot = index(size)
            times[slot] = timeNanos
            values[slot] = value
            size++
        }

        fun gap(timeNanos: Long) {
            if (size > 0 && !values[index(size - 1)].isNaN()) append(timeNanos, Float.NaN)
        }

        fun prune(nowNanos: Long, windowNanos: Long) {
            while (size > 0 && (nowNanos - times[first] > windowNanos || values[first].isNaN())) {
                first = index(1)
                size--
            }
        }

        fun points() = List(size) { i ->
            val slot = index(i)
            RssiPoint(times[slot] / 1_000_000L, values[slot])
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
        for (d in devices) {
            val t = tracks.getOrPut(d.address) { Track() }
            t.present = true
            t.device = d
            if (d.lastSeenNanos > t.heardNanos) {
                t.heardNanos = d.lastSeenNanos
                t.append(nowNanos, d.rssiDbm)
            }
        }
        val it = tracks.values.iterator()
        while (it.hasNext()) {
            val t = it.next()
            val inTable = t.present
            t.present = false
            if (!inTable) t.gap(nowNanos)
            t.prune(nowNanos, windowNanos)
            if (!inTable && t.size == 0) it.remove()
        }
    }

    /** 一台设备的点（时间是毫秒，0 最旧）；没有记录为空。 */
    fun points(address: String): List<RssiPoint> = tracks[address]?.points().orEmpty()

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

/** 十六进制最多显示的字节数，再多的写「…」。 */
const val HEX_PREVIEW_BYTES = 24

fun hexPreview(bytes: BleBytes, max: Int = HEX_PREVIEW_BYTES): String =
    if (bytes.size <= max) bytes.hex() else bytes.slice(0, max).hex() + " …"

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
    val segments: List<SegmentItem> get() = segmentItems(device.advertising)
    val translations: List<BleTranslation> get() = translate(device)
}

// ── 页面状态 ──

/**
 * 页面上的操作：扫描开关、排序、筛选、选中的设备。
 *
 * @property running 「停止扫描」没按下。停下时停止扫描（不占用蓝牙、不耗电），表格停在停下那一刻。
 * @property selected 选中的设备地址（详情模式）；null 为列表模式。
 * @property showUnknown 列表最下面「未识别」那一行展开了。
 */
data class BleControls(
    val running: Boolean = true,
    val sort: BleSort = BleSort.SIGNAL,
    val filter: BleFilter = BleFilter(),
    val selected: String? = null,
    val showUnknown: Boolean = false,
)

/**
 * 蓝牙扫描页的状态。纯数据，预览可以直接构造。
 *
 * @property present 本机有没有低功耗蓝牙。
 * @property scan 扫描状态；还没收到快照（刚进页面、没有权限）为 null。
 * @property total 附近设备（最近 10 秒内有广播的）台数，不受筛选影响。
 * @property levels 主读数区那排柱子：筛选后最强的几台的信号（取整的 dBm），从强到弱，最多 [BLE_COLUMNS] 台。
 * @property rows 筛选、排序后的行，最多 [BLE_MAX_ROWS] 行。认不出的不在里面；正在搜索时例外，搜到什么都列出来。
 * @property unknownCount 收在最下面一行里的「未识别」有几台。
 * @property unknownRows 「未识别」展开后的行；收着时为空。和 [rows] 合起来最多 [BLE_MAX_ROWS] 行。
 * @property showUnknown 「未识别」展开了。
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
    val levels: List<Int> = emptyList(),
    val rows: List<BleRow> = emptyList(),
    val unknownCount: Int = 0,
    val unknownRows: List<BleRow> = emptyList(),
    val showUnknown: Boolean = false,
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

    val listEmpty: Boolean get() = rows.isEmpty() && unknownCount == 0

    /** 画出来几行（不算「未识别」那一行）。 */
    val shownRows: Int get() = rows.size + unknownRows.size

    /** 该列的没有列全：超过了 [BLE_MAX_ROWS]。 */
    val capped: Boolean get() = shownRows < matched - (if (showUnknown) 0 else unknownCount)

    /** 设备列表为空时说什么；有行时为 null。 */
    val emptyReason: BleEmpty?
        get() {
            val broadcastOnly = filter.group == BleKindGroup.BROADCAST_AUDIO
            return when {
                !listEmpty -> null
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
 * 把扫描快照和页面操作合成页面状态，同时记着每台设备的信号历史。
 * 不是线程安全的：所有调用都在同一个协程里按顺序来（ViewModel 里把两路输入合并成一条流）。
 */
class BleScanTracker(windowNanos: Long = BLE_HISTORY_WINDOW_NANOS) {
    private val history = BleSignalHistory(windowNanos)
    private val identities = BleIdentities()
    private val chinese: Comparator<in String> by lazy(LazyThreadSafetyMode.NONE) { chineseOrder() }
    private var snapshot: BleScanSnapshot? = null
    private var selectedCache: BleDevice? = null

    private val order = SignalSequence()
    private var listing: Listing? = null

    private class Listing(
        val filter: BleFilter,
        val sort: BleSort,
        val names: Comparator<in String>,
        val rows: List<BleRow>,
        val levels: List<Int>,
        val unknown: List<BleRow>,
        val unknownCount: Int,
        val matched: Int,
    )

    /** 新的一份快照（每秒一份）。 */
    fun onSnapshot(s: BleScanSnapshot) {
        // 设备表在更新时才替换。时间和历史仍每秒推进，不能和列表一起跳过。
        if (snapshot?.devices !== s.devices || !order.reusable) {
            order.update(s.devices, identities)
            listing = null
        }
        snapshot = s
        history.add(s.timestampNanos, s.devices)
    }

    /** 权限没了：全部清掉。 */
    fun reset() {
        history.clear()
        identities.clear()
        snapshot = null
        selectedCache = null
        order.clear()
        listing = null
    }

    /** @param names 按名称排时用的顺序；null 是中文按拼音（[chineseOrder]）。 */
    fun state(present: Boolean, controls: BleControls, names: Comparator<in String>? = null): BleScanUiState {
        val s = snapshot
        val devices = s?.devices.orEmpty()
        // 按信号、按出现先后排时用不到名称的顺序，不为它建 Collator
        val byName: Comparator<in String> = when {
            controls.sort != BleSort.NAME -> naturalOrder<String>()
            names != null -> names
            else -> chinese
        }
        val list = listing?.takeIf { it.filter == controls.filter && it.sort == controls.sort && it.names === byName }
            ?: buildListing(devices, controls, byName).also { listing = it }
        return BleScanUiState(
            present = present,
            running = controls.running,
            scan = s?.state,
            failureCode = s?.failureCode,
            total = devices.size,
            levels = list.levels,
            rows = list.rows,
            unknownCount = list.unknownCount,
            unknownRows = if (controls.showUnknown) list.unknown else emptyList(),
            showUnknown = controls.showUnknown,
            matched = list.matched,
            sort = controls.sort,
            filter = controls.filter,
            detail = controls.selected?.let { detail(it, s) },
            extendedScan = s?.extendedScan,
        )
    }

    private fun buildListing(devices: List<BleDevice>, controls: BleControls, names: Comparator<in String>): Listing {
        val filter = controls.filter
        val matched = when {
            controls.sort != BleSort.SIGNAL -> filterAndSort(devices, filter, controls.sort, names, order.addresses, identities::of)
            filter.isActive -> order.rows.filter { matchesFilter(it, filter, identities::of) }
            else -> order.rows
        }
        // 搜索时不折叠。数量和信号柱用全部结果，只有画在屏幕上的两组行受原来的上限约束。
        val folds = filter.query.isBlank()
        val known = ArrayList<BleRow>(minOf(matched.size, BLE_MAX_ROWS))
        val unknown = ArrayList<BleRow>()
        var unknownCount = 0
        val strength = IntArray(matched.size)
        for ((i, device) in matched.withIndex()) {
            val row = identities.row(device)
            strength[i] = row.rssiDbm
            if (folds && row.unknown) {
                unknownCount++
                if (known.size + unknown.size < BLE_MAX_ROWS) unknown.add(row)
            } else if (known.size < BLE_MAX_ROWS) {
                known.add(row)
            }
        }
        strength.sort()
        val levels = List(minOf(BLE_COLUMNS, strength.size)) { strength[strength.lastIndex - it] }
        val visible = if (unknown.size + known.size <= BLE_MAX_ROWS) unknown else unknown.take(BLE_MAX_ROWS - known.size)
        return Listing(filter, controls.sort, names, known, levels, visible, unknownCount, matched.size)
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
    }
}

/** 整数 dBm，负号用「−」。 */
fun signed(value: Int): String = if (value < 0) "−${-value}" else value.toString()
