package dev.toolbox.feature.blescan.translate

import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleServiceData
import dev.toolbox.core.source.bluetooth.EDDYSTONE_UUID
import dev.toolbox.core.source.bluetooth.EddystoneFrame
import dev.toolbox.core.source.bluetooth.eddystoneFrameOf
import dev.toolbox.feature.blescan.hexPreview

/*
 * 苹果以外的几种格式：微软 Swift Pair、Google 快速配对、BTHome、小米 MiBeacon、暴露通知、Eddystone 网址、
 * 无人机 Remote ID、测试广播。偏移都从公司编号或服务 UUID 之后算；长度不够一律返回 null。
 */

// ── 微软 ──

private const val MS_SWIFT_PAIR = 0x03
private const val MS_BEACON = 0x01

/** Swift Pair 的子场景：只用低功耗蓝牙配对。只有这种后面直接跟着显示名。 */
private const val SWIFT_PAIR_LE_ONLY = 0x00

/**
 * 微软厂商数据：`[0]` 是 0x03 时是 Swift Pair（Windows 弹出「发现新设备」的那种广播），`[1]` 子场景、`[2]` 保留；
 * 只用低功耗蓝牙配对的那种，后面是 UTF-8 的显示名。另两种子场景后面夹着经典蓝牙地址和设备类别，不解。
 * `[0]` 是 0x01 时是 Windows 电脑自己的广播，不解内容。
 */
internal fun microsoft(d: BleBytes): BleTranslation? {
    if (d.isEmpty()) return null
    return when (d[0]) {
        MS_SWIFT_PAIR -> {
            if (d.size < 3) return null
            val name = if (d[1] == SWIFT_PAIR_LE_ONLY && d.size > 3) utf8(d.slice(3)) else null
            val facts = listOfNotNull(
                name?.let { BleFact(FactLabel.NAME, FactValue.Text(it)) },
                BleFact(FactLabel.PAIRING, FactValue.Code(ValueCode.YES)),
            )
            BleTranslation(BleKind.SWIFT_PAIR, "Swift Pair 设备", BleOrigin.MICROSOFT, facts)
        }
        MS_BEACON -> BleTranslation(BleKind.WINDOWS_BEACON, "Windows 设备", BleOrigin.MICROSOFT)
        else -> null
    }
}

// ── Google 快速配对 ──

private const val FAST_PAIR_MODEL_LENGTH = 3
private const val FP_FIELD_BATTERY = 3
private const val FP_FIELD_BATTERY_SILENT = 4
private const val FP_BATTERY_LENGTH = 3
private const val FP_UNKNOWN_LEVEL = 0x7F

/**
 * 快速配对：数据正好 3 字节时是型号编号（大端），这时设备正在等配对；型号名要联网查，这里不查。
 * 否则是账号数据：`[0]` 版本和标志，之后逐个字段，头字节高 4 位是长度、低 4 位是类型；
 * 类型 3、4 且长度 3 是电量（左、右、盒各 1 字节，最高位是充电中，低 7 位是百分比，0x7F 是不知道）。
 */
internal fun fastPair(d: BleBytes): BleTranslation? {
    if (d.isEmpty()) return null
    if (d.size == FAST_PAIR_MODEL_LENGTH) {
        val id = (d[0] shl 16) or (d[1] shl 8) or d[2]
        return BleTranslation(
            BleKind.FAST_PAIR,
            FAST_PAIR_TITLE,
            BleOrigin.GOOGLE,
            listOf(
                BleFact(FactLabel.MODEL, FactValue.Text("0x%06X".format(id))),
                BleFact(FactLabel.MODEL_NAME, FactValue.Code(ValueCode.NEEDS_NETWORK)),
                BleFact(FactLabel.PAIRING, FactValue.Code(ValueCode.YES)),
            ),
        )
    }
    val facts = ArrayList<BleFact>()
    var i = 1
    while (i < d.size) {
        val header = d[i]
        val length = header shr 4
        val type = header and 0x0F
        val end = i + 1 + length
        if (end > d.size) break
        if ((type == FP_FIELD_BATTERY || type == FP_FIELD_BATTERY_SILENT) && length == FP_BATTERY_LENGTH && facts.isEmpty()) {
            facts += BleFact(FactLabel.LEFT, fastPairLevel(d[i + 1]), inRow = true)
            facts += BleFact(FactLabel.RIGHT, fastPairLevel(d[i + 2]), inRow = true)
            facts += BleFact(FactLabel.CASE, fastPairLevel(d[i + 3]))
        }
        i = end
    }
    return BleTranslation(BleKind.FAST_PAIR, FAST_PAIR_TITLE, BleOrigin.GOOGLE, facts)
}

