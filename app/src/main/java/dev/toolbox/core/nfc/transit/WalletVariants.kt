package dev.toolbox.core.nfc.transit

import dev.toolbox.core.nfc.apdu.ApduLostException
import dev.toolbox.core.nfc.apdu.send
import java.time.LocalDate
import java.time.Month

/**
 * PBOC 风格电子钱包族里的一种卡：怎么选中钱包应用、卡信息在哪、记录怎么解析。余额的读法全族一样。
 * 发给卡的命令都抛 [ApduLostException] 表示通信断了，由 [WalletReader] 统一处理。
 */
internal interface WalletVariant {
    val scheme: TransitScheme

    /** 只在这些射频类型上试。 */
    val techs: Set<TransitTech>

    /** 余额读到 0 时要不要再查一次透支金额。 */
    val queriesOverdraft: Boolean

    /** 要读的记录文件的 SFI，按顺序。第一个是必有的，后面的是可选的。 */
    val recordFiles: List<Int>

    /** 按名选应用，认出这种卡。 */
    fun open(apdu: ApduTransport): WalletOpen

    /**
     * 选中以后、读余额之前要做的事，返回这时的状态。多数卡选中的就是钱包应用，原样返回；
     * 卡信息和钱包在两个应用里的卡（岭南通）在这里读卡信息、再选钱包应用。通信断了抛 [ApduLostException]。
     */
    fun enterWallet(apdu: ApduTransport, selected: WalletOpen.Opened): WalletOpen.Opened = selected

    /** 钱包已是当前应用、余额已经读过之后读卡信息；之前已经带出来的直接返回。没读成时放进 [WalletInfo.gap]。 */
    fun readInfo(apdu: ApduTransport, opened: WalletOpen.Opened): WalletInfo

    /** 23 字节的一条记录 → 一笔交易。 */
    fun parseRecord(record: ByteArray): TransitTransaction = parseStandardRecord(record)

    /** 读到的记录要配的提示（记录的格式有缺憾时）。 */
    fun recordNotices(transactions: List<TransitTransaction>): List<TransitNotice> = emptyList()
}

internal sealed interface WalletOpen {
    /** 卡上没有这个应用（6A82）。 */
    data object Absent : WalletOpen

    /** 有但选不中：卡回了别的状态字。 */
    data class Refused(val sw: Int) : WalletOpen

    /**
     * 选中了。[info] 是读余额之前就读到的卡信息（多数卡没有）。
     * [walletGap] 不为 null：钱包应用没进去（选钱包应用被拒绝或通信断了），余额和记录都不读，缺口记成它。
     */
    class Opened(val info: WalletInfo? = null, val walletGap: TransitGap? = null) : WalletOpen
}

/**
 * 卡信息文件里取出的东西。没读成或格式不对时 [gap] 说明原因，取不出的字段为 null。
 * [facts]、[notices] 原样放进 [TransitCard]。
 */
internal class WalletInfo(
    val cardNumber: String?,
    val validFrom: LocalDate?,
    val validUntil: LocalDate?,
    val gap: TransitGap? = null,
    val facts: List<TransitFact> = emptyList(),
    val notices: List<TransitNotice> = emptyList(),
) {
    /** 有没有任何一项能显示的东西。 */
    val readable: Boolean get() = cardNumber != null || validFrom != null || validUntil != null || facts.isNotEmpty()

    companion object {
        fun missing(cause: TransitGap.Cause, sw: Int? = null) =
            WalletInfo(null, null, null, TransitGap(TransitPart.CARD_INFO, cause, sw))
    }
}

/** 交通联合（JT/T 978.2）。唯一在真卡上验证过的读法，发给卡的命令保持原样。 */
internal object TUnionWallet : WalletVariant {
    override val scheme = TransitScheme.T_UNION
    override val techs = setOf(TransitTech.ISO_DEP_A, TransitTech.ISO_DEP_B)
    override val queriesOverdraft = true
    override val recordFiles = listOf(0x18)

