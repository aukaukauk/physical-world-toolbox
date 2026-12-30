package dev.toolbox.core.source.bluetooth

import kotlin.math.exp
import kotlin.math.roundToInt

/*
 * 蓝牙扫描的纯计算：设备表（合并广播、平滑 RSSI、过期）、排序、地址尾、开始扫描的次数限制。
 * 不碰 Android 的类，单元测试覆盖。
 */

/**
 * 附近的一台 BLE 设备（最近 [BLE_DEVICE_TTL_NANOS] 之内收到过它的广播）。
 *
 * @property address 完整的设备地址。只用作表格行的键和去重，界面上只显示末两段（[macTail]）。
 * @property name 广播包里的设备名（`ScanRecord.deviceName`）；从来没有广播过名称为 null。
 * @property rssiDbm 平滑后的信号强度（dBm），见 [smoothRssi]。
 * @property connectable 最近 [BLE_DEVICE_TTL_NANOS] 之内发过可连接的广播。
 * @property lastSeenNanos 最近一次收到广播的时间（`elapsedRealtimeNanos` 基准）。
 * @property firstSeenNanos 这一次出现在表里时第一次收到广播的时间。
 * @property lastRssiDbm 最近一条广播的原始 RSSI（没有平滑）。
 * @property advertCount 出现在表里以后一共收到几条广播（含扫描响应）。
 * @property intervalMillis 估计的广播间隔（[estimateAdvertisingIntervalMillis]），样本不够时为 null。
 * @property txPowerDbm 发射功率：扫描结果里的（扩展广播才有），没有时用广播内容里声明的（AD 类型 0x0A）。
 * @property advertising 广播内容（合并了最近收到的广播包和扫描响应），一项也没认出来时为 null。
 * @property extended 这一次出现在表里以后发过扩展广播（蓝牙 5 起才有，广播音频靠它）。
 * @property periodicIntervalMillis 最近一次报出的周期广播间隔（毫秒）；没有周期广播为 null。
 */
data class BleDevice(
    val address: String,
    val name: String?,
    val rssiDbm: Float,
    val connectable: Boolean,
    val lastSeenNanos: Long,
    val firstSeenNanos: Long = lastSeenNanos,
    val lastRssiDbm: Int? = null,
    val advertCount: Int = 0,
    val intervalMillis: Int? = null,
    val txPowerDbm: Int? = null,
    val advertising: BleAdData? = null,
    val extended: Boolean = false,
    val periodicIntervalMillis: Int? = null,
)

/**
 * 一条广播（一次扫描回调），从 `ScanResult` 取出来的几项。
 *
 * @property txPowerDbm `ScanResult.getTxPower()`，系统给 127（没有）时为 null。
 * @property advertising 拆好的广播内容（[parseBleAdvertising]）。
 * @property extended 是扩展广播（`ScanResult.isLegacy()` 为假）。
 * @property periodicIntervalMillis 周期广播间隔（[periodicIntervalMillis]），没有为 null。
 * @property raw 广播包的原始字节，已去掉末尾的填充（[trimAdvertising]）。
 */
data class BleAdvert(
    val address: String,
    val name: String?,
    val rssiDbm: Int,
    val connectable: Boolean,
    val timestampNanos: Long,
    val txPowerDbm: Int? = null,
    val advertising: BleAdData? = null,
    val extended: Boolean = false,
    val periodicIntervalMillis: Int? = null,
    val raw: BleBytes? = null,
)

/** 收到的一包：什么时候（`elapsedRealtimeNanos` 基准）、多强、原始字节。 */
data class BlePacket(val timeNanos: Long, val rssiDbm: Int, val data: BleBytes)

/** 每台设备最多记住最近这么多包。 */
const val BLE_PACKETS_KEPT = 200

/**
 * 系统报的周期广播间隔（`ScanResult.getPeriodicAdvertisingInterval()`，单位 1.25 ms）换成毫秒；
 * 0 及以下表示没有周期广播，返回 null。
 */
fun periodicIntervalMillis(raw: Int): Int? = if (raw <= 0) null else (raw * 1.25).roundToInt()

/** 每台设备记住最近这么多条广播的到达时间，用来估计广播间隔。 */
const val BLE_ARRIVALS_KEPT = 16

/** 超过这么久没收到广播的设备从表里去掉：10 秒。 */
const val BLE_DEVICE_TTL_NANOS = 10_000_000_000L

/**
 * RSSI 平滑的时间常数：1 秒。广播 RSSI 每条都要跳几个 dB，不平滑的话表格每秒都在换行；
 * 1 秒对拿着手机走近、走远的变化仍然跟得上。按时间算，和每台设备广播得多快无关。
 */