private const val FAST_PAIR_TITLE = "快速配对设备"

private fun fastPairLevel(b: Int): FactValue.Level {
    val level = b and 0x7F
    return FactValue.Level(level.takeIf { it != FP_UNKNOWN_LEVEL && it <= 100 }, b and 0x80 != 0)
}

// ── BTHome v2 ──

private const val BTHOME_ENCRYPTED = 0x01
private const val BTHOME_VERSION = 2

/** BTHome 认识的对象编号 → 值占几个字节。只为了能跳过去也要认识；遇到表外的编号就停。 */
private val btHomeSizes: Map<Int, Int> = buildMap {
    for (id in listOf(0x00, 0x01, 0x09, 0x0F, 0x10, 0x11, 0x2E, 0x2F, 0x3A, 0x57, 0x58, 0x59)) put(id, 1)
    // 0x15–0x2D 是一段 1 字节的二值传感器（电量低、充电中、烟雾、门、锁、有人移动、窗……）
    for (id in 0x15..0x2D) put(id, 1)
    for (id in listOf(0x02, 0x03, 0x06, 0x07, 0x08, 0x0C, 0x0D, 0x0E, 0x12, 0x13, 0x14, 0x3D, 0x3F, 0x40, 0x41, 0x45, 0x4A, 0x5A)) put(id, 2)
    for (id in listOf(0x04, 0x05, 0x0A, 0x0B)) put(id, 3)
    for (id in listOf(0x3E, 0x4D, 0x5B, 0x5C)) put(id, 4)
}

/**
 * BTHome v2（服务数据 0xFCD2）：`[0]` 设备信息，bit 0 加密、bit 5–7 版本；之后是「对象编号 1 字节 + 值」，小端。
 * 对象编号按规范是升序的，遇到不认识的就停，只会丢掉更大的编号。版本不是 2 时返回 null。
 */
internal fun btHome(d: BleBytes): BleTranslation? {
    if (d.isEmpty()) return null
    val info = d[0]
    if ((info shr 5) and 0x07 != BTHOME_VERSION) return null
    if (info and BTHOME_ENCRYPTED != 0) {
        return BleTranslation(BleKind.BTHOME, BTHOME_TITLE, BleOrigin.BTHOME, unreadable = true)
    }
    val facts = ArrayList<BleFact>()
    var i = 1
    while (i < d.size) {
        val id = d[i]
        val size = btHomeSizes[id] ?: break
        if (i + 1 + size > d.size) break
        btHomeFact(id, d, i + 1)?.let { facts += it }
        i += 1 + size
    }
    return BleTranslation(BleKind.BTHOME, BTHOME_TITLE, BleOrigin.BTHOME, facts)
}

private const val BTHOME_TITLE = "BTHome 传感器"

