package dev.toolbox.core.source.bluetooth

/*
 * BLE 广播内容的纯计算：把广播包的原始字节（`ScanRecord.getBytes()`）拆成 AD 结构、合并同一台设备先后收到的几条，
 * 以及按到达时间估计广播间隔。不碰 Android 的类（`ScanRecord` 在单元测试里用不了），单元测试覆盖。
 *
 * AD 结构：每段是「长度 1 字节、类型 1 字节、数据（长度 − 1 字节）」，长度为 0 表示后面是填充。
 * 类型编号见 Bluetooth Assigned Numbers 的「Common Data Types」。
 */

/**
 * 一段不可变的字节。数据类里直接放 `ByteArray` 时 `equals` 比的是引用，这里按内容比较。
 */
class BleBytes internal constructor(bytes: ByteArray, start: Int, end: Int) {
    constructor(bytes: ByteArray) : this(bytes, 0, bytes.size)

    private val data = bytes.copyOfRange(start, end)

    /** 保存的键直接引用不可变存储。查询键临时借用输入，只在查表期间有效。 */
    internal class PacketKey(stored: BleBytes? = null, private var code: Int = 0) {
        private var bytes = stored?.data
        private var length = stored?.size ?: 0

        fun find(map: Map<PacketKey, BleAdContent>, input: ByteArray, size: Int, hash: Int): BleAdContent? {
            check(bytes == null)
            bytes = input
            length = size
            code = hash
            return try {
                map[this]
            } finally {
                bytes = null
            }
        }

        override fun hashCode(): Int = code

        override fun equals(other: Any?): Boolean {
            if (other === this) return true
            if (other !is PacketKey || other.code != code || other.length != length) return false
            val a = bytes ?: return false
            val b = other.bytes ?: return false
            if (a.size == b.size && a.size == length) return a.contentEquals(b)
            for (i in 0 until length) if (a[i] != b[i]) return false
            return true
        }
    }

    val size: Int get() = data.size

    /** 第 [index] 个字节，按无符号 0..255。 */
    operator fun get(index: Int): Int = data[index].toInt() and 0xFF

    fun isEmpty(): Boolean = data.isEmpty()

    /** 只向目标复制，不交出内部数组。 */
    internal fun copyInto(destination: ByteArray, offset: Int) {
        data.copyInto(destination, destinationOffset = offset)
    }

    /** 从 [from] 起（含）到 [to]（不含）的一段。 */
    fun slice(from: Int, to: Int = size): BleBytes {
        val start = from.coerceIn(0, size)
        val end = to.coerceIn(start, size)
        // 常规读取从第 0 个字节开始。内容不可变，只有真正截取一段时才需要复制。
        return if (start == 0 && end == size) this else BleBytes(data, start, end)
    }

    /** 大写十六进制，两位一组、空格分开：「4C 00 02 15」。 */
    fun hex(): String {
        if (data.isEmpty()) return ""
        val text = CharArray(3 * data.size - 1) { ' ' }
        for (i in data.indices) putHex(text, 3 * i, data[i].toInt() and 0xFF, HEX_UPPER)
        return text.concatToString()
    }

    override fun equals(other: Any?): Boolean = other is BleBytes && data.contentEquals(other.data)

    override fun hashCode(): Int = data.contentHashCode()

    override fun toString(): String = hex()
}

/**
 * 广播里的一段，原样保留。
 *
 * @property type AD 类型编号；−1 是拆不开的剩余部分（写的长度超出了包尾），[data] 里是从长度字节起的全部内容。
 * @property data 类型之后的数据。
 */
data class BleAdSegment(val type: Int, val data: BleBytes) {
    /** 这一段的完整字节（长度、类型、数据），十六进制。 */
    fun packetHex(): String {
        if (type == BLE_AD_BROKEN) return data.hex()
        val head = "${hexByte(data.size + 1)} ${hexByte(type)}"
        return if (data.isEmpty()) head else "$head ${data.hex()}"
    }
}

