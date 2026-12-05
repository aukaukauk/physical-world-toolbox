package dev.toolbox.core.nfc.transit

import dev.toolbox.core.nfc.apdu.ApduLostException
import dev.toolbox.core.nfc.apdu.findDeep
import dev.toolbox.core.nfc.apdu.send

/**
 * 按韩国 KS X 6924 标准读的一种卡：按应用号选中，选应用的应答里带着钱包信息。
 *
 * @property select 按应用号选应用的命令，末尾带 Le。
 * @property sharedWithSnapper 新西兰的 Snapper 卡也用这个应用号，金额单位却是新西兰分。只能靠钱包信息里的发卡方代码
 *   分开：钱包信息取不出来时分不清，不读余额；发卡方是 Snapper 用的那个代码时当作没有这个应用（韩国一家老发卡方
 *   也用这个代码，一并不认），不显示一个单位可能错的数。
 */
internal enum class Ksx6924Card(val scheme: TransitScheme, val select: String, val sharedWithSnapper: Boolean) {
    TMONEY(TransitScheme.TMONEY, "00A4040007D410000003000100", sharedWithSnapper = true),
    CASHBEE(TransitScheme.CASHBEE, "00A4040007D410000014000100", sharedWithSnapper = false),
}

/** 韩国卡在 A 型、B 型标签上都试。 */
internal val KSX6924_TECHS = setOf(TransitTech.ISO_DEP_A, TransitTech.ISO_DEP_B)

/**
 * 韩国 T-money、Cashbee 的只读查询：选应用（卡号、有效期在应答的钱包信息里）、余额、最近的记录。
 * 阻塞调用，调用方负责通道的连接和关闭。只发读命令，不发认证命令，也不发读余额、记录用不着的私有命令。
 *
 * 认出卡以后读到多少给多少：余额读到了，记录没读成只记一条缺口；余额没读成时不再读记录，
 * 钱包信息里也没有能显示的东西就整体失败（通信断了是 [TransitResult.Lost]）。
 */
