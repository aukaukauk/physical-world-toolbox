package dev.toolbox.core.nfc.transit

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 旧金山湾区 Clipper（DESFire 应用 90 11 F2）的只读查询：余额、卡号、有效期、行程和充值记录。
 * 按公开资料这几个文件不用认证就能读；哪个文件要认证，卡回 9D 或 AE，如实记成被拒绝。先读小的、要紧的，
 * 每个文件独立，一个读不成记下缺口接着读下一个。
 *
 * 已经升级到新一代系统的卡，余额记在运营方的服务器上，卡里的数可能停在升级之前；从卡上分不出升没升级，
 * 所以每张卡都带 [TransitNotice.CLIPPER_MAY_BE_STALE]。
 */
internal object ClipperReader : DesfireCardReader {
    override val scheme = TransitScheme.CLIPPER

    override val application = byteArrayOf(0x90.toByte(), 0x11, 0xF2.toByte())

    override fun read(desfire: DesfireTransport, outOfTime: () -> Boolean): TransitResult = ClipperRead(desfire, outOfTime).run()
}

/** 余额（备份文件）。 */
private const val FILE_PURSE = 0x02

/** 卡号。 */
private const val FILE_CARD_NUMBER = 0x08

/** 卡片信息，有效期在里面。 */
private const val FILE_CARD_INFO = 0x01

/** 行程记录：标准文件，内容是一串 32 字节的定长记录。 */
private const val FILE_TRIPS = 0x0E

/** 充值记录：每条 32 字节；文件类型没有可靠资料，先取文件设置再决定用哪条读命令。 */
private const val FILE_TOP_UPS = 0x04

/** 余额文件至少要有这么长：余额在偏移 18 起 2 字节。 */
private const val PURSE_MIN_SIZE = 20

/** 卡号文件至少要有这么长：卡号在偏移 1 起 4 字节。 */
private const val CARD_NUMBER_MIN_SIZE = 5

/** 卡片信息文件至少要有这么长：有效期在偏移 8 起 2 字节。 */
private const val CARD_INFO_MIN_SIZE = 10

/** 行程、充值记录都是每条 32 字节。 */
internal const val CLIPPER_RECORD_SIZE = 32

/** 余额的下限（美分）：−100 美元，宽松值，只用来挡位置读错时那种离谱的数；上限由 16 位有符号数本身限住。 */
internal const val CLIPPER_BALANCE_MIN = -10_000L

/** 时间戳是从 1900-01-01 00:00:00 UTC 起的秒数；减去这个数就是 Unix 时间。 */
private const val SECONDS_1900_TO_1970 = 2_208_988_800L

/** 卡里的时间按旧金山当地时间显示。 */
private val CLIPPER_ZONE: ZoneId = ZoneId.of("America/Los_Angeles")

/** 有效期是从这一天起的天数。 */
private val CLIPPER_EPOCH: LocalDate = LocalDate.of(1900, 1, 1)

/** 有效期的年份在这个范围里才用：这个字段的位置只有一个来源，偏移错了读出来的年份多半很离谱。 */
private val CLIPPER_VALIDITY_YEARS = 2000..2100

/** 站码是这个值时表示没有。 */
private const val NO_STATION = 0xFFFF

/**
 * 一次读取。只用一次。断开时已读的保留，断在哪一部分，那一部分和后面没来得及读的各记一条 [TransitGap.Cause.LOST]。
 */
private class ClipperRead(private val desfire: DesfireTransport, private val outOfTime: () -> Boolean) {
    private var balance: Long? = null
    private var balanceGap: TransitGap? = null
    private var balanceDone = false

    private var cardNumber: String? = null
    private var validUntil: LocalDate? = null
    private var cardGap: TransitGap? = null
    private var cardDone = false

    private var trips: List<ClipperRecord> = emptyList()
    private var topUps: List<ClipperRecord> = emptyList()

    /** 行程、充值两个文件合成一条缺口，取先出现的原因。 */
    private var historyGap: TransitGap? = null
    private var historyDone = false