private fun btHomeFact(id: Int, d: BleBytes, at: Int): BleFact? {
    fun q(label: FactLabel, value: Double, decimals: Int, unit: FactUnit, inRow: Boolean = false) =
        BleFact(label, FactValue.Quantity(value, decimals, unit), inRow)
    fun open(label: FactLabel) = BleFact(label, FactValue.Code(if (d[at] != 0) ValueCode.OPEN else ValueCode.CLOSED))
    fun seen(label: FactLabel) = BleFact(label, FactValue.Code(if (d[at] != 0) ValueCode.DETECTED else ValueCode.CLEAR))
    return when (id) {
        0x01 -> BleFact(FactLabel.BATTERY, FactValue.Level(d[at].takeIf { it <= 100 }), inRow = true)
        0x02 -> q(FactLabel.TEMPERATURE, d.sLe(at, 2) * 0.01, 2, FactUnit.CELSIUS, inRow = true)
        0x45 -> q(FactLabel.TEMPERATURE, d.sLe(at, 2) * 0.1, 1, FactUnit.CELSIUS, inRow = true)
        0x57 -> q(FactLabel.TEMPERATURE, d.sLe(at, 1).toDouble(), 0, FactUnit.CELSIUS, inRow = true)
        0x58 -> q(FactLabel.TEMPERATURE, d.sLe(at, 1) * 0.35, 2, FactUnit.CELSIUS, inRow = true)
        0x03 -> q(FactLabel.HUMIDITY, d.uLe(at, 2) * 0.01, 2, FactUnit.PERCENT, inRow = true)
        0x2E -> q(FactLabel.HUMIDITY, d[at].toDouble(), 0, FactUnit.PERCENT, inRow = true)
        0x04 -> q(FactLabel.PRESSURE, d.uLe(at, 3) * 0.01, 2, FactUnit.HECTOPASCAL)
        0x05 -> q(FactLabel.ILLUMINANCE, d.uLe(at, 3) * 0.01, 2, FactUnit.LUX)
        0x0C -> q(FactLabel.VOLTAGE, d.uLe(at, 2) * 0.001, 3, FactUnit.VOLT)
        0x4A -> q(FactLabel.VOLTAGE, d.uLe(at, 2) * 0.1, 1, FactUnit.VOLT)
        0x12 -> q(FactLabel.CO2, d.uLe(at, 2).toDouble(), 0, FactUnit.PPM)
        0x0D -> q(FactLabel.PM25, d.uLe(at, 2).toDouble(), 0, FactUnit.MICROGRAM_PER_M3)
        0x1A -> open(FactLabel.DOOR)
        0x2D -> open(FactLabel.WINDOW)
        0x11 -> open(FactLabel.OPENING)
        0x21 -> seen(FactLabel.MOTION)
        0x23 -> seen(FactLabel.OCCUPANCY)
        0x3A -> BleFact(FactLabel.BUTTON, FactValue.Code(if (d[at] != 0) ValueCode.PRESSED else ValueCode.NO))
        else -> null
    }
}

// ── 小米 MiBeacon ──

private const val MI_ENCRYPTED = 0x0008
private const val MI_HAS_MAC = 0x0010
private const val MI_HAS_CAPABILITY = 0x0020
private const val MI_HAS_OBJECT = 0x0040
private const val MI_HEADER = 5
private const val MI_MAC_LENGTH = 6

/**
 * 小米 MiBeacon（服务数据 0xFE95，社区逆向）：`[0..1]` 帧控制（小端），`[2..3]` 产品编号，`[4]` 计数；
 * 带地址的跳 6 字节，带能力字节的跳 1 字节；之后是对象「编号 2 字节（小端）+ 长度 1 字节 + 值」。
 * 加密的、没有对象的只写产品编号。
 */
internal fun miBeacon(d: BleBytes): BleTranslation? {
    if (d.size < MI_HEADER) return null
    val control = d.uLe(0, 2).toInt()
    val product = d.uLe(2, 2).toInt()
    val facts = arrayListOf(BleFact(FactLabel.PRODUCT_ID, FactValue.Text("0x%04X".format(product))))
    val encrypted = control and MI_ENCRYPTED != 0
    if (!encrypted && control and MI_HAS_OBJECT != 0) {
        var i = MI_HEADER
        if (control and MI_HAS_MAC != 0) i += MI_MAC_LENGTH
        if (control and MI_HAS_CAPABILITY != 0) i += 1
        while (i + 3 <= d.size) {
            val id = d.uLe(i, 2).toInt()
            val length = d[i + 2]
            val at = i + 3
            if (at + length > d.size) break
            facts += miObjectFacts(id, d, at, length)
            i = at + length
        }
    }
    return BleTranslation(BleKind.MIBEACON, "米家设备", BleOrigin.XIAOMI, facts, unreadable = encrypted)
}

private fun miObjectFacts(id: Int, d: BleBytes, at: Int, length: Int): List<BleFact> {
    fun temperature(from: Int) = BleFact(FactLabel.TEMPERATURE, FactValue.Quantity(d.sLe(from, 2) * 0.1, 1, FactUnit.CELSIUS), inRow = true)
    fun humidity(from: Int) = BleFact(FactLabel.HUMIDITY, FactValue.Quantity(d.uLe(from, 2) * 0.1, 1, FactUnit.PERCENT), inRow = true)
    return when {
        id == 0x1004 && length >= 2 -> listOf(temperature(at))
        id == 0x1006 && length >= 2 -> listOf(humidity(at))
        id == 0x100A && length >= 1 -> listOf(BleFact(FactLabel.BATTERY, FactValue.Level(d[at].takeIf { it <= 100 }), inRow = true))
        id == 0x100D && length >= 4 -> listOf(temperature(at), humidity(at + 2))
        else -> emptyList()
    }
}