internal object Ksx6924Reader {
    /**
     * 选中 [card] 的应用并读完。选应用那一步通信断了时抛 [ApduLostException]（分不清是卡不理这条命令还是卡拿开了，
     * 留给调用方判断）；选中以后的一切异常都变成结果里的缺口。[onOpened] 在发第一条读命令之前调一次，
     * [outOfTime] 在开始读记录之前看一次。
     */
    fun read(
        apdu: ApduTransport,
        card: Ksx6924Card,
        outOfTime: () -> Boolean = { false },
        onOpened: () -> Unit = {},
    ): WalletRead {
        val selected = apdu.send(card.select.hexToByteArray())
        if (selected.sw == SW_NOT_FOUND) return WalletRead.Absent
        if (!selected.ok) return WalletRead.Refused(selected.sw)
        // 钱包信息在 FCI 模板里的 B0 标签下；不够长的当作取不出来
        val purse = findDeep(selected.data, TAG_PURSE_INFO)?.takeIf { it.size >= KSX6924_PURSE_MIN_SIZE }
        if (card.sharedWithSnapper) {
            if (purse == null) {
                return WalletRead.Recognized(
                    TransitResult.Failed(card.scheme, TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.MALFORMED)),
                )
            }
            if (purse[PURSE_ISSUER] == SNAPPER_ISSUER) return WalletRead.Absent
        }
        onOpened()
        return WalletRead.Recognized(readSelected(apdu, card.scheme, purse, outOfTime))
    }

    private fun readSelected(apdu: ApduTransport, scheme: TransitScheme, purse: ByteArray?, outOfTime: () -> Boolean): TransitResult {
        // 钱包信息取不出来（只有不和 Snapper 共用应用号的卡会走到这里）：卡号、有效期没有，余额和记录照常读
        val info = purse?.let(::parseKsx6924Purse) ?: WalletInfo.missing(TransitGap.Cause.MALFORMED)
        val balance = try {
            readBalance(apdu)
        } catch (_: ApduLostException) {
            Balance(null, TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST))
        }
        // 值不合常理时照常往下读：记录不受余额字段的影响
        if (balance.minor == null && balance.gap?.cause != TransitGap.Cause.IMPLAUSIBLE) {
            return withoutBalance(scheme, info, checkNotNull(balance.gap))
        }

        val records = readRecords(apdu, outOfTime)
        // 余额不合常理、钱包信息里没有能显示的、一条记录没读到就断了：一项能显示的都没有，按卡被拿开处理
        if (balance.minor == null && !info.readable && records.transactions.isEmpty() && records.gap?.cause == TransitGap.Cause.LOST) {
            return TransitResult.Lost(scheme)
        }
        return TransitResult.Success(
            listOf(
                TransitCard(
                    scheme = scheme,
                    cardNumber = info.cardNumber,
                    balanceMinor = balance.minor,
                    validFrom = info.validFrom,
                    validUntil = info.validUntil,
                    transactions = records.transactions,
                    gaps = listOfNotNull(balance.gap, info.gap, records.gap),
                    notices = info.notices,
                ),
            ),
        )
    }

    /** 余额没读成：钱包信息里有能显示的就照样显示，否则整体失败。记录不再读。 */
    private fun withoutBalance(scheme: TransitScheme, info: WalletInfo, balanceGap: TransitGap): TransitResult {
        if (!info.readable) {
            return if (balanceGap.cause == TransitGap.Cause.LOST) TransitResult.Lost(scheme) else TransitResult.Failed(scheme, balanceGap)
        }
        val transactionsGap = TransitGap(TransitPart.TRANSACTIONS, balanceGap.cause, balanceGap.sw, skipped = true)
        return TransitResult.Success(
            listOf(
                TransitCard(
                    scheme = scheme,
                    cardNumber = info.cardNumber,
                    balanceMinor = null,
                    validFrom = info.validFrom,
                    validUntil = info.validUntil,
                    transactions = emptyList(),
                    gaps = listOfNotNull(info.gap, balanceGap, transactionsGap),
                    notices = info.notices,
                ),
            ),
        )
    }

    private class Balance(val minor: Long?, val gap: TransitGap?)

    /** 余额：4 字节，高字节在前的无符号数，单位韩元。 */
    private fun readBalance(apdu: ApduTransport): Balance {
        val reply = apdu.send(GET_BALANCE.hexToByteArray())
        if (!reply.ok) return Balance(null, TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, reply.sw))
        if (reply.data.size != 4) return Balance(null, TransitGap(TransitPart.BALANCE, TransitGap.Cause.MALFORMED))
        val won = reply.data.uint32At(0)
        if (won !in KSX6924_BALANCE_RANGE) return Balance(null, TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE))
        return Balance(won, null)
    }

    private class Records(val transactions: List<TransitTransaction>, val gap: TransitGap?)

    /**
     * 钱包记录文件（SFI 4），最多 [KSX6924_RECORDS] 条，保持卡里的顺序（哪一条最新没有可靠资料）。
     * 中途出错记一条缺口，已经读到的留着；空槽跳过，接着读下一条。
     */
    private fun readRecords(apdu: ApduTransport, outOfTime: () -> Boolean): Records {
        if (outOfTime()) return Records(emptyList(), TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME))
        val read = mutableListOf<TransitTransaction>()
        for (recordNumber in 1..KSX6924_RECORDS) {
            val command = byteArrayOf(0, 0xB2.toByte(), recordNumber.toByte(), PURSE_RECORDS_P2, 0)
            val reply = try {
                apdu.send(command)
            } catch (_: ApduLostException) {
                return Records(read, TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, read = read.size))
            }
            if (reply.sw == SW_NO_RECORD) break
            if (!reply.ok) {
                return Records(read, TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, reply.sw, read.size))
            }
            val record = reply.data
            if (record.size != KSX6924_RECORD_SIZE) {
                return Records(read, TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.MALFORMED, read = read.size))
            }
            if (record.all { it == 0.toByte() } || record.all { it == 0xFF.toByte() }) break
            if (isEmptyKsx6924Record(record)) continue
            read += parseKsx6924Record(record)
        }
        return Records(read, null)
    }
}