    fun run(): TransitResult {
        val lost = try {
            readBalance()
            readCardInfo()
            readHistory()
            false
        } catch (_: CardLostException) {
            true
        }
        if (lost) {
            if (!balanceDone) balanceGap = TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST)
            if (!cardDone && cardGap == null) cardGap = TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.LOST)
            if (!historyDone && historyGap == null) historyGap = gap(TransitGap.Cause.LOST)
        }
        // 按卡里的原始时间戳排、截：当地时间在夏令时结束那天凌晨 1 点到 2 点会出现两遍，按它排会把先后弄反。
        // 时间戳是无符号数，0（没有时间）自然排在最后
        val transactions = (trips + topUps)
            .sortedByDescending { it.timestamp }
            .take(MAX_TRANSACTIONS)
            .map { it.transaction }
        if (balance == null && cardNumber == null && transactions.isEmpty()) {
            if (lost) return TransitResult.Lost(TransitScheme.CLIPPER)
            // 读到了一个不合常理的余额也要说出来；别的情况一项都没读到
            val unread = checkNotNull(balanceGap)
            if (unread.cause != TransitGap.Cause.IMPLAUSIBLE) return TransitResult.Failed(TransitScheme.CLIPPER, unread)
        }
        return TransitResult.Success(
            listOf(
                TransitCard(
                    scheme = TransitScheme.CLIPPER,
                    cardNumber = cardNumber,
                    balanceMinor = balance,
                    validFrom = null,
                    validUntil = validUntil,
                    transactions = transactions,
                    gaps = listOfNotNull(balanceGap, cardGap, historyGap),
                    notices = listOf(TransitNotice.CLIPPER_MAY_BE_STALE),
                ),
            ),
        )
    }

    private fun readBalance() {
        when (val file = readFile { desfire.readData(FILE_PURSE) }) {
            is FileRead.Refused -> balanceGap = TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, file.sw)
            is FileRead.Data -> if (file.bytes.size < PURSE_MIN_SIZE) {
                balanceGap = TransitGap(TransitPart.BALANCE, TransitGap.Cause.MALFORMED)
            } else {
                balance = clipperBalance(file.bytes)
                if (balance == null) balanceGap = TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE)
            }
        }
        balanceDone = true
    }

    /** 卡号和有效期。有效期只是可有可无的一行：读不到、太短、年份不合理都只是不显示，不记缺口。 */
    private fun readCardInfo() {
        when (val file = readFile { desfire.readData(FILE_CARD_NUMBER) }) {
            is FileRead.Refused -> cardGap = TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.REFUSED, file.sw)
            is FileRead.Data -> {
                cardNumber = file.bytes.takeIf { it.size >= CARD_NUMBER_MIN_SIZE }?.let(::clipperCardNumber)
                if (cardNumber == null) cardGap = TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED)
            }
        }
        val info = readFile { desfire.readData(FILE_CARD_INFO) }
        if (info is FileRead.Data && info.bytes.size >= CARD_INFO_MIN_SIZE) validUntil = clipperValidUntil(info.bytes)
        cardDone = true
    }

    /** 行程和充值。两个文件开始读之前各看一次预算；到点了不再发命令。 */
    private fun readHistory() {
        if (outOfTime()) {
            historyGap = gap(TransitGap.Cause.OUT_OF_TIME)
            historyDone = true
            return
        }
        when (val file = readFile { desfire.readData(FILE_TRIPS) }) {
            is FileRead.Refused -> historyGap = gap(TransitGap.Cause.REFUSED, file.sw)
            is FileRead.Data -> trips = clipperTrips(file.bytes)
        }
        if (outOfTime()) {
            if (historyGap == null) historyGap = gap(TransitGap.Cause.OUT_OF_TIME)
            historyDone = true
            return
        }
        when (val file = readTopUps()) {
            is FileRead.Refused -> if (historyGap == null) historyGap = gap(TransitGap.Cause.REFUSED, file.sw)
            is FileRead.Data -> topUps = clipperTopUps(file.bytes)
        }
        historyDone = true
    }

    /**
     * 充值文件：取得到设置就按文件类型选读命令；取不到（或者是别的类型）先读数据文件，不行再读记录文件。
     * 两条都不行时报后一条的状态。
     *
     * 记录文件一条记录都没有时，卡对读记录回的是错误，和被拒绝分不开；设置里说现在是 0 条，就当空文件，不再去读。
     */
    private fun readTopUps(): FileRead {
        val settings = try {
            desfire.fileSettings(FILE_TOP_UPS)
        } catch (_: NotDesfireException) {
            null
        }
        val empty = settings?.recordCount == 0
        return when (settings?.type) {
            DESFIRE_STANDARD_FILE, DESFIRE_BACKUP_FILE -> readFile { desfire.readData(FILE_TOP_UPS) }
            DESFIRE_LINEAR_RECORD_FILE, DESFIRE_CYCLIC_RECORD_FILE ->
                if (empty) FileRead.Data(ByteArray(0)) else readFile { desfire.readRecords(FILE_TOP_UPS) }
            else -> readFile { desfire.readData(FILE_TOP_UPS) }.takeIf { it is FileRead.Data }
                ?: readFile { desfire.readRecords(FILE_TOP_UPS) }
        }
    }

    /** 记录那一部分的缺口；[TransitGap.read] 是出错前已经读到的条数。 */
    private fun gap(cause: TransitGap.Cause, sw: Int? = null) =
        TransitGap(TransitPart.TRANSACTIONS, cause, sw, read = trips.size + topUps.size)
}