    override fun open(apdu: ApduTransport): WalletOpen = selectByName(apdu, "00A4040008A00000063201010500")

    override fun readInfo(apdu: ApduTransport, opened: WalletOpen.Opened): WalletInfo {
        opened.info?.let { return it }
        // 公共应用信息文件：卡号在第 10 到 19 字节，启用日、有效期在第 20、24 字节
        val reply = apdu.send("00B095001E".hexToByteArray())
        if (!reply.ok) return WalletInfo.missing(TransitGap.Cause.REFUSED, reply.sw)
        val info = reply.data
        if (info.size != 30) return WalletInfo.missing(TransitGap.Cause.MALFORMED)
        val pan = info.toHexString(10, 20)
        // 公共文件通常左补一个 0，压缩数字型卡号也可在右端用 F 补齐。
        val number = if (pan.endsWith('f')) pan.trimEnd('f') else pan.removePrefix("0")
        val valid = number.length in 16..19 && number.all { it in '0'..'9' }
        // 卡号格式不对时日期照常给：这份文件的布局在真卡上核对过，日期是各自独立的 BCD 字段
        return WalletInfo(
            cardNumber = number.takeIf { valid },
            validFrom = info.dateAt(20),
            validUntil = info.dateAt(24),
            gap = if (valid) null else TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED),
        )
    }
}

/**
 * 住建部城市一卡通互联互通卡。余额和记录的读法同交通联合，记录可能分在几个文件里。
 * 卡信息文件里的序列号怎么换算成卡面号码各家说法不一，不当卡号用，只原样给出序列号和城市代码。
 */
internal object CityUnionWallet : WalletVariant {
    override val scheme = TransitScheme.CITY_UNION

    // 有一种 B 型的校园卡也应这个应用号，但不是交通卡
    override val techs = setOf(TransitTech.ISO_DEP_A)

    // 没有资料说这种卡支持透支查询，余额是 0 就显示 0
    override val queriesOverdraft = false

    // 本地消费、异地消费、充值在有的城市分开记，哪个文件装什么说法不一：都按同一布局试读，合并后按时间排，不靠文件号判断收支
    override val recordFiles = listOf(0x18, 0x10, 0x1A, 0x06)

    override fun open(apdu: ApduTransport): WalletOpen = selectByName(apdu, "00A4040009A0000000038698070100")

    override fun readInfo(apdu: ApduTransport, opened: WalletOpen.Opened): WalletInfo {
        opened.info?.let { return it }
        // 整个文件读出来（Le 为 0），标准长度是 30 字节
        val reply = apdu.send("00B0950000".hexToByteArray())
        if (!reply.ok) return WalletInfo.missing(TransitGap.Cause.REFUSED, reply.sw)
        if (reply.data.size < CITY_UNION_INFO_MIN_SIZE) return WalletInfo.missing(TransitGap.Cause.MALFORMED)
        return parseCityUnionInfo(reply.data)
    }
}

/**
 * 住建部卡的卡信息文件（至少 28 字节）：城市代码在第 2、3 字节，应用序列号在第 12 到 19 字节，
 * 启用日、有效期在第 20、24 字节。两个日期都解析得出、启用日又不晚于有效期才用。
 */
internal fun parseCityUnionInfo(info: ByteArray): WalletInfo {
    val city = info.toHexString(2, 4).uppercase()
    // 重庆卡这份文件里日期和序列号的位置据说不一样（只有一个来源）：这两样不给，只给城市代码
    if (city == CHONGQING_CITY_CODE) {
        return WalletInfo(null, null, null, facts = listOf(TransitFact(TransitFactKey.CITY_CODE, TransitFactValue.Code(city))))
    }
    val serial = info.toHexString(12, 20).uppercase()
    // 全 0、全 F 是没写过的序列号，这一行不出。不记卡信息缺口：这种卡本来就不显示卡号，
    // 城市代码和有效期又照常显示，再说卡信息没读到就和页面对不上了
    val written = serial.any { it != '0' } && serial.any { it != 'F' }
    val from = info.dateAt(20)
    val until = info.dateAt(24)
    val paired = from != null && until != null && !from.isAfter(until)
    return WalletInfo(
        cardNumber = null,
        validFrom = from.takeIf { paired },
        validUntil = until.takeIf { paired },
        facts = buildList {
            add(TransitFact(TransitFactKey.CITY_CODE, TransitFactValue.Code(city)))
            if (written) add(TransitFact(TransitFactKey.SERIAL_RAW, TransitFactValue.Code(serial)))
        },
        // 页面上出现了序列号，就要说明它不一定是卡面号码
        notices = if (written) listOf(TransitNotice.CITY_UNION_SERIAL) else emptyList(),
    )
}

