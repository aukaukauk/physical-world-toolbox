package dev.toolbox.feature.wifisignal

import dev.toolbox.core.source.wifi.WifiAccessPoint
import kotlin.math.roundToInt

/*
 * 热点详情（路由器身份证）的模型：厂商、芯片方案、同一台路由器的其他网络。纯计算，单元测试覆盖。
 */

/** 详情里这个热点现在的情况。 */
enum class ApDetailStatus {
    /** 当前连接的就是它。 */
    CONNECTED,

    /** 这次扫描结果里有它。 */
    NEARBY,

    /** 这次扫描结果里没有它，显示的是上次的。 */
    GONE,
}

/** 厂商查得怎么样。 */
enum class ApVendorKind {
    /** 厂商表里查到了。 */
    FOUND,

    /** 本地管理地址，去掉那一位以后查到了（猜的）。 */
    GUESSED,

    /** 本地管理地址，去掉那一位也查不到。 */
    LOCAL,

    /** 不是本地管理地址，厂商表里却没有：没公开名字的，或者表做好以后才登记的。 */
    NOT_IN_TABLE,
}

/**
 * 厂商一格。
 *
 * @property name 厂商名；[ApVendorKind.FOUND]、[ApVendorKind.GUESSED] 时有。
 * @property oui 地址前三字节，「A4:2B:B0」。
 */
data class ApVendor(val kind: ApVendorKind, val name: String?, val oui: String)

/**
 * 一个热点的详情。
 *
 * @property ap 这个热点（[ApDetailStatus.GONE] 时是最后一次扫到的样子）。
 * @property vendor 厂商；地址格式不对、厂商表还没读好为 null。
 * @property chipset 按厂商自定义元素猜的芯片方案。
 * @property osTooOld 系统太旧（Android 10）读不到信息元素，只能按地址查厂商。
 * @property siblings 同一台路由器的其他网络（按地址相近猜的），按频段、信号排。
 * @property liveRssiDbm 当前连接的实时信号（连接信息里的，比扫描结果新得多）；不是当前连接、或连接信息里没有时为 null。
 * @property ageSeconds [ap] 这条扫描结果是几秒前扫到的；不知道为 null。
 */
data class ApDetail(
    val ap: WifiAccessPoint,
    val status: ApDetailStatus,
    val vendor: ApVendor?,
    val chipset: String?,
    val osTooOld: Boolean,
    val siblings: List<WifiAccessPoint>,
    val liveRssiDbm: Int? = null,
    val ageSeconds: Long? = null,
) {
    /** 读数区的大字：当前连接用实时信号，其余用扫描结果里的（这时要配上 [ageSeconds]）。 */
    val rssiDbm: Int get() = liveRssiDbm ?: ap.rssiDbm
}

/** 读信息元素要 Android 11（API 30）。 */
private const val API_INFORMATION_ELEMENTS = 30

/**
 * 详情。
 *
 * @param all 这次扫描的全部热点（找同一台路由器的其他网络）。
 * @param sdkInt 系统版本（`Build.VERSION.SDK_INT`）。
 * @param liveRssiDbm 当前连接的实时信号；[ap] 是当前连接时才用。
 * @param nowNanos 这次扫描快照的时间（`elapsedRealtimeNanos`），算结果多旧；不知道为 null。
 */
fun apDetail(
    ap: WifiAccessPoint,
    all: List<WifiAccessPoint>,
    connectedBssid: String?,
    oui: OuiIndex?,
    sdkInt: Int,
    liveRssiDbm: Int? = null,
    nowNanos: Long? = null,
): ApDetail {
    val connected = connectedBssid != null && ap.bssid.equals(connectedBssid, ignoreCase = true)
    return ApDetail(
        ap = ap,
        status = if (connected) ApDetailStatus.CONNECTED else ApDetailStatus.NEARBY,
        vendor = oui?.let { vendorOf(ap.bssid, it) },
        chipset = ap.beacon?.vendorOuis?.firstNotNullOfOrNull(ChipMarks::name),
        osTooOld = ap.beacon == null && sdkInt < API_INFORMATION_ELEMENTS,
        siblings = all
            .filter { !it.bssid.equals(ap.bssid, ignoreCase = true) && sameDevice(it.bssid, ap.bssid) }
            .sortedWith(compareBy<WifiAccessPoint> { it.frequencyMhz }.thenByDescending { it.rssiDbm }.thenBy { it.bssid }),
        liveRssiDbm = liveRssiDbm?.takeIf { connected },
        ageSeconds = scanAgeSeconds(ap, nowNanos),
    )
}

