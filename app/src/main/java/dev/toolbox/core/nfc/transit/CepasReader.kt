package dev.toolbox.core.nfc.transit

import dev.toolbox.core.nfc.apdu.ApduLostException
import dev.toolbox.core.nfc.apdu.ApduReply
import dev.toolbox.core.nfc.apdu.send
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.absoluteValue

/** 新加坡 CEPAS 卡都是 B 型，A 型卡上不试。 */
internal val CEPAS_TECHS = setOf(TransitTech.ISO_DEP_B)

/**
 * 新加坡 CEPAS 卡（EZ-Link 旧式卡、NETS FlashPay）的只读查询：钱包（余额、卡号、到期日、最近一笔）和交易记录。
 * 阻塞调用，调用方负责通道的连接和关闭。只发不认证的读命令：带终端随机数的认证读要安全模块，不发。
 *
 * 这种卡不认按名选应用：按文件号选 4000，再读 3 号钱包，两步都过才算认出。钱包在认卡时就读到了，认出以后只读记录。
 * 认出以后读到多少给多少：记录没读成只记一条缺口，钱包里的东西照样显示。
 */
internal object CepasReader {
    /**
     * 认卡并读完。认出之前（选 4000、读钱包）通信断了抛 [ApduLostException]（分不清是卡不理这条命令还是卡拿开了，
     * 留给调用方判断）；认出以后的异常都变成结果里的缺口。两步有一步没过是 [WalletRead.Absent]，不会是
     * [WalletRead.Refused]：卡回的错误说明不了「有这种卡、只是选不中」。
     * [onOpened] 在认出以后、读记录之前调一次，[outOfTime] 在开始读每一批记录之前看一次。
     */
    fun read(apdu: ApduTransport, outOfTime: () -> Boolean = { false }, onOpened: () -> Unit = {}): WalletRead {
        if (!selectPurseFile(apdu)) return WalletRead.Absent
        val purse = readPurse(apdu) ?: return WalletRead.Absent
        onOpened()
        return WalletRead.Recognized(readRecognized(apdu, parseCepasPurse(purse), outOfTime))
    }

    /**
     * 按文件号选 4000。有的卡只认带长度字节的写法，有的只认不带的：先发带的，卡回 6700（长度不对）再发不带的。
     * 不带的那条末尾是数据，卡要是再回 6Cxx 会被改坏；它只在卡刚说过「长度不对」以后才发，不计这种情况。
     */
    private fun selectPurseFile(apdu: ApduTransport): Boolean {
        val reply = apdu.send(SELECT_PURSE_FILE.hexToByteArray())
        if (reply.sw == SW_WRONG_LENGTH) return apdu.send(SELECT_PURSE_FILE_SHORT.hexToByteArray()).ok
        return reply.ok
    }

    /** 读 3 号钱包：卡回 6700 时改发多一个字节的写法（有的卡只认它）。不够长的应答说明不是这种卡。 */
    private fun readPurse(apdu: ApduTransport): ByteArray? {
        var reply = apdu.send(READ_PURSE.hexToByteArray())
        if (reply.sw == SW_WRONG_LENGTH) reply = apdu.send(READ_PURSE_LONG.hexToByteArray())
        return reply.data.takeIf { reply.ok && it.size >= CEPAS_PURSE_MIN_SIZE }
    }

    private fun readRecognized(apdu: ApduTransport, purse: CepasPurse, outOfTime: () -> Boolean): TransitResult {
        val history = readHistory(apdu, purse.recordCount, outOfTime)
        // 记录命令一条都没给出来：用钱包里自带的「最近一笔」顶上。读到了就不用它：它是不是记录里的哪一条查不到，两边都放可能重复
        val transactions = if (history.records.isEmpty() && history.gap != null) listOfNotNull(purse.latest) else history.records
        // 钱包里一项能显示的都没有、记录又一条没到手就断了：按卡被拿开处理
        if (!purse.readable && transactions.isEmpty() && history.gap?.cause == TransitGap.Cause.LOST) {
            return TransitResult.Lost(purse.scheme)
        }
        return TransitResult.Success(
            listOf(
                TransitCard(
                    scheme = purse.scheme,
                    cardNumber = purse.cardNumber,
                    balanceMinor = purse.balanceMinor,
                    validFrom = null,
                    validUntil = purse.validUntil,
                    transactions = transactions,
                    gaps = purse.gaps + listOfNotNull(history.gap),
                    notices = listOf(TransitNotice.CEPAS_ACCOUNT_BASED),
                ),
            ),
        )
    }