/*
 * 十六进制都自己写：广播一秒几百条，每条十几到几十个字节，`String.format` 每个字节都要重新解析一遍格式、建一串对象。
 */
private const val HEX_UPPER = "0123456789ABCDEF"
private const val HEX_LOWER = "0123456789abcdef"

/** 把 0..255 的 [value] 写成两位，放进 [out] 的 [at] 和下一格。 */
private fun putHex(out: CharArray, at: Int, value: Int, digits: String) {
    out[at] = digits[value ushr 4]
    out[at + 1] = digits[value and 0x0F]
}

/** 一个非负数的大写十六进制，至少两位。 */
private fun hexByte(value: Int): String = value.toString(16).uppercase().padStart(2, '0')

/** 16 个字节写成带连字符的 UUID（8-4-4-4-12），[byte] 给出写在第 k 个的那一字节。 */
private inline fun uuidText(digits: String, byte: (Int) -> Int): String {
    val text = CharArray(36)
    var at = 0
    for (k in 0 until 16) {
        putHex(text, at, byte(k), digits)
        at += 2
        if (at == 8 || at == 13 || at == 18 || at == 23) text[at++] = '-'
    }
    return text.concatToString()
}

/** [BleAdSegment.type]：拆不开的剩余部分。 */
const val BLE_AD_BROKEN = -1

/** 厂商自定义数据（AD 类型 0xFF）：前两个字节是公司编号（小端），后面是厂商自己的格式。 */
data class BleManufacturerData(val companyId: Int, val data: BleBytes)

/** 服务数据（AD 类型 0x16 / 0x20 / 0x21）：服务 UUID 加上服务自己的数据。 */
data class BleServiceData(val uuid: String, val data: BleBytes)

/**
 * 一台设备的广播里认出来的内容。没有的项为 null 或空列表。
 *
 * @property flags AD 类型 0x01 的标志字节。
 * @property localName 完整或缩短的设备名（0x09 / 0x08），UTF-8。
 * @property txPowerDbm 广播里声明的发射功率（0x0A，有符号）。
 * @property serviceUuids 服务 UUID（0x02–0x07），统一写成 128 位小写的完整形式（见 [bleUuid16]），去重、按出现顺序。
 * @property appearance 外观编号（0x19，小端两字节）。
 * @property broadcastName 广播音频的广播名（0x30，UTF-8），只有扩展广播里才有。
 * @property segments 广播里的每一段，按出现顺序，认不认识都在。
 */
data class BleAdData(
    val flags: Int? = null,
    val localName: String? = null,
    val txPowerDbm: Int? = null,
    val serviceUuids: List<String> = emptyList(),
    val serviceData: List<BleServiceData> = emptyList(),
    val manufacturerData: List<BleManufacturerData> = emptyList(),
    val appearance: Int? = null,
    val broadcastName: String? = null,
    val segments: List<BleAdSegment> = emptyList(),
) {
    val isEmpty: Boolean
        get() = flags == null && localName == null && txPowerDbm == null && serviceUuids.isEmpty() &&
            serviceData.isEmpty() && manufacturerData.isEmpty() && appearance == null && broadcastName == null && segments.isEmpty()

    /**
     * 和同一台设备以前收到的内容合并：这一条有的项用这一条的，没有的保留以前的。
     * 广播包和扫描响应交替到达、各带一部分内容，只看最新一条会时有时无。
     * 厂商数据按公司编号、服务数据按 UUID 各留最新的一份；服务 UUID 取并集（新的在前）。
     * 每一段同样各留最新的一份，先后次序不变，页面上的行不会来回换位置。
     */
    fun mergedOver(older: BleAdData?): BleAdData {
        if (older == null) return this
        return BleAdData(
            flags = flags ?: older.flags,
            localName = localName ?: older.localName,
            txPowerDbm = txPowerDbm ?: older.txPowerDbm,
            serviceUuids = (serviceUuids + older.serviceUuids).distinct(),
            serviceData = (serviceData + older.serviceData).distinctBy { it.uuid },
            manufacturerData = (manufacturerData + older.manufacturerData).distinctBy { it.companyId },
            appearance = appearance ?: older.appearance,
            broadcastName = broadcastName ?: older.broadcastName,
            segments = mergeSegments(older.segments, segments),
        )
    }
}