/** 住建部卡信息至少要到有效期为止（标准长度是 30 字节）。 */
private const val CITY_UNION_INFO_MIN_SIZE = 28

/** 重庆的城市代码。 */
private const val CHONGQING_CITY_CODE = "4000"

/** 深圳通（按名选 PAY.SZT 的 CPU 卡）。余额和记录的读法同交通联合，卡号存成小端的 4 字节整数。 */
internal object ShenzhenWallet : WalletVariant {
    override val scheme = TransitScheme.SHENZHEN
    override val techs = setOf(TransitTech.ISO_DEP_A, TransitTech.ISO_DEP_B)

    // 没有资料说这种卡支持透支查询，余额是 0 就显示 0
    override val queriesOverdraft = false
    override val recordFiles = listOf(0x18)

    override fun open(apdu: ApduTransport): WalletOpen = selectByName(apdu, "00A40400075041592E535A5400")

    override fun readInfo(apdu: ApduTransport, opened: WalletOpen.Opened): WalletInfo {
        opened.info?.let { return it }
        // 整个文件读出来（Le 为 0）：文件是 32 字节，写死 30 字节会截掉末尾
        val reply = apdu.send("00B0950000".hexToByteArray())
        if (!reply.ok) return WalletInfo.missing(TransitGap.Cause.REFUSED, reply.sw)
        val info = reply.data
        if (info.size < SHENZHEN_INFO_MIN_SIZE) return WalletInfo.missing(TransitGap.Cause.MALFORMED)
        // 卡号在第 16 到 19 字节，低字节在前，按十进制写、不补零。全 0 说明这里没写卡号
        val number = info.uint32LeAt(16).takeIf { it != 0L }?.toString()
        return WalletInfo(
            cardNumber = number,
            validFrom = info.dateAt(20),
            validUntil = info.dateAt(24),
            gap = if (number == null) TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED) else null,
        )
    }
}

/** 深圳通卡信息至少要到有效期为止（文件本身是 32 字节）。 */
private const val SHENZHEN_INFO_MIN_SIZE = 28

private fun ByteArray.uint32LeAt(offset: Int): Long {
    var value = 0L
    for (i in offset + 3 downTo offset) value = (value shl 8) or (this[i].toLong() and 0xFF)
    return value
}

/**
 * 武汉通（按名选 AP1.WHCTC 的 CPU 卡）。余额和记录的读法同交通联合。
 * 卡里的编号有两种读法，各得出不同位数的号码，哪个是卡面号码没有定论：不当卡号用，也不显示；只用应用内卡信息文件里的日期。
 */
internal object WuhanWallet : WalletVariant {
    override val scheme = TransitScheme.WUHAN
    override val techs = setOf(TransitTech.ISO_DEP_A, TransitTech.ISO_DEP_B)

    // 没有资料说这种卡支持透支查询，余额是 0 就显示 0
    override val queriesOverdraft = false
    override val recordFiles = listOf(0x18)

    override fun open(apdu: ApduTransport): WalletOpen = selectByName(apdu, "00A40400094150312E574843544300")