    private class History(val records: List<TransitTransaction>, val gap: TransitGap?)

    /**
     * 交易记录：卡一次给若干条（实卡上约 15 条），第一批没取完钱包里记的条数时，从第一批之后再取一次。
     * 记录在卡里怎么排查不到，读完按时间从新到旧排，没有时间的排最后，最多留 [MAX_TRANSACTIONS] 条。
     * 出错时已经读到的留着，记一条缺口。
     */
    private fun readHistory(apdu: ApduTransport, recordCount: Int, outOfTime: () -> Boolean): History {
        if (outOfTime()) return History(emptyList(), TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME))
        val first = try {
            readBatch(apdu, 0)
        } catch (_: ApduLostException) {
            return History(emptyList(), TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST))
        }
        if (!first.ok) return History(emptyList(), TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, first.sw))
        val firstBatch = first.data.size / CEPAS_RECORD_SIZE
        val read = cepasRecords(first.data)
        if (first.data.size % CEPAS_RECORD_SIZE != 0) return finish(read, TransitGap.Cause.MALFORMED)
        if (firstBatch == 0 || firstBatch >= recordCount) return finish(read, null)

        if (outOfTime()) return finish(read, TransitGap.Cause.OUT_OF_TIME)
        val second = try {
            readBatch(apdu, firstBatch)
        } catch (_: ApduLostException) {
            return finish(read, TransitGap.Cause.LOST)
        }
        if (!second.ok) return finish(read, TransitGap.Cause.REFUSED, second.sw)
        val all = read + cepasRecords(second.data)
        return finish(all, TransitGap.Cause.MALFORMED.takeIf { second.data.size % CEPAS_RECORD_SIZE != 0 })
    }

    /**
     * 从第 [start] 条起读一批记录。先发带长度字节的写法，卡回 6700（长度不对）再去掉末尾的长度字节重发。
     * 第二批也从带长度字节的写法开始，不照搬第一批走通的那种：不带长度字节时末尾那个字节是起始号，卡要是回 6Cxx，
     * 重发时它会被换成卡给的长度，从别处读起。所以不带的那条只在卡对同一批刚回过 6700 以后发，和选 4000 一样不计这种情况。
     */
    private fun readBatch(apdu: ApduTransport, start: Int): ApduReply {
        val reply = apdu.send(historyCommand(start, withLe = true))
        if (reply.sw != SW_WRONG_LENGTH) return reply
        return apdu.send(historyCommand(start, withLe = false))
    }

    /** 排好、截好；[cause] 不为 null 时记一条缺口，出错前读到的条数是 [records] 的条数。 */
    private fun finish(records: List<TransitTransaction>, cause: TransitGap.Cause?, sw: Int? = null): History {
        val sorted = records
            .sortedWith(compareBy<TransitTransaction, LocalDateTime?>(nullsLast(reverseOrder())) { it.time })
            .take(MAX_TRANSACTIONS)
        return History(sorted, cause?.let { TransitGap(TransitPart.TRANSACTIONS, it, sw, read = records.size) })
    }
}

/** 钱包应答至少要有这么长才算认出（不含发卡方自己的数据）；实卡上是 95 字节。 */
internal const val CEPAS_PURSE_MIN_SIZE = 63

/** 一条记录的长度。 */
internal const val CEPAS_RECORD_SIZE = 16

