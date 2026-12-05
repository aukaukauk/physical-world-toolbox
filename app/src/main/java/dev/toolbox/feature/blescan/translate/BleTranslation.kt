package dev.toolbox.feature.blescan.translate

import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.COMPANY_APPLE
import dev.toolbox.core.source.bluetooth.bleShortUuid
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/*
 * 广播翻译：把一台设备广播里的厂商数据、服务数据认成「这是什么设备」，能读出的读数（耳机电量、温湿度、跟踪器状态）
 * 一并拆出来。全是纯函数，不碰 Android 的类，单元测试覆盖。
 *
 * 按公司编号或服务 UUID 分派到各个解码函数；以后加一种格式只加一个函数和分派表里的一行。
 * 解码函数拿到的是别人广播的任意字节：每个函数先查长度，不够就返回 null；最外面 [translate] 再兜一层，
 * 任何一个解码函数抛了异常都当作没认出，不让坏数据把整页弄崩。
 *
 * 名称（「AirPods Pro」「BTHome 传感器」）是专有名词，和 BleNames 一样放在代码里当查表数据；
 * 标签、状态词、单位是枚举，文案在资源里。
 */

/** 「种类」筛选的几组。 */
enum class BleKindGroup { AUDIO, TRACKER, SENSOR, BROADCAST_AUDIO, OTHER }

/**
 * 认出来的种类。声明顺序就是一台设备同时认出几种时的先后。
 *
 * @property keyword 搜索框里能搜到它的英文词（名称之外再给一个）。
 */
enum class BleKind(val group: BleKindGroup, val keyword: String) {
    TRACKER(BleKindGroup.TRACKER, "tracker"),
    AIRPODS(BleKindGroup.AUDIO, "airpods"),
    FAST_PAIR(BleKindGroup.AUDIO, "fast pair"),
    AURACAST(BleKindGroup.BROADCAST_AUDIO, "auracast"),
    BTHOME(BleKindGroup.SENSOR, "bthome"),
    MIBEACON(BleKindGroup.SENSOR, "mibeacon"),
    SWIFT_PAIR(BleKindGroup.OTHER, "swift pair"),
    REMOTE_ID(BleKindGroup.OTHER, "remote id"),
    APPLE_DEVICE(BleKindGroup.OTHER, "apple"),
    WINDOWS_BEACON(BleKindGroup.OTHER, "windows"),
    EXPOSURE(BleKindGroup.OTHER, "exposure"),
    IBEACON(BleKindGroup.OTHER, "ibeacon"),
    EDDYSTONE(BleKindGroup.OTHER, "eddystone"),
    TEST_ADVERT(BleKindGroup.OTHER, "test"),
}

/** 这种格式是谁定的（卡片上每一项右边的小标签）。 */
enum class BleOrigin {
    APPLE, GOOGLE, MICROSOFT, SAMSUNG, XIAOMI, BTHOME, BLUETOOTH_SIG, DULT, TILE, CHIPOLO, PEBBLEBEE, APPLE_GOOGLE, DRONE_ID,
}

/** 一项读数的名称。 */
enum class FactLabel {
    LEFT, RIGHT, CASE, BATTERY, STATE, MODEL, MODEL_NAME, PAIRING, NAME, ADVERT_TYPE, PRODUCT_ID,
    TEMPERATURE, HUMIDITY, PRESSURE, ILLUMINANCE, VOLTAGE, CO2, PM25, DOOR, WINDOW, OPENING, MOTION, OCCUPANCY, BUTTON,
    URL, FRAME, UUID, MAJOR, MINOR, MEASURED_POWER, NETWORK_ID, DATA, DETAILS,
    BROADCAST_NAME, ENCRYPTED, QUALITY, BROADCAST_ID, PROGRAM, LANGUAGE, PERIODIC_INTERVAL,
}

/** 页面换成文案的状态词。 */
enum class ValueCode {
    YES, NO, OPEN, CLOSED, DETECTED, CLEAR, PRESSED,
    SEPARATED, NEAR_OWNER, STATE_UNKNOWN,
    BATTERY_FULL, BATTERY_MEDIUM, BATTERY_LOW, BATTERY_CRITICAL,
    NEEDS_NETWORK, SEE_DRONE_ID,
    UNKNOWN, QUALITY_STANDARD, QUALITY_HIGH, QUALITY_BOTH, QUALITY_NONE,
}