/** 一个文件读成什么样。通信断了不在这里，[CardLostException] 照常往外抛。 */
private sealed interface FileRead {
    class Data(val bytes: ByteArray) : FileRead

    /** 卡回了错误状态；[sw] 按 [TransitGap.sw] 的写法。 */
    class Refused(val sw: Int) : FileRead
}

/** 选中应用以后，卡回不是 91 xx 的状态字也当被拒绝，照实记下这两个字节。 */
private inline fun readFile(read: () -> DesfireReply): FileRead = try {
    val reply = read()
    if (reply.status == DESFIRE_OK) FileRead.Data(reply.data) else FileRead.Refused(desfireSw(reply.status))
} catch (notDesfire: NotDesfireException) {
    FileRead.Refused(notDesfire.sw)
}

/** 余额文件 → 余额（美分）：偏移 18 起 2 字节，高字节在前，有符号。低于 [CLIPPER_BALANCE_MIN] 为 null。 */
internal fun clipperBalance(purse: ByteArray): Long? {
    val balance = purse.uint16BeAt(18).toShort().toLong()
    return balance.takeIf { it >= CLIPPER_BALANCE_MIN }
}

/** 卡号文件 → 卡号：偏移 1 起 4 字节，高字节在前，无符号，写成十进制、不补零。是 0 时为 null。 */
internal fun clipperCardNumber(file: ByteArray): String? = file.uint32At(1).takeIf { it != 0L }?.toString()

/** 卡片信息文件 → 有效期：偏移 8 起 2 字节，从 1900-01-01 起的天数。年份不在 2000 到 2100 之间为 null。 */
internal fun clipperValidUntil(info: ByteArray): LocalDate? =
    CLIPPER_EPOCH.plusDays(info.uint16BeAt(8).toLong()).takeIf { it.year in CLIPPER_VALIDITY_YEARS }

/**
 * 卡里的时间戳 → 旧金山当地时间。时间戳是无符号 32 位、从 1900-01-01 00:00:00 UTC 起的秒数，0 表示没有（null）。
 * 夏令时由时区库处理。
 */
internal fun clipperTime(timestamp: Long): LocalDateTime? {
    if (timestamp == 0L) return null
    return Instant.ofEpochSecond(timestamp - SECONDS_1900_TO_1970).atZone(CLIPPER_ZONE).toLocalDateTime()
}

/** 一条行程或充值，和它在卡里的原始时间戳（无符号 32 位，0 表示没有）。 */
internal class ClipperRecord(val timestamp: Long, val transaction: TransitTransaction)

/**
 * 行程文件 → 行程，按文件里的顺序；末尾不足一条的字节不要。运营方代码是 0 的是空记录，跳过。
 *
 * 同一段行程会留下两条记录：一条只有进站，一条进出都有。进站时间戳相同（且不为 0）的只留一条：
 * 有出站时间戳的优先；都有，留文件里靠后的；都没有，留靠前的。
 */