/** 余额的合理范围（新加坡分）：−100 到 1000 新元，宽松值，只用来挡偏移读错时那种离谱的数。 */
internal val CEPAS_BALANCE_RANGE = -10_000L..100_000L

private const val SELECT_PURSE_FILE = "00A4000002400000"
private const val SELECT_PURSE_FILE_SHORT = "00A40000024000"
private const val READ_PURSE = "9032030000"
private const val READ_PURSE_LONG = "903203000000"
private const val SW_WRONG_LENGTH = 0x6700

/** 读记录：P1 是钱包号 3，数据是起始记录号；[withLe] 为 false 时去掉末尾的长度字节。 */
private fun historyCommand(start: Int, withLe: Boolean): ByteArray {
    val command = byteArrayOf(0x90.toByte(), 0x32, 0x03, 0x00, 0x01, start.toByte())
    return if (withLe) command + byteArrayOf(0x00) else command
}

/** 日期是从这一天起的天数。 */
private val CEPAS_EPOCH_DATE: LocalDate = LocalDate.of(1995, 1, 1)

/**
 * 记录的时间是从这一刻起的秒数。这一刻是新加坡当地时间，卡里存的就是当地的墙上时间：直接加秒数，不经过任何时区换算，
 * 也就用不着换算成 Unix 时间的纪元常数。
 */
private val CEPAS_EPOCH: LocalDateTime = CEPAS_EPOCH_DATE.atStartOfDay()

/** 卡号的开头（发卡方）。别的开头（包括归属有两种说法的）不分是哪一家。 */
private const val EZ_LINK_PREFIX = "100"
private const val NETS_FLASHPAY_PREFIX = "111"

/**
 * 解析好的钱包。
 *
 * @property recordCount 卡里记的交易记录条数，只用来决定要不要取第二批。
 * @property latest 钱包里自带的「最近一笔」；记录命令读不到时才用，空槽为 null。
 * @property gaps 余额不合常理、卡号不是 16 位数字时各一条。
 */
internal class CepasPurse(
    val scheme: TransitScheme,
    val cardNumber: String?,
    val balanceMinor: Long?,
    val validUntil: LocalDate?,
    val recordCount: Int,
    val latest: TransitTransaction?,
    val gaps: List<TransitGap>,
) {
    /** 卡号、余额、到期日里有没有一项能显示。 */
    val readable: Boolean get() = cardNumber != null || balanceMinor != null || validUntil != null
}

/**
 * 3 号钱包（至少 [CEPAS_PURSE_MIN_SIZE] 字节）：余额在第 2 字节起 3 字节，卡号在第 8 到 15 字节，到期日在第 24、25 字节，
 * 记录条数在第 40 字节，最近一笔在第 46 到 61 字节。
 *
 * 余额是高字节在前的 24 位补码，单位新加坡分，可以是负数；超出 [CEPAS_BALANCE_RANGE] 不显示。卡号按十六进制逐位写成
 * 16 位，全是数字才当卡号（出现 A–F 说明这里装的不是卡号，全 0 是没写过）。到期日是从 1995-01-01 起的天数，0 是没有。
 * 第 26 字节起也有一个日期（钱包的创建日），它和到期日的间隔对不上公开的有效年限，不当启用日用。
 * 卡种按卡号开头分：100 是 EZ-Link，111 是 NETS FlashPay，其余（包括卡号没读出来）只说是新加坡的 CEPAS 卡。
 */