    override fun readInfo(apdu: ApduTransport, opened: WalletOpen.Opened): WalletInfo {
        opened.info?.let { return it }
        // 整个文件读出来（Le 为 0）
        val reply = apdu.send("00B0950000".hexToByteArray())
        if (!reply.ok) return WalletInfo.missing(TransitGap.Cause.REFUSED, reply.sw)
        if (reply.data.size < WUHAN_INFO_MIN_SIZE) return WalletInfo.missing(TransitGap.Cause.MALFORMED)
        return parseWuhanInfo(reply.data)
    }
}

/**
 * 武汉通应用内的卡信息文件（至少 28 字节）：启用日、有效期在第 20、24 字节。
 * 这两个位置只有一个来源，另一种读法里日期在别处：两个都解析得出、启用日又不晚于有效期才用，否则都不用，记一条缺口。
 */
internal fun parseWuhanInfo(info: ByteArray): WalletInfo {
    val from = info.dateAt(20)
    val until = info.dateAt(24)
    if (from == null || until == null || from.isAfter(until)) return WalletInfo.missing(TransitGap.Cause.MALFORMED)
    return WalletInfo(cardNumber = null, validFrom = from, validUntil = until)
}

/** 武汉通卡信息至少要到有效期为止。 */
private const val WUHAN_INFO_MIN_SIZE = 28

/**
 * 岭南通 / 羊城通（CPU 版）。卡信息在 PAY.APPY 应用里，余额和记录在 PAY.TICL 应用里：
 * 先选 PAY.APPY 认卡、读卡信息，再选 PAY.TICL 读余额和记录。记录里没有年份。
 */
internal object LingnanWallet : WalletVariant {
    override val scheme = TransitScheme.LINGNAN
    override val techs = setOf(TransitTech.ISO_DEP_A, TransitTech.ISO_DEP_B)

    // 没有资料说这种卡支持透支查询，余额是 0 就显示 0
    override val queriesOverdraft = false
    override val recordFiles = listOf(0x18)

    override fun open(apdu: ApduTransport): WalletOpen = selectByName(apdu, "00A40400085041592E4150505900")

    /**
     * 卡信息必须在选 PAY.TICL 之前读：读命令只作用在当前应用上。卡信息没读成照样往下走。
     * 选 PAY.TICL 的应答里也有一段数据，但那不是卡信息，不用。
     */
    override fun enterWallet(apdu: ApduTransport, selected: WalletOpen.Opened): WalletOpen.Opened {
        // 整个文件读出来（Le 为 0）：文件有 70 或 88 字节，写死 30 字节会截掉有效期
        val reply = apdu.send("00B0950000".hexToByteArray())
        val info = when {
            !reply.ok -> WalletInfo.missing(TransitGap.Cause.REFUSED, reply.sw)
            reply.data.size < LINGNAN_INFO_MIN_SIZE -> WalletInfo.missing(TransitGap.Cause.MALFORMED)
            else -> parseLingnanInfo(reply.data)
        }
        val wallet = try {
            apdu.send("00A40400085041592E5449434C00".hexToByteArray())
        } catch (_: ApduLostException) {
            // 卡信息已经读到了：留着显示，余额和记录记成卡移开了
            return WalletOpen.Opened(info, TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST))
        }
        // 钱包应用没选中就不发读命令：当前应用多半还是 PAY.APPY，读到的不是钱包
        if (!wallet.ok) return WalletOpen.Opened(info, TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, wallet.sw))
        return WalletOpen.Opened(info)
    }

    // 卡信息在 enterWallet 里总会读（或记下没读成的原因），这里不会再发命令
    override fun readInfo(apdu: ApduTransport, opened: WalletOpen.Opened): WalletInfo =
        opened.info ?: WalletInfo.missing(TransitGap.Cause.MALFORMED)

    override fun parseRecord(record: ByteArray): TransitTransaction = parseLingnanRecord(record)

    override fun recordNotices(transactions: List<TransitTransaction>): List<TransitNotice> =
        if (transactions.any { it.yearless != null }) listOf(TransitNotice.LINGNAN_NO_YEAR) else emptyList()
}