const val BLE_RSSI_TAU_NANOS = 1_000_000_000L

/**
 * 按时间的一阶平滑：[dtNanos] 越长，新值占的比重越大；没有上一个值（[previous] 为 null）时就是新值。
 * 时间倒退（乱序回调）时按 0 算，只做最小的修正。
 */
fun smoothRssi(previous: Float?, rssiDbm: Int, dtNanos: Long, tauNanos: Long = BLE_RSSI_TAU_NANOS): Float {
    if (previous == null || !previous.isFinite()) return rssiDbm.toFloat()
    val dt = dtNanos.coerceAtLeast(0L).toDouble()
    val k = 1.0 - exp(-dt / tauNanos.toDouble())
    return (previous + (rssiDbm - previous) * k).toFloat()
}

/**
 * 地址末两段（「3A:9F」），界面上前面再加「…」。完整地址不上屏。
 * 不是「XX:XX:…」这种格式的（理论上不会有）只取最后五个字符，太短的原样返回。统一成大写。
 */
fun macTail(address: String): String = address.trim().takeLast(5).uppercase()

internal val bleSignalComparator = Comparator<BleDevice> { a, b ->
    val diff = b.rssiDbm.compareTo(a.rssiDbm)
    if (diff != 0) diff else a.address.compareTo(b.address)
}

/** 按信号从强到弱；一样强时按地址，顺序每次都一样，表格不会无故换行。 */
fun rankByRssi(devices: Collection<BleDevice>): List<BleDevice> =
    devices.sortedWith(bleSignalComparator)

/**
 * 扫描到的设备表：同一个地址的广播合并成一台，RSSI 平滑，名称和「可连接」记住最近见过的，
 * 超过 [ttlNanos] 没有广播的去掉。不是线程安全的，调用方加锁（取快照在后台，看收到过的包在主线程）。
 */
class BleDeviceTable(private val ttlNanos: Long = BLE_DEVICE_TTL_NANOS) {

    private class Entry(
        var name: String?,
        var rssi: Float,
        var lastSeen: Long,
        var lastConnectable: Long?,
        val firstSeen: Long,
    ) {
        var lastRssi: Int = 0
        var count: Int = 0
        var scanTxPower: Int? = null
        var advertising: BleAdData? = null
        var extended: Boolean = false
        var periodicInterval: Int? = null

        /** 最近 [BLE_ARRIVALS_KEPT] 条广播的到达时间，环形存放。 */
        val arrivals = LongArray(BLE_ARRIVALS_KEPT)

        /** 最近的包，旧的在前。内容和上一包一样时共用同一份字节。 */
        val packets = ArrayDeque<BlePacket>()

        /** 最近一次合并进 [advertising] 的那一条拆出来的内容。 */
        private var lastContent: BleAdData? = null
        // 广播包、扫描响应交替出现。一条内容已经证实不会改变合并结果时，也记住另一条。
        private var alsoMerged: BleAdData? = null

        var snapshot: BleDevice? = null

        fun arrived(advert: BleAdvert) {
            snapshot = null
            advert.raw?.let { raw ->
                val bytes = shared(raw)
                if (packets.size >= BLE_PACKETS_KEPT) packets.removeFirst()
                packets.addLast(BlePacket(advert.timestampNanos, advert.rssiDbm, bytes))
            }
            arrivals[count % arrivals.size] = advert.timestampNanos
            count++
            lastRssi = advert.rssiDbm
            if (advert.txPowerDbm != null) scanTxPower = advert.txPowerDbm
            advert.advertising?.let(::merge)
            // 同一台设备的旧式广播和扩展广播交替到达：发过一次扩展广播就记着，直到它从表里消失
            extended = extended || advert.extended
            advert.periodicIntervalMillis?.let { periodicInterval = it }
        }

        /** 和最近两包之一一样时给那一份，同样的字节不各存一份。 */
        private fun shared(raw: BleBytes): BleBytes {
            for (back in minOf(2, packets.size) downTo 1) {
                val kept = packets[packets.size - back].data
                if (kept == raw) return kept
            }
            return raw
        }

        /**
         * 同一份内容（[BleAdContents] 对同样的字节给的是同一个对象）连着来，再合并一遍结果也一样，不用算。
         * 合并完没有变化时留着原来的对象：后面的翻译按 [advertising] 的引用记着，内容没变就不用重翻。
         */
        private fun merge(content: BleAdData) {
            if (content === lastContent || content === alsoMerged) return
            val merged = content.mergedOver(advertising)
            if (merged != advertising) {
                advertising = merged
                alsoMerged = null
            } else {
                alsoMerged = lastContent
            }
            lastContent = content
        }

        fun interval(work: LongArray): Int? {
            val used = minOf(count, arrivals.size)
            if (used <= MIN_INTERVAL_SAMPLES) return null
            arrivals.copyInto(work, endIndex = used)
            return estimateSortedGaps(work, used)
        }
    }

