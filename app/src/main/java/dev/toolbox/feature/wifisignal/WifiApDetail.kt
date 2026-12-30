package dev.toolbox.feature.wifisignal

import dev.toolbox.core.source.wifi.WifiAccessPoint
import kotlin.math.roundToInt

/*
 * 热点详情（路由器身份证）的模型：厂商、同一台路由器的其他网络。纯计算，单元测试覆盖。
 */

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
 * @property ap 这个热点（这次没扫到时是最后一次扫到的样子）。
 * @property vendor 厂商；地址格式不对、厂商表还没读好为 null。
 * @property siblings 同一台路由器的其他网络（按地址相近猜的），按频段、信号排。
 * @property liveRssiDbm 当前连接的实时信号（连接信息里的，比扫描结果新得多）；不是当前连接、或连接信息里没有时为 null。
 * @property ageSeconds [ap] 这条扫描结果是几秒前扫到的；不知道为 null。
 */
data class ApDetail(
    val ap: WifiAccessPoint,
    val vendor: ApVendor?,
    val siblings: List<WifiAccessPoint>,
    val liveRssiDbm: Int? = null,
    val ageSeconds: Long? = null,
) {
    /** 读数区的大字：当前连接用实时信号，其余用扫描结果里的（这时要配上 [ageSeconds]）。 */
    val rssiDbm: Int get() = liveRssiDbm ?: ap.rssiDbm
}

/**
 * 详情。
 *
 * @param all 这次扫描的全部热点（找同一台路由器的其他网络）。
 * @param liveRssiDbm 当前连接的实时信号；[ap] 是当前连接时才用。
 * @param nowNanos 这次扫描快照的时间（`elapsedRealtimeNanos`），算结果多旧；不知道为 null。
 */
fun apDetail(
    ap: WifiAccessPoint,
    all: List<WifiAccessPoint>,
    connectedBssid: String?,
    oui: OuiIndex?,
    liveRssiDbm: Int? = null,
    nowNanos: Long? = null,
): ApDetail {
    val connected = connectedBssid != null && ap.bssid.equals(connectedBssid, ignoreCase = true)
    return ApDetail(
        ap = ap,
        vendor = oui?.let { vendorOf(ap.bssid, it) },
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
 * 选中的热点在这次的扫描结果里就用新的；不在了就保留上一次的数据；之前也没有（选中前就没了）为 null。
 * 保留的那份不再用实时信号，结果多旧按这次的时间重算。
 *
 * @param liveRssiDbm 当前连接的实时信号。
 * @param nowNanos 这次扫描快照的时间。
 */
fun detailFor(
    selectedBssid: String?,
    aps: List<WifiAccessPoint>,
    connectedBssid: String?,
    oui: OuiIndex?,
    last: ApDetail?,
    liveRssiDbm: Int? = null,
    nowNanos: Long? = null,
): ApDetail? {
    if (selectedBssid == null) return null
    val ap = aps.firstOrNull { it.bssid.equals(selectedBssid, ignoreCase = true) }
    if (ap != null) return apDetail(ap, aps, connectedBssid, oui, liveRssiDbm, nowNanos)
    return last?.takeIf { it.ap.bssid.equals(selectedBssid, ignoreCase = true) }?.let {
        it.copy(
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

/** 占用率（0–1）→ 整数百分比。 */
fun utilizationPercent(utilization: Float): Int = (utilization.coerceIn(0f, 1f) * 100f).roundToInt()