/** 读数的单位。 */
enum class FactUnit {
    CELSIUS, PERCENT, HECTOPASCAL, LUX, VOLT, PPM, MICROGRAM_PER_M3, DBM,

    /** 「≈ 100 ms」：由接收方换算出来的近似值。 */
    MILLISECOND_APPROX,
}

sealed interface FactValue {
    /** 排好的数字编号、名称、十六进制、网址。 */
    data class Text(val text: String) : FactValue

    /** 电量；[percent] 为 null 是设备自己说不知道。 */
    data class Level(val percent: Int?, val charging: Boolean = false) : FactValue

    /** 页面换成文案的状态词。 */
    data class Code(val code: ValueCode) : FactValue

    /** 带单位的数，[decimals] 是该显示几位小数（按格式的分辨率定）。 */
    data class Quantity(val value: Double, val decimals: Int, val unit: FactUnit) : FactValue
}

/**
 * 一项读数。
 *
 * @property inRow 列表行里也写它（电量、温湿度、跟踪器状态）；行里最多写两项。
 */
data class BleFact(val label: FactLabel, val value: FactValue, val inRow: Boolean = false)

/**
 * 认出来的一种东西。
 *
 * @property title 名称，列表行里代替公司名。
 * @property unreadable 认出了格式，但内容是加密的，读不出读数。
 * @property shortTitle 列表行里用的短名称；null 时行里也用 [title]。
 */
data class BleTranslation(
    val kind: BleKind,
    val title: String,
    val origin: BleOrigin,
    val facts: List<BleFact> = emptyList(),
    val unreadable: Boolean = false,
    val shortTitle: String? = null,
) {
    /** 列表行里写的名称。 */
    val rowTitle: String get() = shortTitle ?: title
}

/** 厂商数据按公司编号分派。 */
private val byCompany: Map<Int, (BleBytes) -> List<BleTranslation>> = mapOf(
    COMPANY_APPLE to ::appleTranslations,
    COMPANY_MICROSOFT to { d -> listOfNotNull(microsoft(d)) },
    COMPANY_TEST to { d -> listOf(testAdvert(d)) },
)

/** 服务数据按 16 位服务 UUID 分派。 */
private val byServiceData: Map<Int, (BleBytes, BleAdData) -> BleTranslation?> = mapOf(
    0xFE2C to { d, _ -> fastPair(d) },
    0xFCD2 to { d, _ -> btHome(d) },
    0xFE95 to { d, _ -> miBeacon(d) },
    0xFD6F to { _, _ -> exposureNotification() },
    0xFEAA to { d, _ -> eddystone(d) },
    0xFFFA to { d, _ -> remoteId(d) },
)

/**
 * 一台设备认出来的全部东西，按 [BleKind] 的声明顺序；同一种只留第一条。没有广播内容或一样也没认出时为空表。
 */
fun translate(device: BleDevice): List<BleTranslation> {
    val ad = device.advertising ?: return emptyList()
    return translate(ad, device.periodicIntervalMillis, device.name)
}

/**
 * @param periodicIntervalMillis 设备的周期广播间隔，广播音频那一条用。
 * @param deviceName 设备名，广播音频没有广播名时退到它。
 */
fun translate(ad: BleAdData, periodicIntervalMillis: Int? = null, deviceName: String? = null): List<BleTranslation> {
    val found = ArrayList<BleTranslation>()
    trackerOf(ad)?.let { found += findNetworkTranslation(it) }
    // 广播音频要把 0x1852、0x1856 两份服务数据和广播名合起来看，不走按单个 UUID 的分派表
    runCatching { auracastOf(ad, periodicIntervalMillis, deviceName) }.getOrNull()?.let { found += auracastTranslation(it) }
    for (m in ad.manufacturerData) {
        val decode = byCompany[m.companyId] ?: continue
        found += runCatching { decode(m.data) }.getOrDefault(emptyList())
    }
    for (s in ad.serviceData) {
        val short = bleShortUuid(s.uuid) ?: continue
        if (short > 0xFFFF) continue
        val decode = byServiceData[short.toInt()] ?: continue
        runCatching { decode(s.data, ad) }.getOrNull()?.let { found += it }
    }
    return found.distinctBy { it.kind }.sortedBy { it.kind.ordinal }
}

/**
 * 查找网络认出来的那一条。离线的苹果手机、平板、电脑也发查找网络的帧，但它们不是跟踪器：
 * 归到「苹果设备」，不进「跟踪器」筛选；状态只在详情里写，不进列表行（「已和主人分开」说的是跟踪器）。
 */