/** 新的一段替换同一种的旧段（位置不变），没有对应旧段的排在后面。一包里有好几段同一种时，第几段对第几段。 */
private fun mergeSegments(older: List<BleAdSegment>, newer: List<BleAdSegment>): List<BleAdSegment> {
    if (older.isEmpty()) return newer
    val merged = ArrayList<BleAdSegment>(older.size + newer.size)
    merged += older
    newer.forEachIndexed { i, s ->
        val nth = (0 until i).count { sameKind(newer[it], s) }
        val at = older.indexOfNth(nth) { sameKind(it, s) }
        if (at >= 0) merged[at] = s else merged += s
    }
    return merged
}

/** 第 [nth] 个（从 0 数）满足 [match] 的位置，没有那么多个时为 −1。 */
private inline fun <T> List<T>.indexOfNth(nth: Int, match: (T) -> Boolean): Int {
    var left = nth
    for (i in indices) if (match(this[i]) && left-- == 0) return i
    return -1
}

/** 类型、公司编号或服务 UUID 都相同才算同一种。 */
private fun sameKind(a: BleAdSegment, b: BleAdSegment): Boolean {
    if (a.type != b.type) return false
    val owner = when (a.type) {
        AdType.MANUFACTURER, AdType.SERVICE_DATA_16 -> 2
        AdType.SERVICE_DATA_32 -> 4
        AdType.SERVICE_DATA_128 -> 16
        else -> 0
    }
    val size = minOf(a.data.size, owner)
    if (size != minOf(b.data.size, owner)) return false
    return (0 until size).all { a.data[it] == b.data[it] }
}

/** 去掉广播包末尾的填充：系统给的缓冲区总是补零补满，长度字节为 0 之后都不是内容。 */
fun trimAdvertising(bytes: ByteArray): ByteArray = bytes.copyOf(advertisingLength(bytes))

private fun advertisingLength(bytes: ByteArray): Int {
    var at = 0
    while (at < bytes.size) {
        val length = bytes[at].toInt() and 0xFF
        if (length == 0) break
        at += length + 1
    }
    return minOf(at, bytes.size)
}

/** 蓝牙基础 UUID 的后半段：16 位、32 位的短 UUID 都是 `0000xxxx-0000-1000-8000-00805f9b34fb` 的简写。 */
private const val BASE_UUID_SUFFIX = "-0000-1000-8000-00805f9b34fb"

/** 16 位或 32 位短 UUID → 完整的 128 位写法（小写）。 */
fun bleUuid16(value: Long): String = (value and 0xFFFF_FFFFL).toString(16).padStart(8, '0') + BASE_UUID_SUFFIX

/** 完整 UUID 是基础 UUID 上的短 UUID 时返回那个短值（16 位或 32 位），否则 null。 */
fun bleShortUuid(uuid: String): Long? {
    val u = uuid.lowercase()
    if (u.length != 36 || !u.endsWith(BASE_UUID_SUFFIX)) return null
    return u.substring(0, 8).toLongOrNull(16)
}