/**
 * 岭南通 PAY.APPY 下的卡信息文件（至少 31 字节）：卡号在第 11 到 15 字节（BCD，10 位数字），有效期在第 27 字节。
 * 启用日、发卡机构不读：前者只有一个来源，后者宽度说法不一。
 */
internal fun parseLingnanInfo(info: ByteArray): WalletInfo {
    val digits = info.toHexString(11, 16)
    // 出现 A–F 不是 BCD；全 0 是没写过（或读错了地方），都不当卡号
    val number = digits.takeIf { text -> text.all { it in '0'..'9' } && text.any { it != '0' } }
    return WalletInfo(
        cardNumber = number,
        validFrom = null,
        validUntil = info.dateAt(27),
        gap = if (number == null) TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED) else null,
    )
}

/** 岭南通卡信息至少要到有效期为止（文件本身是 70 或 88 字节）。 */
private const val LINGNAN_INFO_MIN_SIZE = 31

/**
 * 岭南通的 23 字节记录。这种卡的记录布局有两种说法，只取两种说法重合的部分：
 * 金额在第 6 到 8 字节（分），类型、终端号同通用布局，第 18 到 21 字节是 BCD 的月、日、时、分。
 * 记录里没有年份：第 16、17 字节有时像年份，其实不是，不用。
 */
internal fun parseLingnanRecord(record: ByteArray): TransitTransaction {
    val amount = ((record[6].toLong() and 0xFF) shl 16) or ((record[7].toLong() and 0xFF) shl 8) or (record[8].toLong() and 0xFF)
    return TransitTransaction(
        time = null,
        amountMinor = amount,
        kind = recordKind(record),
        terminal = recordTerminal(record),
        yearless = yearlessTimeAt(record, 18),
    )
}

/** 4 字节 BCD 的 MMDDhhmm；有一项不合法就是 null。 */
private fun yearlessTimeAt(bytes: ByteArray, offset: Int): TransitYearlessTime? {
    val month = bytes.bcdAt(offset)
    val day = bytes.bcdAt(offset + 1)
    val hour = bytes.bcdAt(offset + 2)
    val minute = bytes.bcdAt(offset + 3)
    if (month !in 1..12 || hour !in 0..23 || minute !in 0..59) return null
    // 年份不知道，2 月按闰年的 29 天算
    if (day !in 1..Month.of(month).maxLength()) return null
    return TransitYearlessTime(month, day, hour, minute)
}

/** 按名选应用：9000 有，6A82 没有，别的状态字是有但选不中。 */
internal fun selectByName(apdu: ApduTransport, command: String): WalletOpen {
    val reply = apdu.send(command.hexToByteArray())
    return when (reply.sw) {
        0x9000 -> WalletOpen.Opened()
        0x6A82 -> WalletOpen.Absent
        else -> WalletOpen.Refused(reply.sw)
    }
}

/**
 * 通用的 23 字节记录：交易序号 2、预留 3、金额 4（分，无符号）、类型 1、终端号 6、时间 7（BCD）。
 * 类型码只认来源一致的几个，其余一律是「其他」。
 */
internal fun parseStandardRecord(record: ByteArray): TransitTransaction = TransitTransaction(
    time = record.dateTimeAt(16),
    amountMinor = record.uint32At(5),
    kind = recordKind(record),
    terminal = recordTerminal(record),
)

/** 记录第 9 字节的类型码。 */
private fun recordKind(record: ByteArray): TransitTransaction.Kind = when (record[9].toInt()) {
    0x01, 0x02 -> TransitTransaction.Kind.RECHARGE
    0x05, 0x06, 0x09 -> TransitTransaction.Kind.PURCHASE
    else -> TransitTransaction.Kind.OTHER
}

/** 记录第 10 到 15 字节的终端号，十六进制大写原样；全 0、全 F 是没有。 */
private fun recordTerminal(record: ByteArray): String? =
    record.toHexString(10, 16).uppercase().takeUnless { it == "000000000000" || it == "FFFFFFFFFFFF" }