    private val entries = LinkedHashMap<String, Entry>()
    private val intervalWork = LongArray(BLE_ARRIVALS_KEPT)
    private var last: List<BleDevice>? = null
    private var lastAt = 0L
    private var oldestSeen = Long.MAX_VALUE
    private var oldestConnectable = Long.MAX_VALUE

    val size: Int get() = entries.size

    /** 收到一条广播。名称只在这条带了非空名称时更新：广播包和扫描响应交替到达，只有一种带名称。 */
    fun add(advert: BleAdvert) {
        last = null
        val name = advert.name?.trim()?.takeIf { it.isNotEmpty() }
        val e = entries[advert.address]
        if (e == null) {
            entries[advert.address] = Entry(
                name = name,
                rssi = advert.rssiDbm.toFloat(),
                lastSeen = advert.timestampNanos,
                lastConnectable = advert.timestampNanos.takeIf { advert.connectable },
                firstSeen = advert.timestampNanos,
            ).also { it.arrived(advert) }
            return
        }
        e.rssi = smoothRssi(e.rssi, advert.rssiDbm, advert.timestampNanos - e.lastSeen)
        e.lastSeen = maxOf(e.lastSeen, advert.timestampNanos)
        if (name != null) e.name = name
        if (advert.connectable) e.lastConnectable = maxOf(e.lastConnectable ?: Long.MIN_VALUE, advert.timestampNanos)
        e.arrived(advert)
    }

    /** 去掉超过 [ttlNanos] 没有广播的设备。 */
    fun prune(nowNanos: Long) {
        if (last != null && nowNanos >= lastAt && nowNanos - oldestSeen <= ttlNanos) return
        if (entries.values.removeAll { nowNanos - it.lastSeen > ttlNanos }) last = null
    }

    fun clear() {
        last = null
        entries.clear()
    }

    /** 这台设备最近收到的包，旧的在前；不在表里为空。 */
    fun packets(address: String): List<BlePacket> = entries[address]?.packets?.toList().orEmpty()

    /** 当前的设备，按信号从强到弱（[rankByRssi]）。先 [prune] 再调用。 */
    fun snapshot(nowNanos: Long): List<BleDevice> {
        // 没有新广播也可能刚过「可连接」的十秒期限，不能只按表的变动判断。
        last?.let { old ->
            if (nowNanos >= lastAt && nowNanos - oldestConnectable <= ttlNanos) return old
        }
        oldestConnectable = Long.MAX_VALUE
        oldestSeen = Long.MAX_VALUE
        val rows = ArrayList<BleDevice>(entries.size)
        for ((address, e) in entries) {
            oldestSeen = minOf(oldestSeen, e.lastSeen)
            val connectable = e.canConnect(nowNanos)
            if (connectable) oldestConnectable = minOf(oldestConnectable, checkNotNull(e.lastConnectable))
            val known = e.snapshot
            if (known != null && known.connectable == connectable) {
                rows.add(known)
                continue
            }
            val device = BleDevice(
                address = address,
                name = e.name,
                rssiDbm = e.rssi,
                connectable = connectable,
                lastSeenNanos = e.lastSeen,
                firstSeenNanos = e.firstSeen,
                lastRssiDbm = e.lastRssi,
                advertCount = e.count,
                intervalMillis = e.interval(intervalWork),
                txPowerDbm = e.scanTxPower ?: e.advertising?.txPowerDbm,
                advertising = e.advertising,
                extended = e.extended,
                periodicIntervalMillis = e.periodicInterval,
            )
            e.snapshot = device
            rows.add(device)
        }
        rows.sortWith(bleSignalComparator)
        lastAt = nowNanos
        last = rows
        return rows
    }

    private fun Entry.canConnect(nowNanos: Long) = lastConnectable?.let { nowNanos - it <= ttlNanos } == true
}

/**
 * 系统是不是因为熄屏把扫描停了：不带过滤条件的扫描，没有一块屏亮着时就停，不通知应用，亮屏以后自己恢复。
 *
 * 一次扫描用一个，只在一条协程里用。
 */
class ScreenOffPause {
    /** 最近一次看到熄着屏、又什么都收不到，是什么时候。 */
    private var darkNanos: Long? = null

