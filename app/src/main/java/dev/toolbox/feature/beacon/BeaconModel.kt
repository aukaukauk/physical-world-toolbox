package dev.toolbox.feature.beacon

import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiseInterval
import dev.toolbox.core.bleperipheral.AdvertiseTxPower
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.bleperipheral.LEGACY_ADVERTISING_MAX_BYTES
import dev.toolbox.core.bleperipheral.encodeBleAdvertising
import dev.toolbox.core.bleperipheral.isActive
import dev.toolbox.core.bleperipheral.legacyAdvertisingSize
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import java.util.Locale
import kotlin.random.Random

/*
 * 信标发射页的状态和纯计算：输入框的文字 → 要发的内容（或哪里不对）、页面状态、几处格式化。单元测试覆盖。
 */

/** 三种格式，顺序同页签。 */
enum class BeaconFormat { IBEACON, EDDYSTONE, CUSTOM }

/**
 * 页面上填的全部内容，存的就是输入框里的原文，校验在 [planBeacon] 里做。
 *
 * @property companyId 自定义页签的公司编号，4 位十六进制（大端写法，和蓝牙组织的表一致）。
 * @property payload 自定义页签的数据，十六进制，可以带空格。
 */
data class BeaconDraft(
    val format: BeaconFormat = BeaconFormat.IBEACON,
    val uuid: String = "",
    val major: String = "1",
    val minor: String = "1",
    val measuredPowerDbm: Int = MEASURED_POWER_DEFAULT,
    val namespace: String = "",
    val instance: String = "",
    val companyId: String = "FFFF",
    val payload: String = "",
    val interval: AdvertiseInterval = AdvertiseInterval.NORMAL,
    val txPower: AdvertiseTxPower = AdvertiseTxPower.MEDIUM,
)

/** 内容哪里不对，每种对应页面上的一句话。 */
enum class BeaconProblem {
    UUID_FORMAT,
    MAJOR_RANGE,
    MINOR_RANGE,
    NAMESPACE_FORMAT,
    INSTANCE_FORMAT,
    COMPANY_FORMAT,
    BLOCKED_COMPANY,
    PAYLOAD_HEX,
    PAYLOAD_TOO_LONG,
}

/** 按当前填的内容，能不能发、发什么。 */
sealed interface BeaconPlan {
    /**
     * @property bytes 空中的字节（不含系统另加的部分），给页面看。
     * @property size 占传统广播的字节数（上限 31）。
     */
    data class Ready(val ad: BleAdData, val bytes: BleBytes, val size: Int) : BeaconPlan

    /** @property overBy [BeaconProblem.PAYLOAD_TOO_LONG] 时多出的字节数，其余为 0。 */
    data class Invalid(val problem: BeaconProblem, val overBy: Int = 0) : BeaconPlan
}

/** 信标一律不可连接：没有连接这回事，系统也就不加 Flags，31 字节全给内容。 */
const val BEACON_CONNECTABLE = false

/** 校验并编码当前页签的内容。 */
fun planBeacon(draft: BeaconDraft): BeaconPlan {
    val ad = when (draft.format) {
        BeaconFormat.IBEACON -> {
            if (parseHexExact(draft.uuid, 16) == null) return BeaconPlan.Invalid(BeaconProblem.UUID_FORMAT)
            val major = parseUInt16(draft.major) ?: return BeaconPlan.Invalid(BeaconProblem.MAJOR_RANGE)
            val minor = parseUInt16(draft.minor) ?: return BeaconPlan.Invalid(BeaconProblem.MINOR_RANGE)
            iBeaconAd(draft.uuid, major, minor, draft.measuredPowerDbm)
        }
        BeaconFormat.EDDYSTONE -> {
            if (parseHexExact(draft.namespace, 10) == null) return BeaconPlan.Invalid(BeaconProblem.NAMESPACE_FORMAT)
            if (parseHexExact(draft.instance, 6) == null) return BeaconPlan.Invalid(BeaconProblem.INSTANCE_FORMAT)
            eddystoneAd(draft.namespace, draft.instance, draft.measuredPowerDbm)
        }
        BeaconFormat.CUSTOM -> {
            val company = parseCompanyId(draft.companyId) ?: return BeaconPlan.Invalid(BeaconProblem.COMPANY_FORMAT)
            if (BeaconGuard.blocked(company)) return BeaconPlan.Invalid(BeaconProblem.BLOCKED_COMPANY)
            val payload = parseHex(draft.payload) ?: return BeaconPlan.Invalid(BeaconProblem.PAYLOAD_HEX)
            customAd(company, payload)
        }
    }
    val size = legacyAdvertisingSize(ad, BEACON_CONNECTABLE)
    if (size > LEGACY_ADVERTISING_MAX_BYTES) {
        return BeaconPlan.Invalid(BeaconProblem.PAYLOAD_TOO_LONG, size - LEGACY_ADVERTISING_MAX_BYTES)
    }
    return BeaconPlan.Ready(ad, BleBytes(encodeBleAdvertising(ad)), size)
}