internal fun parseCepasPurse(purse: ByteArray): CepasPurse {
    require(purse.size >= CEPAS_PURSE_MIN_SIZE)
    val balance = purse.int24At(2).takeIf { it in CEPAS_BALANCE_RANGE }
    val number = purse.toHexString(8, 16)
    val cardNumber = number.takeIf { digits -> digits.all { it in '0'..'9' } && digits.any { it != '0' } }
    val days = purse.uint16At(24)
    return CepasPurse(
        scheme = when {
            cardNumber == null -> TransitScheme.CEPAS_OTHER
            cardNumber.startsWith(EZ_LINK_PREFIX) -> TransitScheme.EZ_LINK
            cardNumber.startsWith(NETS_FLASHPAY_PREFIX) -> TransitScheme.NETS_FLASHPAY
            else -> TransitScheme.CEPAS_OTHER
        },
        cardNumber = cardNumber,
        balanceMinor = balance,
        validUntil = if (days == 0) null else CEPAS_EPOCH_DATE.plusDays(days.toLong()),
        recordCount = purse[40].toInt() and 0xFF,
        latest = purse.copyOfRange(46, 46 + CEPAS_RECORD_SIZE).takeUnless(::isBlankCepasRecord)?.let(::parseCepasRecord),
        gaps = listOfNotNull(
            TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE).takeIf { balance == null },
            TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED).takeIf { cardNumber == null },
        ),
    )
}

/** 首尾相接的 16 字节记录逐条解析；末尾不满一条的丢掉，空槽跳过。 */
internal fun cepasRecords(data: ByteArray): List<TransitTransaction> =
    (0 until data.size / CEPAS_RECORD_SIZE)
        .map { data.copyOfRange(it * CEPAS_RECORD_SIZE, (it + 1) * CEPAS_RECORD_SIZE) }
        .filterNot(::isBlankCepasRecord)
        .map(::parseCepasRecord)

/** 空槽：16 字节全 00 或全 FF。 */
internal fun isBlankCepasRecord(record: ByteArray): Boolean =
    record.all { it == 0.toByte() } || record.all { it == 0xFF.toByte() }

/**
 * 16 字节的一条记录 → 一笔交易。金额在第 1 到 3 字节，高字节在前的 24 位补码，扣款是负数、充值是正数；
 * 方向只看金额的正负，金额是 0 时才看第 0 字节的类型码（类型码的对照只有一个来源）。时间在第 4 到 7 字节，
 * 从 1995-01-01 0 点（新加坡时间）起的秒数，0 是没有。第 8 到 15 字节是一段 8 个字符的文字（站码、线路号之类），
 * 全是可打印的 ASCII 才原样给出，不解释它的含义。
 */
internal fun parseCepasRecord(record: ByteArray): TransitTransaction {
    require(record.size == CEPAS_RECORD_SIZE)
    val amount = record.int24At(1)
    val seconds = record.uint32At(4)
    return TransitTransaction(
        time = if (seconds == 0L) null else CEPAS_EPOCH.plusSeconds(seconds),
        amountMinor = amount.absoluteValue,
        kind = when {
            amount < 0 -> TransitTransaction.Kind.PURCHASE
            amount > 0 -> TransitTransaction.Kind.RECHARGE
            else -> when (record[0].toInt() and 0xFF) {
                0x75, 0x03 -> TransitTransaction.Kind.RECHARGE
                0x30, 0x31, 0x01, 0x04 -> TransitTransaction.Kind.PURCHASE
                else -> TransitTransaction.Kind.OTHER
            }
        },
        terminal = null,
        note = cepasNote(record.copyOfRange(8, CEPAS_RECORD_SIZE)),
    )
}

/** 记录里那 8 个字节：全是可打印的 ASCII 时去掉首尾空格，剩下的不是空的才给出。 */
private fun cepasNote(bytes: ByteArray): String? {
    if (bytes.any { it < 0x20 || it > 0x7E }) return null
    return String(bytes, Charsets.US_ASCII).trim().ifEmpty { null }
}

/** 高字节在前的 24 位补码。 */
private fun ByteArray.int24At(offset: Int): Long {
    val raw = ((this[offset].toLong() and 0xFF) shl 16) or ((this[offset + 1].toLong() and 0xFF) shl 8) or (this[offset + 2].toLong() and 0xFF)
    return if (raw >= 0x80_0000L) raw - 0x100_0000L else raw
}

/** 高字节在前的 16 位无符号数。 */
private fun ByteArray.uint16At(offset: Int): Int = ((this[offset].toInt() and 0xFF) shl 8) or (this[offset + 1].toInt() and 0xFF)
