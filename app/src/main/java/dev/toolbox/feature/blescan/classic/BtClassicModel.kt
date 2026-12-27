package dev.toolbox.feature.blescan.classic

import dev.toolbox.core.source.bluetooth.macTail
import java.util.Locale

/*
 * 经典蓝牙页的数据：设备表怎么归并、排序，页面状态怎么从中算出来。纯 Kotlin，结果只留在内存里。
 */

/** 设备走哪种蓝牙。 */
enum class BtType { CLASSIC, DUAL, LE }

/** 和本机的配对状态。 */
enum class BtBond { NONE, BONDING, BONDED }

/**
 * 系统报来的一台设备（一次发现，或者已配对设备表里的一项）。除地址外，拿不到的都是 null。
 *
 * @property address 完整地址，只当键用，不上屏。
 * @property cod 设备类别，24 位。
 * @property type 要连接权限才读得到；没有权限时为 null。
 * @property bond 要连接权限才读得到；没有权限时为 null（不是「没配对」）。
 * @property uuids 系统记着的服务 UUID，要连接权限；没有为 null。
 */
data class BtSighting(
    val address: String,
    val name: String? = null,
    val cod: Int? = null,
    val rssiDbm: Int? = null,
    val type: BtType? = null,
    val bond: BtBond? = null,
    val uuids: List<String>? = null,
)

/**
 * 设备表里的一台：各次报来的内容合在一起。
 *
 * @property rssiDbm 最近一次发现时的信号；从没在发现里见到过为 null。
 * @property lastRound 最近一次是在第几轮发现里见到的；0 是没见到过（只在已配对表里）。
 * @property uuids 系统记着的或刚查到的服务 UUID；还没有为 null。
 */
data class BtDevice(
    val address: String,
    val name: String? = null,
    val cod: Int? = null,
    val rssiDbm: Int? = null,
    val lastRound: Int = 0,
    val type: BtType? = null,
    val bond: BtBond? = null,
    val uuids: List<String>? = null,
) {
    val bonded: Boolean get() = bond == BtBond.BONDED
}

/** 设备表：键是大写的完整地址。 */
typealias BtDevices = Map<String, BtDevice>

/** 地址统一成大写再当键。 */
fun btKey(address: String): String = address.trim().uppercase(Locale.ROOT)

/** 这台算不算「在附近」：这一轮或上一轮发现里见到过。新一轮刚开始时上一轮的结果还算数，列表不会每轮清空一次。 */
fun BtDevice.nearby(round: Int): Boolean = lastRound > 0 && lastRound >= round - 1

/** 新报来的内容并进一台设备：报了的换成新的，没报的留着原来的。 */
private fun BtDevice.merged(s: BtSighting): BtDevice = copy(
    name = s.name?.takeIf { it.isNotBlank() } ?: name,
    cod = s.cod ?: cod,
    rssiDbm = s.rssiDbm ?: rssiDbm,
    type = s.type ?: type,
    bond = s.bond ?: bond,
    uuids = s.uuids ?: uuids,
)

/** 第 [round] 轮发现里见到了一台：按地址并进表里，记下这一轮。 */
fun BtDevices.seen(s: BtSighting, round: Int): BtDevices {
    val key = btKey(s.address)
    val device = (this[key] ?: BtDevice(key)).merged(s).copy(lastRound = round)
    return this + (key to device)
}

/** 表里已有的一台有了新内容（名称、配对状态、服务 UUID）；表里没有这台时不加。 */
fun BtDevices.updated(s: BtSighting): BtDevices {
    val key = btKey(s.address)
    val device = this[key] ?: return this
    return this + (key to device.merged(s))
}

/**
 * 换上系统现在的已配对设备表：表里的都标成已配对（没在发现里见到的也加进来）；
 * 原来标着已配对、现在不在表里的改成没配对。
 */
fun BtDevices.withBonded(bonded: List<BtSighting>): BtDevices {
    val keys = bonded.mapTo(HashSet()) { btKey(it.address) }
    val result = LinkedHashMap<String, BtDevice>(size + bonded.size)
    for ((key, device) in this) {
        result[key] = if (device.bonded && key !in keys) device.copy(bond = BtBond.NONE) else device
    }
    for (s in bonded) {
        val key = btKey(s.address)
        result[key] = (result[key] ?: BtDevice(key)).merged(s.copy(rssiDbm = null)).copy(bond = BtBond.BONDED)
    }
    return result
}

/**
 * 第 [round] 轮开始时清一次：没配对、又不在附近的拿掉。已配对的一直留着；[keep]（正开着详情的那台）也留着。
 */
fun BtDevices.pruned(round: Int, keep: String? = null): BtDevices =
    filter { (key, device) -> device.bonded || device.nearby(round) || key == keep }

/**
 * 列表里的一行。
 *
 * @property key 完整地址，只当键用。
 * @property tail 地址末两段。
 * @property rssiDbm 在附近时最近一次的信号；不在附近（只是已配对）为 null，界面写「—」。
 */
data class BtRow(
    val key: String,
    val name: String?,
    val tail: String,
    val kind: BtKind?,
    val bonded: Boolean,
    val rssiDbm: Int?,
)