/** [ap] 这条扫描结果到 [nowNanos] 有几秒；时间不知道为 null。 */
fun scanAgeSeconds(ap: WifiAccessPoint, nowNanos: Long?): Long? {
    if (nowNanos == null || ap.lastSeenNanos <= 0L) return null
    return ((nowNanos - ap.lastSeenNanos) / 1_000_000_000L).coerceAtLeast(0L)
}

/**
 * 详情页这一次该显示什么。
 * 选中的热点在这次的扫描结果里就用新的；不在了就保留上一次的数据，标成「这次没扫到」；之前也没有（选中前就没了）为 null。
 * 保留的那份不再用实时信号（标签说的是「显示的是上次的」），结果多旧按这次的时间重算。
 *
 * @param liveRssiDbm 当前连接的实时信号。
 * @param nowNanos 这次扫描快照的时间。
 */
fun detailFor(
    selectedBssid: String?,
    aps: List<WifiAccessPoint>,
    connectedBssid: String?,
    oui: OuiIndex?,
    sdkInt: Int,
    last: ApDetail?,
    liveRssiDbm: Int? = null,
    nowNanos: Long? = null,
): ApDetail? {
    if (selectedBssid == null) return null
    val ap = aps.firstOrNull { it.bssid.equals(selectedBssid, ignoreCase = true) }
    if (ap != null) return apDetail(ap, aps, connectedBssid, oui, sdkInt, liveRssiDbm, nowNanos)
    return last?.takeIf { it.ap.bssid.equals(selectedBssid, ignoreCase = true) }?.let {
        it.copy(
            status = ApDetailStatus.GONE,
            // 它消失的时候，厂商表可能还没读好
            vendor = it.vendor ?: oui?.let { table -> vendorOf(it.ap.bssid, table) },
            liveRssiDbm = null,
            ageSeconds = scanAgeSeconds(it.ap, nowNanos),
        )
    }
}

/** 地址 → 厂商一格。先直接查；本地管理地址查去掉那一位以后的前缀。 */
fun vendorOf(bssid: String, oui: OuiIndex): ApVendor? {
    val prefix = OuiMath.ouiOf(bssid) ?: return null
    val text = OuiMath.ouiText(prefix)
    if (!OuiMath.isLocal(bssid)) {
        val name = oui.vendor(prefix)
        return ApVendor(if (name != null) ApVendorKind.FOUND else ApVendorKind.NOT_IN_TABLE, name, text)
    }
    val guess = oui.vendor(OuiMath.withoutLocalBit(prefix))
    return ApVendor(if (guess != null) ApVendorKind.GUESSED else ApVendorKind.LOCAL, guess, text)
}

/**
 * 是同一台路由器的另一个网络（按地址猜）：一台路由器的几个网络（2.4 / 5 GHz、访客网络）的地址常常只差第一个字节
 * （置本地管理位派生出来的）或最后一个字节（顺序加一），中间四个字节相同。两个地址相同也算。
 */
fun sameDevice(a: String, b: String): Boolean {
    val x = OuiMath.bytesOf(a) ?: return false
    val y = OuiMath.bytesOf(b) ?: return false
    return (1..4).all { x[it] == y[it] }
}

/**
 * 芯片方案的厂商标记：路由器在信标里带的厂商自定义元素，其 OUI 多半是无线芯片厂的。
 * 前缀都对过 IEEE 的登记（00:90:4C 登记名是 Broadcom 收购的 Epigram，00:03:7F 是 Qualcomm 收购的 Atheros）。
 */
object ChipMarks {
    private val marks: Map<Int, String> = mapOf(
        0x001018 to "Broadcom",
        0x00904C to "Broadcom",
        0x00037F to "Qualcomm",
        0x8CFDF0 to "Qualcomm",
        0x000CE7 to "MediaTek",
        0x000C43 to "MediaTek",
        0x00E04C to "Realtek",
        0x005043 to "Marvell",
    )

    fun name(oui: Int): String? = marks[oui]
}

/** 占用率（0–1）→ 整数百分比。 */
fun utilizationPercent(utilization: Float): Int = (utilization.coerceIn(0f, 1f) * 100f).roundToInt()