/** 钱包信息至少要有这么长：用到第 25 字节为止（完整的是 47 字节）。 */
internal const val KSX6924_PURSE_MIN_SIZE = 26

/** 一条记录的长度。 */
internal const val KSX6924_RECORD_SIZE = 46

/** 记录文件最多读这么多条。 */
internal const val KSX6924_RECORDS = 10

/** 余额的合理范围（韩元）：卡内上限 50 万韩元的十倍，宽松值，只用来挡偏移读错时那种离谱的数。 */
internal val KSX6924_BALANCE_RANGE = 0L..5_000_000L

private const val GET_BALANCE = "904C000004"
private const val TAG_PURSE_INFO = 0xB0
private const val PURSE_ISSUER = 3
private const val SNAPPER_ISSUER: Byte = 0x02

/** 记录文件是 SFI 4：P2 = 4 × 8 + 4，表示 P1 是记录号。 */
private const val PURSE_RECORDS_P2: Byte = 0x24
private const val SW_NOT_FOUND = 0x6A82
private const val SW_NO_RECORD = 0x6A83

/** 记录里时间的位置：7 字节 BCD 的 YYYYMMDDhhmmss。 */
private const val RECORD_TIME = 26

/**
 * 钱包信息（至少 [KSX6924_PURSE_MIN_SIZE] 字节）：卡类型在第 0 字节，卡号在第 4 到 11 字节，启用日、有效期在第 17、21 字节。
 *
 * 卡号按十六进制逐位写成 16 位，全是数字才当卡号（出现 A–F 说明这里装的不是卡号，全 0 是没写过）；
 * 日期 4 字节全 FF 表示没有这个日期，解析不出的日期一律不显示。卡类型只分是不是普通储值卡，不说具体是哪种。
 */
internal fun parseKsx6924Purse(purse: ByteArray): WalletInfo {
    require(purse.size >= KSX6924_PURSE_MIN_SIZE)
    val number = purse.toHexString(4, 12)
    val valid = number.all { it in '0'..'9' } && number.any { it != '0' }
    return WalletInfo(
        cardNumber = number.takeIf { valid },
        validFrom = purse.dateAt(17),
        validUntil = purse.dateAt(21),
        gap = if (valid) null else TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED),
        notices = if (purse[0] != PREPAID) listOf(TransitNotice.KSX_NOT_PREPAID) else emptyList(),
    )
}

private const val PREPAID: Byte = 0x00

/**
 * 46 字节的一条记录 → 一笔交易。类型在第 0 字节（01 消费、02 充值），交易后余额在第 2 到 5 字节，
 * 金额在第 10 到 13 字节（存的是正数，方向看类型），都是高字节在前的无符号数；时间在第 26 字节起，
 * 组不成合法的日期时间就没有。终端编号那几个字节含义没有定论，不用。
 */
internal fun parseKsx6924Record(record: ByteArray): TransitTransaction {
    require(record.size == KSX6924_RECORD_SIZE)
    return TransitTransaction(
        time = record.dateTimeAt(RECORD_TIME),
        amountMinor = record.uint32At(10),
        kind = when (record[0].toInt()) {
            1 -> TransitTransaction.Kind.PURCHASE
            2 -> TransitTransaction.Kind.RECHARGE
            else -> TransitTransaction.Kind.OTHER
        },
        terminal = null,
        balanceAfterMinor = record.uint32At(2),
    )
}

/** 空槽：金额是 0，时间 7 字节全 FF。 */
internal fun isEmptyKsx6924Record(record: ByteArray): Boolean =
    record.uint32At(10) == 0L && (RECORD_TIME until RECORD_TIME + 7).all { record[it] == 0xFF.toByte() }