/** AD 类型编号。 */
private object AdType {
    const val FLAGS = 0x01
    const val UUID16_INCOMPLETE = 0x02
    const val UUID16_COMPLETE = 0x03
    const val UUID32_INCOMPLETE = 0x04
    const val UUID32_COMPLETE = 0x05
    const val UUID128_INCOMPLETE = 0x06
    const val UUID128_COMPLETE = 0x07
    const val NAME_SHORT = 0x08
    const val NAME_COMPLETE = 0x09
    const val TX_POWER = 0x0A
    const val SERVICE_DATA_16 = 0x16
    const val APPEARANCE = 0x19
    const val SERVICE_DATA_32 = 0x20
    const val SERVICE_DATA_128 = 0x21
    const val BROADCAST_NAME = 0x30
    const val MANUFACTURER = 0xFF
}

/**
 * 拆广播包。坏数据（某段长度超出了包尾）停在那一段之前，前面已经拆出来的照样返回；长度 0 之后是填充，不再往下看。
 * 每一段另外原样留在 [BleAdData.segments]；拆不开的剩余部分也留一段（[BLE_AD_BROKEN]）。一段也没有时返回 null。
 */
fun parseBleAdvertising(bytes: ByteArray?): BleAdData? {
    if (bytes == null || bytes.isEmpty()) return null
    var flags: Int? = null
    var name: String? = null
    var nameComplete = false
    var tx: Int? = null
    val uuids = LinkedHashSet<String>()
    val serviceData = ArrayList<BleServiceData>()
    val manufacturer = ArrayList<BleManufacturerData>()
    var appearance: Int? = null
    var broadcastName: String? = null
    val segments = ArrayList<BleAdSegment>()

    var i = 0
    while (i < bytes.size) {
        val length = bytes[i].toInt() and 0xFF
        if (length == 0) break
        val end = i + 1 + length // 这一段之后的位置
        if (end > bytes.size) {
            segments += BleAdSegment(BLE_AD_BROKEN, slice(bytes, i, bytes.size))
            break
        }
        val type = bytes[i + 1].toInt() and 0xFF
        val from = i + 2
        val size = length - 1
        segments += BleAdSegment(type, slice(bytes, from, end))
        when (type) {
            AdType.FLAGS -> if (size >= 1) flags = u8(bytes, from)
            AdType.UUID16_INCOMPLETE, AdType.UUID16_COMPLETE ->
                for (k in 0 until size / 2) uuids += bleUuid16(le(bytes, from + 2 * k, 2))
            AdType.UUID32_INCOMPLETE, AdType.UUID32_COMPLETE ->
                for (k in 0 until size / 4) uuids += bleUuid16(le(bytes, from + 4 * k, 4))
            AdType.UUID128_INCOMPLETE, AdType.UUID128_COMPLETE ->
                for (k in 0 until size / 16) uuids += uuid128(bytes, from + 16 * k)
            AdType.NAME_SHORT, AdType.NAME_COMPLETE -> {
                val text = adText(bytes, from, size)
                // 完整名称优先于缩短的名称
                if (text.isNotEmpty() && (name == null || (type == AdType.NAME_COMPLETE && !nameComplete))) {
                    name = text
                    nameComplete = type == AdType.NAME_COMPLETE
                }
            }
            AdType.TX_POWER -> if (size >= 1) tx = bytes[from].toInt()
            AdType.APPEARANCE -> if (size >= 2) appearance = le(bytes, from, 2).toInt()
            AdType.SERVICE_DATA_16 -> if (size >= 2) {
                serviceData += BleServiceData(bleUuid16(le(bytes, from, 2)), slice(bytes, from + 2, end))
            }
            AdType.SERVICE_DATA_32 -> if (size >= 4) {
                serviceData += BleServiceData(bleUuid16(le(bytes, from, 4)), slice(bytes, from + 4, end))
            }
            AdType.SERVICE_DATA_128 -> if (size >= 16) {
                serviceData += BleServiceData(uuid128(bytes, from), slice(bytes, from + 16, end))
            }
            AdType.BROADCAST_NAME -> adText(bytes, from, size).takeIf { it.isNotEmpty() }?.let { broadcastName = it }
            AdType.MANUFACTURER -> if (size >= 2) {
                manufacturer += BleManufacturerData(le(bytes, from, 2).toInt(), slice(bytes, from + 2, end))
            }
        }
        i = end
    }
    val ad = BleAdData(
        flags = flags,
        localName = name,
        txPowerDbm = tx,
        serviceUuids = uuids.toList(),
        serviceData = serviceData,
        manufacturerData = manufacturer,
        appearance = appearance,
        broadcastName = broadcastName,
        segments = segments,
    )
    return ad.takeUnless { it.isEmpty }
}

