package dev.toolbox.core.nfc.emv

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

/** 读一张银行卡的结果。 */
sealed interface EmvResult {
    data class Card(val card: EmvCard) : EmvResult

    /** 卡上没有支付应用：目录选不中，已知的支付应用标识也一个都选不中。 */
    data object NotPaymentCard : EmvResult

    /** 一个应用都没选中就断了，或者目录里列出的应用全被拒绝。 */
    data class Failed(val problem: EmvProblem) : EmvResult
}

/** 在哪一步没走通。[sw] 是卡回的状态字；为 null 表示通信断了（多半是卡移开了）。 */
data class EmvProblem(val step: EmvStep, val sw: Int?)

/** 读卡的几步，按先后顺序。[DATA] 是交易计数、密码剩余次数、电子现金余额这几条「取数据」。 */
enum class EmvStep { DIRECTORY, SELECT, PROCESSING_OPTIONS, RECORDS, DATA, LOG }

enum class CardNetwork { UNIONPAY, VISA, MASTERCARD, AMEX, JCB, DISCOVER, OTHER }

/** 银联应用标识末尾给出的类别。别的卡组织不从应用标识区分，为 null。 */
enum class AppKind { DEBIT, CREDIT, QUASI_CREDIT, CASH }

/**
 * 一张银行卡对任何读卡器都公开的部分。完整卡号不在这里：只有后四位和位数。
 *
 * @property apps 卡上的支付应用；第一个是读出下面这些字段的那个应用。
 * @property issuerCountry 发卡国家的 ISO 3166 数字码。
 * @property atc 交易计数器（每次「取处理选项」加 1，这次读卡也算一次）。
 * @property cashBalanceMinor 银联电子现金余额，单位分。
 * @property problem 读到一半没走通的那一步；全部读完为 null。没读到的字段为 null。
 */
data class EmvCard(
    val network: CardNetwork,
    val apps: List<EmvApp>,
    val panLast4: String?,
    val panLength: Int?,
    val expiry: YearMonth?,
    val effective: LocalDate?,
    val issuerCountry: Int?,
    val atc: Int?,
    val pinTries: Int?,
    val cashBalanceMinor: Long?,
    val log: List<EmvLogEntry>,
    val logStatus: LogStatus,
    val problem: EmvProblem?,
)

/** [label] 是卡里写的应用名（标签 50，没有时用 9F12），原样显示。 */
data class EmvApp(val aidHex: String, val label: String?, val kind: AppKind?)

/**
 * 卡里的一条交易日志。[amountMinor] 以最小货币单位计，[currency] 是 ISO 4217 数字码，[type] 是交易类型字节，
 * [merchant] 是去掉空白的商户名（解不出或含不可见字符时为 null）。
 */
data class EmvLogEntry(
    val time: LocalDateTime?,
    val amountMinor: Long?,
    val currency: Int?,
    val type: Int?,
    val merchant: String?,
)

/**
 * 交易日志：卡没有日志入口 / 读完了 / 读的过程中断了（可能一条都还没读到）/
 * 有入口但读不出（格式取不到、记录和格式对不上，或第一条就被卡拒绝；不猜）。
 */
enum class LogStatus { NONE, READ, PARTIAL, UNREADABLE }

/** 已知的支付应用标识。目录选不中时逐个直接试；前 5 字节（RID）定卡组织。 */
internal val KNOWN_AIDS: List<String> = listOf(
    "A000000333010101", // 银联借记
    "A000000333010102", // 银联贷记
    "A000000333010103", // 银联准贷记
    "A000000333010106", // 银联电子现金
    "A0000000031010", // Visa
    "A0000000041010", // Mastercard
    "A00000002501", // American Express
    "A0000000651010", // JCB
    "A0000001523010", // Discover
)

/** 按应用标识的前 5 字节认卡组织。 */
fun networkOf(aidHex: String): CardNetwork = when (aidHex.uppercase().take(10)) {
    "A000000333" -> CardNetwork.UNIONPAY
    "A000000003" -> CardNetwork.VISA
    "A000000004" -> CardNetwork.MASTERCARD
    "A000000025" -> CardNetwork.AMEX
    "A000000065" -> CardNetwork.JCB
    "A000000152" -> CardNetwork.DISCOVER
    else -> CardNetwork.OTHER
}

/** 银联应用标识（A000000333 01 01 xx）末字节给出的类别。 */
fun appKindOf(aidHex: String): AppKind? {
    val aid = aidHex.uppercase()
    if (!aid.startsWith("A00000033301") || aid.length != 16) return null
    return when (aid.substring(12)) {
        "0101" -> AppKind.DEBIT
        "0102" -> AppKind.CREDIT
        "0103" -> AppKind.QUASI_CREDIT
        "0106" -> AppKind.CASH
        else -> null
    }
}

/**
 * 「取处理选项」时按卡要的数据对象列表（PDOL）填的值。表里没有的标签填 0。
 * 终端交易属性取非接读卡器常用的默认值；货币和国家填中国。
 */
internal fun pdolValue(tag: Int, today: LocalDate, unpredictable: ByteArray): ByteArray? = when (tag) {
    0x9F66 -> byteArrayOf(0x26, 0x00, 0x00, 0x00)
    0x9F02, 0x9F03 -> ByteArray(6)
    0x9F1A, 0x5F2A -> byteArrayOf(0x01, 0x56)
    0x9A -> byteArrayOf(bcd(today.year % 100), bcd(today.monthValue), bcd(today.dayOfMonth))
    0x9C -> byteArrayOf(0x00)
    0x9F35 -> byteArrayOf(0x22)
    0x9F37 -> unpredictable.copyOf()
    else -> null
}

private fun bcd(value: Int): Byte = (((value / 10) shl 4) or (value % 10)).toByte()