internal fun findNetworkTranslation(s: TrackerSighting): BleTranslation {
    if (s.network == TrackerNetwork.APPLE_FIND_MY && s.appleKind == AppleKind.DEVICE) {
        val state = BleFact(FactLabel.STATE, FactValue.Code(stateCode(s.state)))
        return BleTranslation(BleKind.APPLE_DEVICE, trackerTitle(s), BleOrigin.APPLE, listOf(state))
    }
    return trackerTranslation(s)
}

/** 跟踪器的那一条：状态、电量（有的话）、网络编号（防跟踪标准才有）。 */
internal fun trackerTranslation(s: TrackerSighting): BleTranslation {
    val facts = buildList {
        add(BleFact(FactLabel.STATE, FactValue.Code(stateCode(s.state)), inRow = true))
        s.battery?.let { add(BleFact(FactLabel.BATTERY, FactValue.Code(batteryCode(it)), inRow = true)) }
        s.networkId?.let { add(BleFact(FactLabel.NETWORK_ID, FactValue.Text(it.toString()))) }
    }
    return BleTranslation(BleKind.TRACKER, trackerTitle(s), trackerOrigin(s.network), facts)
}

private fun stateCode(s: TrackerState): ValueCode = when (s) {
    TrackerState.SEPARATED -> ValueCode.SEPARATED
    TrackerState.NEAR_OWNER -> ValueCode.NEAR_OWNER
    TrackerState.UNKNOWN -> ValueCode.STATE_UNKNOWN
}

private fun batteryCode(b: TrackerBattery): ValueCode = when (b) {
    TrackerBattery.FULL -> ValueCode.BATTERY_FULL
    TrackerBattery.MEDIUM -> ValueCode.BATTERY_MEDIUM
    TrackerBattery.LOW -> ValueCode.BATTERY_LOW
    TrackerBattery.CRITICAL -> ValueCode.BATTERY_CRITICAL
}

private fun trackerOrigin(n: TrackerNetwork): BleOrigin = when (n) {
    TrackerNetwork.APPLE_FIND_MY -> BleOrigin.APPLE
    TrackerNetwork.GOOGLE_FIND_HUB -> BleOrigin.GOOGLE
    TrackerNetwork.DULT -> BleOrigin.DULT
    TrackerNetwork.SAMSUNG_SMARTTAG -> BleOrigin.SAMSUNG
    TrackerNetwork.TILE -> BleOrigin.TILE
    TrackerNetwork.CHIPOLO -> BleOrigin.CHIPOLO
    TrackerNetwork.PEBBLEBEE -> BleOrigin.PEBBLEBEE
}

/** 一台设备在搜索框里能被搜到的词：认出来的名称、种类的英文词，以及广播音频的广播名。 */
fun translationKeywords(translations: List<BleTranslation>): List<String> =
    translations.flatMap { t ->
        listOf(t.title, t.kind.keyword) +
            t.facts.mapNotNull { f -> (f.value as? FactValue.Text)?.text?.takeIf { f.label == FactLabel.BROADCAST_NAME } }
    }

// ── 共用的小工具 ──

/** 蓝牙组织留给测试用的公司编号。 */
internal const val COMPANY_TEST = 0xFFFF
internal const val COMPANY_MICROSOFT = 0x0006

/**
 * 小数按固定位数排：不跟系统语言走（`Locale.ROOT`），负号用「−」，四舍五入后是 0 的不带负号。
 */
fun formatDecimal(value: Double, decimals: Int): String {
    val d = decimals.coerceAtLeast(0)
    val scale = 10.0.pow(d)
    val rounded = (abs(value) * scale).roundToLong() / scale
    val text = String.format(Locale.ROOT, "%.${d}f", rounded)
    return if (value < 0 && rounded != 0.0) "−$text" else text
}

/** 小端无符号整数：从 [at] 起 [count] 字节。 */
internal fun BleBytes.uLe(at: Int, count: Int): Long {
    var v = 0L
    for (k in count - 1 downTo 0) v = (v shl 8) or this[at + k].toLong()
    return v
}

/** 小端有符号整数。 */
internal fun BleBytes.sLe(at: Int, count: Int): Long {
    val u = uLe(at, count)
    val bits = 8 * count
    return if (u and (1L shl (bits - 1)) != 0L) u - (1L shl bits) else u
}