/** 一包广播的原始字节（已去掉末尾的填充）和拆好的内容；一项也没认出来时 [data] 为 null。 */
class BleAdContent(val bytes: BleBytes, val data: BleAdData?)

/**
 * 最近收到过的广播内容，每一种只拆一次。设备来回发的是同样几包，一秒几百条里新内容没有几条。
 * 同样的字节每次给的都是同一个 [BleAdContent]，后面看引用就知道内容变没变，不用再逐字节比。
 *
 * 最多记 [capacity] 种，满了先丢最久没再收到的。不是线程安全的，调用方加锁。
 */
class BleAdContents(private val capacity: Int = BLE_AD_CONTENTS_KEPT) {
    // 每个扫描会话单独持有，和表一起受调用者的锁保护。校验值仅用于选桶，命中须核对全部内容。
    private val index = java.util.zip.CRC32()
    private val query = BleBytes.PacketKey()
    private val known = object : LinkedHashMap<BleBytes.PacketKey, BleAdContent>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<BleBytes.PacketKey, BleAdContent>?): Boolean = size > capacity
    }

    /** [bytes] 是 `ScanRecord.getBytes()` 给的整个缓冲区。 */
    fun of(bytes: ByteArray): BleAdContent {
        val size = advertisingLength(bytes)
        index.reset()
        index.update(bytes, 0, size)
        val code = index.value.toInt()
        query.find(known, bytes, size, code)?.let { return it }
        // 只在未命中时复制内容。查询对象永远不放入表中，缓存键只引用下方的新副本。
        val raw = BleBytes(bytes, 0, size)
        val result = BleAdContent(raw, parseBleAdvertising(bytes))
        known[BleBytes.PacketKey(raw, code)] = result
        return result
    }

    fun clear() = known.clear()
}

/** 记住最近这么多种广播内容：周围几百台设备、每台一两种也装得下。 */
const val BLE_AD_CONTENTS_KEPT = 512

/** UTF-8 文本，去掉首尾空白和补位的 `\u0000`。 */
private fun adText(bytes: ByteArray, from: Int, size: Int): String =
    String(bytes, from, size, Charsets.UTF_8).trim { it <= ' ' || it == '\u0000' }

private fun u8(bytes: ByteArray, at: Int): Int = bytes[at].toInt() and 0xFF

/** 小端的 [count] 字节无符号整数。 */
private fun le(bytes: ByteArray, at: Int, count: Int): Long {
    var v = 0L
    for (k in count - 1 downTo 0) v = (v shl 8) or (bytes[at + k].toLong() and 0xFF)
    return v
}

private fun slice(bytes: ByteArray, from: Int, to: Int): BleBytes = BleBytes(bytes, from, to)

/** 广播里的 128 位 UUID 是小端存的：倒过来才是通常的写法。 */
private fun uuid128(bytes: ByteArray, at: Int): String = uuidText(HEX_LOWER) { bytes[at + 15 - it].toInt() and 0xFF }

// ── 认得出的几种格式 ──

/** Apple 的公司编号。 */
const val COMPANY_APPLE = 0x004C

/**
 * iBeacon：Apple 厂商数据里类型 0x02、长度 0x15 的那一种。
 *
 * @property uuid 大写、带连字符的 UUID（大端，和配置 iBeacon 时写的一样）。
 * @property measuredPowerDbm 发射方标定的「1 米处的 RSSI」。
 */