/**
 * 设备表排成列表：在附近的按信号从强到弱在前（没报信号的排在有信号的后面），只是已配对、没在附近的按名称在后。
 * 同样的再按地址排，顺序不会乱跳。
 */
fun btRows(devices: Collection<BtDevice>, round: Int): List<BtRow> {
    val (near, away) = devices.partition { it.nearby(round) }
    val nearSorted = near.sortedWith(compareByDescending<BtDevice> { it.rssiDbm ?: Int.MIN_VALUE }.thenBy { it.address })
    val awaySorted = away.sortedWith(
        compareBy<BtDevice> { it.name == null }.thenBy { it.name.orEmpty().lowercase(Locale.ROOT) }.thenBy { it.address },
    )
    return nearSorted.map { it.row(near = true) } + awaySorted.map { it.row(near = false) }
}

private fun BtDevice.row(near: Boolean) = BtRow(
    key = address,
    name = name,
    tail = macTail(address),
    kind = cod?.let(::btKind),
    bonded = bonded,
    rssiDbm = rssiDbm.takeIf { near },
)

/** 主读数区里的一台设备。[key] 是完整地址，只当键用；[near] 为 false 的只是配对过，现在不在附近。 */
data class BtIcon(val key: String, val kind: BtKind?, val near: Boolean)

/** 主读数区最多画几台：四个一行，两行。 */
const val BT_ICONS = 8

/** 在附近的在前，各按进设备表的先后：信号变化、又见到一次都不换位置。 */
fun btIcons(devices: Collection<BtDevice>, round: Int): List<BtIcon> =
    devices.map { BtIcon(it.address, it.cod?.let(::btKind), it.nearby(round)) }.sortedByDescending { it.near }.take(BT_ICONS)

/**
 * 点开的那台设备的详情。
 *
 * @property rssiDbm 最近一次发现时的信号（不在附近了也留着上一次的）；从没见到过为 null。
 * @property cod 设备类别写成「0x5A020C」；系统没给为 null。
 * @property services SDP 服务；没有连接权限、还没查到时是空表，界面不画这一块。
 */
data class BtDetail(
    val address: String,
    val name: String?,
    val tail: String,
    val kind: BtKind?,
    val type: BtType?,
    val bond: BtBond?,
    val rssiDbm: Int?,
    val cod: String?,
    val serviceClasses: List<BtServiceClass>,
    val services: List<BtService>,
)

private fun BtDevice.detail() = BtDetail(
    address = address,
    name = name,
    tail = macTail(address),
    kind = cod?.let(::btKind),
    type = type,
    bond = bond,
    rssiDbm = rssiDbm,
    cod = cod?.let(::btCodHex),
    serviceClasses = cod?.let(::btServiceClasses).orEmpty(),
    services = uuids?.let(::btServices).orEmpty(),
)

/**
 * 页面背后的全部状态，ViewModel 只改它，界面状态由 [toUi] 算出来。
 *
 * @property present 本机有经典蓝牙。
 * @property running 用户开着扫描（一轮接一轮）。
 * @property failed 上一次开始扫描被系统拒了；再开始时清掉。
 * @property round 现在是第几轮；0 是还没开始过。
 * @property roundsDone 跑完了几轮。
 * @property selected 开着详情的那台的地址。
 * @property connect 有连接权限（读得到已配对设备和它们的服务）。
 */
data class BtSession(
    val present: Boolean = true,
    val bluetoothOn: Boolean = true,
    val running: Boolean = false,
    val failed: Boolean = false,
    val round: Int = 0,
    val roundsDone: Int = 0,
    val devices: BtDevices = emptyMap(),
    val selected: String? = null,
    val connect: Boolean = false,
)

/**
 * 页面状态。
 *
 * @property counted 台数有没有数：开始过，而且已经见到设备或跑完过一轮。为 false 时读数都是「—」。
 * @property nearby 在附近的台数。
 * @property icons 主读数区画的设备，最多 [BT_ICONS] 台。
 * @property detail 不为 null 时页面是详情模式。
 */
data class BtClassicUiState(
    val present: Boolean = true,
    val bluetoothOn: Boolean = true,
    val running: Boolean = false,
    val failed: Boolean = false,
    val round: Int = 0,
    val counted: Boolean = false,
    val nearby: Int = 0,
    val icons: List<BtIcon> = emptyList(),
    val rows: List<BtRow> = emptyList(),
    val detail: BtDetail? = null,
    val connect: Boolean = false,
)

/** 从 [BtSession] 算出页面状态。 */
fun BtSession.toUi(): BtClassicUiState {
    val near = devices.values.filter { it.nearby(round) }
    return BtClassicUiState(
        present = present,
        bluetoothOn = bluetoothOn,
        running = running,
        failed = failed,
        round = round,
        counted = round > 0 && (near.isNotEmpty() || roundsDone > 0),
        nearby = near.size,
        icons = btIcons(devices.values, round),
        rows = btRows(devices.values, round),
        detail = selected?.let { devices[it] }?.detail(),
        connect = connect,
    )
}

/** 带符号的整数，负号用 U+2212（「−63」）。 */
fun btSigned(value: Int): String = if (value < 0) "−${-value}" else value.toString()