/** 0…65535 的十进制整数；空、超范围、有别的字符时为 null。 */
fun parseUInt16(text: String): Int? {
    val t = text.trim()
    if (t.isEmpty() || t.length > 5 || !t.all { it in '0'..'9' }) return null
    return t.toInt().takeIf { it <= 0xFFFF }
}

/** 4 位十六进制的公司编号；可带「0x」。 */
fun parseCompanyId(text: String): Int? {
    val t = text.trim().removePrefix("0x").removePrefix("0X")
    if (t.length != 4) return null
    return t.toIntOrNull(16)
}

/** 页面的全部状态。 */
data class BeaconUiState(
    /** 本机有低功耗蓝牙。 */
    val present: Boolean,
    val bluetoothOn: Boolean,
    val draft: BeaconDraft = BeaconDraft(),
    val plan: BeaconPlan = planBeacon(draft),
    val advertiser: AdvertiserState = AdvertiserState.Idle,
    val elapsedSeconds: Long = 0,
    /** 上次的内容已经读回来了；读回来之前不能开始，输入框也先不出。 */
    val loaded: Boolean = false,
    /** 内容被整体换掉（读回存档、换一个 UUID）的次数：输入框按它重建。 */
    val revision: Int = 0,
) {
    /** 已经交给系统或正在发：按钮是「停止」，内容不能改。 */
    val running: Boolean get() = advertiser.isActive

    val advertising: Boolean get() = advertiser is AdvertiserState.Advertising

    /** 芯片不能当外设发广播：主读数区换成说明，主按钮禁用。 */
    val advertiserUnsupported: Boolean
        get() = (advertiser as? AdvertiserState.Failed)?.reason == AdvertiseFailure.UNSUPPORTED

    /** 内容、开关都允许开始（权限另看闸门）。 */
    val canStart: Boolean get() = present && bluetoothOn && loaded && plan is BeaconPlan.Ready && !advertiserUnsupported
}

/** 主读数区放什么，按顺序排查。 */
enum class BeaconPanel {
    /** 本机没有低功耗蓝牙。 */
    ABSENT,

    /** 还没有「附近设备」权限。 */
    PROMPT,
    BLUETOOTH_OFF,

    /** 芯片不能当外设发广播（系统回了「不支持」）。 */
    NO_ADVERTISER,
    MAIN,
}

/** @param permissionReady 权限闸门放行了（Android 11 及以下恒为真）。 */
fun beaconPanel(state: BeaconUiState, permissionReady: Boolean): BeaconPanel = when {
    !state.present -> BeaconPanel.ABSENT
    !permissionReady -> BeaconPanel.PROMPT
    !state.bluetoothOn -> BeaconPanel.BLUETOOTH_OFF
    state.advertiserUnsupported -> BeaconPanel.NO_ADVERTISER
    else -> BeaconPanel.MAIN
}

/**
 * 内容、发射、字节三张白卡片出不出。格式页签在主读数区里，没权限时读数区换成了权限提示、页签跟着不在，
 * 这时出卡片就只能填一种格式，所以只在主读数区时出；存档读回来之前也不出，免得先显示空框再跳成上次的内容。
 */
fun beaconShowsCards(panel: BeaconPanel, loaded: Boolean): Boolean = panel == BeaconPanel.MAIN && loaded