data class IBeacon(val uuid: String, val major: Int, val minor: Int, val measuredPowerDbm: Int)

/** 厂商数据是 iBeacon 时拆出来，否则 null。 */
fun iBeaconOf(m: BleManufacturerData): IBeacon? {
    val d = m.data
    if (m.companyId != COMPANY_APPLE || d.size < 23 || d[0] != 0x02 || d[1] != 0x15) return null
    val uuid = uuidText(HEX_UPPER) { d[2 + it] }
    val major = (d[18] shl 8) or d[19]
    val minor = (d[20] shl 8) or d[21]
    val power = d[22].toByte().toInt()
    return IBeacon(uuid, major, minor, power)
}

/** Eddystone 的服务 UUID（0xFEAA）。 */
val EDDYSTONE_UUID: String = bleUuid16(0xFEAA)

/** Eddystone 的帧类型（服务数据的第一个字节）。 */
enum class EddystoneFrame { UID, URL, TLM, EID }

/** 服务数据是 Eddystone 时给出帧类型，否则 null。 */
fun eddystoneFrameOf(s: BleServiceData): EddystoneFrame? {
    if (s.uuid != EDDYSTONE_UUID || s.data.isEmpty()) return null
    return when (s.data[0]) {
        0x00 -> EddystoneFrame.UID
        0x10 -> EddystoneFrame.URL
        0x20 -> EddystoneFrame.TLM
        0x30 -> EddystoneFrame.EID
        else -> null
    }
}

// ── 广播间隔 ──

/**
 * 同一次广播事件里先后到达的两条（广播包和它的扫描响应）间隔很短，不算一个广播间隔。
 * 规范里两次广播事件至少隔 20 ms（再加 0–10 ms 的随机延迟）。
 */
const val SAME_EVENT_NANOS = 15_000_000L

/** 估计广播间隔至少要几个间隔样本。 */
const val MIN_INTERVAL_SAMPLES = 4

/**
 * 按收到广播的时间估计广播间隔（毫秒）。先把同一次广播事件里先后到达的几条（和这次事件的第一条相隔不超过
 * [SAME_EVENT_NANOS]，例如广播包和它的扫描响应）合成一次，再取相邻两次事件开头的时间差的下四分位数。
 *
 * 为什么不取平均或中位数：扫描每次只听一个广播信道，又在三个信道之间轮换，经常漏收，漏一次时间差就翻倍；
 * 漏收只会让时间差变长，不会变短，所以偏短的那一端更接近真实间隔。同一台设备每次还要加 0–10 ms 的随机延迟，
 * 结果是「大约」。时间差少于 [MIN_INTERVAL_SAMPLES] 个时返回 null。
 *
 * @param arrivalsNanos 收到广播的时间（同一时间基准），不要求排好序。
 */
fun estimateAdvertisingIntervalMillis(arrivalsNanos: LongArray): Int? {
    if (arrivalsNanos.size <= MIN_INTERVAL_SAMPLES) return null
    return estimateSortedGaps(arrivalsNanos.copyOf(), arrivalsNanos.size)
}

/** 只操作工作区的前 [count] 项。间隔数永远小于已读时间数，可以原地写回已读的位置。 */
internal fun estimateSortedGaps(work: LongArray, count: Int): Int? {
    if (count <= MIN_INTERVAL_SAMPLES) return null
    work.sort(0, count)
    var first = work[0]
    var gaps = 0
    for (i in 1 until count) {
        val t = work[i]
        val gap = t - first
        if (gap > SAME_EVENT_NANOS) {
            work[gaps++] = gap
            first = t
        }
    }
    if (gaps < MIN_INTERVAL_SAMPLES) return null
    work.sort(0, gaps)
    val q = work[(gaps - 1) / 4]
    return ((q + 500_000L) / 1_000_000L).toInt()
}