    /**
     * @param heard 刚才还收到过广播：熄着屏也收得到，就是没停。
     * @param dark 没有一块屏亮着。要问系统，收得到广播时不问。
     */
    fun paused(nowNanos: Long, heard: Boolean, dark: () -> Boolean): Boolean {
        if (heard) return false
        if (dark()) darkNanos = nowNanos
        // 刚亮屏的一小会儿也算：系统恢复扫描、再收到第一条要一点时间
        return darkNanos?.let { nowNanos - it < RESUME_NANOS } == true
    }

    private companion object {
        const val RESUME_NANOS = 3_000_000_000L
    }
}

/**
 * 开始扫描的次数限制。系统规定一个应用 30 秒内最多开始 5 次扫描，第 6 次不报错、只是什么也扫不到
 * （日志里「App is scanning too frequently」）。这里在开始之前先问一下还要等多久，宁可晚一点开，也不让扫描悄悄失效。
 * 一次扫描开得太久也会悄悄失效，什么时候该停一下再开由 [shouldRenew] 定。
 *
 * 时间用 `SystemClock.elapsedRealtime()`（毫秒）。线程安全。
 *
 * @param windowMillis 比系统的 30 秒多留一秒余量。
 */
class ScanStartBudget(
    private val maxStarts: Int = MAX_SCAN_STARTS,
    private val windowMillis: Long = SCAN_START_WINDOW_MILLIS,
) {
    private val starts = ArrayDeque<Long>()

    /** 现在开始扫描还要等多少毫秒；0 表示可以马上开始。 */
    @Synchronized
    fun waitMillis(nowMillis: Long): Long {
        prune(nowMillis)
        if (starts.size < maxStarts) return 0L
        return (starts.first() + windowMillis - nowMillis).coerceAtLeast(1L)
    }

    /** 记下一次开始。 */
    @Synchronized
    fun record(nowMillis: Long) {
        prune(nowMillis)
        starts.addLast(nowMillis)
    }

    /**
     * 从 [startedMillis] 一直开到现在的扫描，该不该停一下再开：开够了 [SCAN_RENEW_MILLIS]，而且现在就能重新开始。
     *
     * 不带过滤条件的扫描连着开太久，系统会把它降级成只旁听别的应用扫到的，不通知应用：设备越来越少，看着却还在扫。
     * 时限早先是 30 分钟，后来是 10 分钟，Android 16 上有的只有 5 分钟，系统和机型都能改；要停掉再开始，系统才重新计时。
     */
    fun shouldRenew(startedMillis: Long, nowMillis: Long): Boolean =
        nowMillis - startedMillis >= SCAN_RENEW_MILLIS && waitMillis(nowMillis) == 0L

    private fun prune(nowMillis: Long) {
        while (starts.isNotEmpty() && nowMillis - starts.first() >= windowMillis) starts.removeFirst()
    }

    companion object {
        /** 系统的上限：30 秒内 5 次。 */
        const val MAX_SCAN_STARTS = 5
        const val SCAN_START_WINDOW_MILLIS = 31_000L

        /** 一次扫描最多连着开 3 分钟：见过的最短时限是 5 分钟，正好踩着它重开的话，系统会先一步降级，每次漏掉一秒左右。 */
        const val SCAN_RENEW_MILLIS = 3 * 60_000L
    }
}

/**
 * 扫描收不收扩展广播，快照里又怎么说。
 *
 * 有的机器报告支持扩展广播，真开扫描时却回「功能不支持」。这时记下来，之后改用旧式扫描，
 * 不然每次重试都用同样的设置，页面会一直停在出错，连普通设备也看不到。手机的能力不会变，
 * 所以一份可以给先后好几次订阅共用（每次订阅的扫描可能在不同的线程上，[rejected] 因此是 `@Volatile`）。
 *
 * @param enabled 应用自己的开关。关着时快照不下结论（null）：那是应用没开，不是手机收不了。
 */
class ExtendedScanChoice(private val enabled: Boolean) {
    @Volatile
    private var rejected = false

    /** 这次开始扫描要不要收扩展广播。[supported] 是本机报告的能力。 */
    fun wants(supported: Boolean): Boolean = enabled && supported && !rejected

    /**
     * 系统拒绝开始扫描。[featureUnsupported] 是错误码为「功能不支持」，[wasExtended] 是被拒的那次收扩展广播。
     * 返回 true 表示被拒的是扩展扫描、之后改用旧式扫描：可以马上再开，不用当作出错等着重试。
     */
    fun onStartFailed(featureUnsupported: Boolean, wasExtended: Boolean): Boolean {
        val fallBack = featureUnsupported && wasExtended
        if (fallBack) rejected = true
        return fallBack
    }

    /** 快照里的「收不收扩展广播」：开关关着为 null，否则就是正在进行的扫描收不收。 */
    fun report(extended: Boolean): Boolean? = if (enabled) extended else null
}