internal fun clipperTrips(file: ByteArray): List<ClipperRecord> {
    val kept = mutableListOf<ClipperTrip>()
    val byEntry = mutableMapOf<Long, Int>()
    for (trip in file.records().mapNotNull(::parseClipperTrip)) {
        val index = trip.entry.takeIf { it != 0L }?.let(byEntry::get)
        when {
            index == null -> {
                if (trip.entry != 0L) byEntry[trip.entry] = kept.size
                kept += trip
            }
            // 已经留着的那条（靠前）没有被换掉的理由，除非这一条（靠后）有出站时间戳
            trip.exit != 0L -> kept[index] = trip
        }
    }
    return kept.map { ClipperRecord(it.entry, it.transaction) }
}

/** 一条行程和去重要看的两个时间戳。 */
private class ClipperTrip(val entry: Long, val exit: Long, val transaction: TransitTransaction)

/**
 * 一条行程记录（32 字节，多字节都是高字节在前）。运营方代码是 0 的是空记录，为 null。
 *
 * | 偏移 | 长度 | 字段 |
 * | --- | --- | --- |
 * | 2 | 2 | 运营方代码 |
 * | 6 | 2 | 票价（美分）；最高位是 1 时有没有符号说法不一，不显示金额 |
 * | 12 | 4 | 上车或进站的时间戳 |
 * | 16 | 4 | 出站的时间戳（只在去重时用） |
 * | 20 | 2 | 进站站码，0 和 FFFF 表示没有 |
 * | 22 | 2 | 出站站码，同上 |
 *
 * 线路号、交通方式、车辆号的含义只有一个来源，不用；代码一律原样给出，不换成名字。
 */
private fun parseClipperTrip(record: ByteArray): ClipperTrip? {
    val agency = record.uint16BeAt(2)
    if (agency == 0) return null
    val fare = record.uint16BeAt(6)
    val entry = record.uint32At(12)
    val from = record.uint16BeAt(20)
    val to = record.uint16BeAt(22)
    val codes = buildList {
        add(TransitCode(TransitCode.Kind.AGENCY, agency.hex4()))
        if (from != 0 && from != NO_STATION) add(TransitCode(TransitCode.Kind.FROM, from.hex4()))
        if (to != 0 && to != NO_STATION) add(TransitCode(TransitCode.Kind.TO, to.hex4()))
    }
    return ClipperTrip(
        entry = entry,
        exit = record.uint32At(16),
        transaction = TransitTransaction(
            time = clipperTime(entry),
            amountMinor = fare.takeIf { it < 0x8000 }?.toLong(),
            kind = TransitTransaction.Kind.PURCHASE,
            terminal = null,
            codes = codes,
        ),
    )
}

/**
 * 充值文件 → 充值记录，按文件里的顺序；末尾不足一条的字节不要。时间戳是 0 的是空记录，跳过。
 *
 * | 偏移 | 长度 | 字段 |
 * | --- | --- | --- |
 * | 2 | 2 | 充值点代码 |
 * | 4 | 4 | 时间戳 |
 * | 14 | 2 | 金额（美分），无符号 |
 */
internal fun clipperTopUps(file: ByteArray): List<ClipperRecord> = file.records().mapNotNull { record ->
    val timestamp = record.uint32At(4)
    if (timestamp == 0L) return@mapNotNull null
    ClipperRecord(
        timestamp,
        TransitTransaction(
            time = clipperTime(timestamp),
            amountMinor = record.uint16BeAt(14).toLong(),
            kind = TransitTransaction.Kind.RECHARGE,
            terminal = null,
            codes = listOf(TransitCode(TransitCode.Kind.AGENCY, record.uint16BeAt(2).hex4())),
        ),
    )
}

/** 按 32 字节切成记录，末尾不足一条的不要。 */
private fun ByteArray.records(): List<ByteArray> =
    (0 until size / CLIPPER_RECORD_SIZE).map { copyOfRange(it * CLIPPER_RECORD_SIZE, (it + 1) * CLIPPER_RECORD_SIZE) }

private fun ByteArray.uint16BeAt(offset: Int): Int = ((this[offset].toInt() and 0xFF) shl 8) or (this[offset + 1].toInt() and 0xFF)

private fun Int.hex4(): String = toString(16).uppercase().padStart(4, '0')