// ── 暴露通知、Eddystone、Remote ID、测试广播 ──

/** 暴露通知（服务数据 0xFD6F）：内容是轮换的随机标识，只写名称。 */
internal fun exposureNotification(): BleTranslation = BleTranslation(BleKind.EXPOSURE, "暴露通知", BleOrigin.APPLE_GOOGLE)

private const val EDDYSTONE_URL_FRAME = 0x10
private const val EDDYSTONE_URL_HEADER = 3

private val urlSchemes = listOf("http://www.", "https://www.", "http://", "https://")
private val urlExpansions = listOf(
    ".com/", ".org/", ".edu/", ".net/", ".info/", ".biz/", ".gov/",
    ".com", ".org", ".edu", ".net", ".info", ".biz", ".gov",
)

/**
 * Eddystone（服务数据 0xFEAA）：网址帧展开成网址；其他帧只写帧类型。0x40、0x41 是 Find Hub 跟踪器的帧，
 * 交给 [trackerOf]，这里返回 null；不认识的帧也返回 null。
 */
internal fun eddystone(d: BleBytes): BleTranslation? {
    if (d.isEmpty()) return null
    if (d[0] == EDDYSTONE_URL_FRAME) {
        val url = eddystoneUrl(d) ?: return null
        return BleTranslation(BleKind.EDDYSTONE, "Eddystone", BleOrigin.GOOGLE, listOf(BleFact(FactLabel.URL, FactValue.Text(url))))
    }
    val frame = eddystoneFrameOf(BleServiceData(EDDYSTONE_UUID, d)) ?: return null
    val name = when (frame) {
        EddystoneFrame.UID -> "UID"
        EddystoneFrame.URL -> "URL"
        EddystoneFrame.TLM -> "TLM"
        EddystoneFrame.EID -> "EID"
    }
    return BleTranslation(BleKind.EDDYSTONE, "Eddystone", BleOrigin.GOOGLE, listOf(BleFact(FactLabel.FRAME, FactValue.Text(name))))
}

/** 网址帧：`[1]` 发射功率，`[2]` 前缀，之后每字节 0–13 展开成常见后缀，可打印的当 ASCII，其余写「?」。 */
internal fun eddystoneUrl(d: BleBytes): String? {
    if (d.size < EDDYSTONE_URL_HEADER || d[0] != EDDYSTONE_URL_FRAME) return null
    val scheme = urlSchemes.getOrNull(d[2]) ?: return null
    val sb = StringBuilder(scheme)
    for (k in EDDYSTONE_URL_HEADER until d.size) {
        val b = d[k]
        when {
            b < urlExpansions.size -> sb.append(urlExpansions[b])
            b in 0x21..0x7E -> sb.append(b.toChar())
            else -> sb.append('?')
        }
    }
    return sb.toString()
}

private const val REMOTE_ID_APP_CODE = 0x0D

/** 无人机 Remote ID（服务数据 0xFFFA、`[0]` 是 0x0D）：只认出来，内容在「无人机识别」里看。 */
internal fun remoteId(d: BleBytes): BleTranslation? {
    if (d.isEmpty() || d[0] != REMOTE_ID_APP_CODE) return null
    return BleTranslation(
        BleKind.REMOTE_ID,
        "无人机 Remote ID",
        BleOrigin.DRONE_ID,
        listOf(BleFact(FactLabel.DETAILS, FactValue.Code(ValueCode.SEE_DRONE_ID))),
    )
}

/**
 * 公司编号 0xFFFF（蓝牙组织留给测试用）：认成「测试广播」，数据按十六进制写出来。
 */
internal fun testAdvert(d: BleBytes): BleTranslation = BleTranslation(
    BleKind.TEST_ADVERT,
    TEST_ADVERT_TITLE,
    BleOrigin.BLUETOOTH_SIG,
    if (d.isEmpty()) emptyList() else listOf(BleFact(FactLabel.DATA, FactValue.Text(hexPreview(d)))),
)

/** 测试广播的名称；别的页面认「这是不是测试广播」时也用它。 */
const val TEST_ADVERT_TITLE = "测试广播"

/** UTF-8 解成文字，去掉首尾空白和 `\u0000`；空串为 null。 */
private fun utf8(b: BleBytes): String? {
    val bytes = ByteArray(b.size) { b[it].toByte() }
    return String(bytes, Charsets.UTF_8).trim { it <= ' ' || it == '\u0000' }.ifEmpty { null }
}
