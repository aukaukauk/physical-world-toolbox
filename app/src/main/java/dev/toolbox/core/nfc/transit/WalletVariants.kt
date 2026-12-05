package dev.toolbox.core.nfc.transit

import dev.toolbox.core.nfc.apdu.ApduLostException
import dev.toolbox.core.nfc.apdu.send
import java.time.LocalDate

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

    /** 选中钱包应用。 */
    fun open(apdu: ApduTransport): WalletOpen

    /** 钱包已是当前应用、余额已经读过之后读卡信息；[open] 已经带出来的直接返回。没读成时放进 [WalletInfo.gap]。 */
    fun readInfo(apdu: ApduTransport, opened: WalletOpen.Opened): WalletInfo

    /** 23 字节的一条记录 → 一笔交易。 */
    fun parseRecord(record: ByteArray): TransitTransaction = parseStandardRecord(record)
}

internal sealed interface WalletOpen {
    /** 卡上没有这个应用（6A82）。 */
    data object Absent : WalletOpen

    /** 有但选不中：卡回了别的状态字。 */
    data class Refused(val sw: Int) : WalletOpen

    /**
     * 选中了。[info] 是选应用时顺带读到的卡信息（多数卡没有）。
     * [wallet] 为 false：卡信息读到了，钱包应用没选中，[sw] 是那次选应用的状态字。
     */
    class Opened(val info: WalletInfo?, val wallet: Boolean = true, val sw: Int = 0x9000) : WalletOpen
}

/** 卡信息文件里取出的东西。没读成或格式不对时 [gap] 说明原因，取不出的字段为 null。 */
internal class WalletInfo(
    val cardNumber: String?,
    val validFrom: LocalDate?,
    val validUntil: LocalDate?,
    val gap: TransitGap? = null,
) {
    /** 有没有任何一项能显示的东西。 */
    val readable: Boolean get() = cardNumber != null || validFrom != null || validUntil != null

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

/** 按名选应用：9000 有，6A82 没有，别的状态字是有但选不中。 */
internal fun selectByName(apdu: ApduTransport, command: String): WalletOpen {
    val reply = apdu.send(command.hexToByteArray())
    return when (reply.sw) {
        0x9000 -> WalletOpen.Opened(info = null)
        0x6A82 -> WalletOpen.Absent
        else -> WalletOpen.Refused(reply.sw)
    }
}

/**
 * 通用的 23 字节记录：交易序号 2、预留 3、金额 4（分，无符号）、类型 1、终端号 6、时间 7（BCD）。
 * 类型码只认来源一致的几个，其余一律是「其他」。
 */
internal fun parseStandardRecord(record: ByteArray): TransitTransaction {
    val kind = when (record[9].toInt()) {
        0x01, 0x02 -> TransitTransaction.Kind.RECHARGE
        0x05, 0x06, 0x09 -> TransitTransaction.Kind.PURCHASE
        else -> TransitTransaction.Kind.OTHER
    }
    val terminal = record.toHexString(10, 16).uppercase()
    return TransitTransaction(
        time = record.dateTimeAt(16),
        amountMinor = record.uint32At(5),
        kind = kind,
        terminal = terminal.takeUnless { it == "000000000000" || it == "FFFFFFFFFFFF" },
    )
}