/** 主按钮能不能点：进行中总能点「停止」；否则要权限、开关、内容都齐。 */
fun beaconToggleEnabled(state: BeaconUiState, permissionReady: Boolean): Boolean =
    state.running || (permissionReady && state.canStart)

/**
 * 读数区那句说明要不要设成读屏的活动区域。广播中这句带每秒跳的计时，设了读屏就每秒重念一遍，
 * 这时状态的变化交给状态标签去念；其余几种说的是状态本身或没发出去的原因，变了就念。
 */
fun beaconStatusLive(advertiser: AdvertiserState): Boolean = advertiser !is AdvertiserState.Advertising

/** 已广播多久：「mm:ss」，一小时以上「h:mm:ss」。 */
fun formatElapsed(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec) else String.format(Locale.ROOT, "%02d:%02d", m, sec)
}

/** 带符号的 dBm 数：负号用「−」，正数带「+」，0 不带。 */
fun formatSignedDbm(dbm: Int): String = when {
    dbm < 0 -> "−${-dbm}"
    dbm > 0 -> "+$dbm"
    else -> "0"
}

// ── 输入框过滤（输入框只收这些字符） ──

/** UUID：十六进制和连字符，转大写，最多 36 个字符。 */
fun filterUuidInput(text: String): String =
    text.filter { it == '-' || it.digitToIntOrNull(16) != null }.uppercase(Locale.ROOT).take(36)

/** 定长十六进制（命名空间、实例、公司编号）：去掉粘贴进来的「0x」，只留 0–9、A–F，转大写，最多 [digits] 位。 */
fun filterHexInput(text: String, digits: Int): String =
    text.trim().removePrefix("0x").removePrefix("0X")
        .filter { it.digitToIntOrNull(16) != null }.uppercase(Locale.ROOT).take(digits)

/** Major、Minor：只留数字，最多 5 位。 */
fun filterUInt16Input(text: String): String = text.filter { it in '0'..'9' }.take(5)

/**
 * 自定义数据：十六进制和空格，转大写。粘贴进来的「0x01 0x02」先把每段开头的「0x」连同 0 一起去掉，
 * 只删 x 会把 0 留下、拼成别的字节。上限放宽到 32 字节的量，多出来的由校验提示「多了几字节」。
 */
fun filterPayloadInput(text: String): String {
    val kept = text.replace(HEX_PREFIX, "")
        .filter { it == ' ' || it.digitToIntOrNull(16) != null }.uppercase(Locale.ROOT)
    return kept.take(PAYLOAD_INPUT_MAX_CHARS)
}

/** 一段十六进制开头的「0x」：前面紧挨着十六进制数字的不算（那个 0 是数据）。 */
private val HEX_PREFIX = Regex("(?<![0-9A-Fa-f])0[xX]")

/** 自定义数据输入框最多几个字符：32 字节两位一组、空格分开。 */
const val PAYLOAD_INPUT_MAX_CHARS = 32 * 3

// ── 第一次打开时的随机内容 ──

/** 随机 UUID 的写法（大写、带连字符），按第 4 版随机 UUID 设版本位和变体位。 */
fun randomBeaconUuid(random: Random): String {
    val b = random.nextBytes(16)
    b[6] = ((b[6].toInt() and 0x0F) or 0x40).toByte()
    b[8] = ((b[8].toInt() and 0x3F) or 0x80).toByte()
    val hex = hexOf(b)
    return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
}

/** 随机的 [bytes] 字节，写成连续的大写十六进制。 */
fun randomHex(random: Random, bytes: Int): String = hexOf(random.nextBytes(bytes))

/** 自定义页签的默认数据：随机 4 字节，两位一组、空格分开。两台手机默认发的内容就不一样。 */
fun randomPayload(random: Random): String = BleBytes(random.nextBytes(4)).hex()

/** 第一次打开时的内容：UUID、命名空间、实例、自定义数据都随机生成，存下来以后不变，方便反复测试。 */
fun freshBeaconDraft(random: Random): BeaconDraft = BeaconDraft(
    uuid = randomBeaconUuid(random),
    namespace = randomHex(random, 10),
    instance = randomHex(random, 6),
    payload = randomPayload(random),
)

private fun hexOf(bytes: ByteArray): String = bytes.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
