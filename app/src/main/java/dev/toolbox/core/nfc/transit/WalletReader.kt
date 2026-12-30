package dev.toolbox.core.nfc.transit

import dev.toolbox.core.nfc.apdu.ApduLostException
import dev.toolbox.core.nfc.apdu.send
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime

/** 按名选一种钱包应用（国内电子钱包、韩国交通卡）、读下去的结果。 */
internal sealed interface WalletRead {
    /** 卡上没有这个应用。 */
    data object Absent : WalletRead

    /** 有但选不中。 */
    data class Refused(val sw: Int) : WalletRead

    /** 认出来了；[result] 是 [TransitResult.Success]、[TransitResult.Lost] 或 [TransitResult.Failed]。 */
    data class Recognized(val result: TransitResult) : WalletRead
}

/**
 * PBOC 风格电子钱包（交通联合等）的只读查询：选应用、余额、卡信息、记录。阻塞调用，调用方负责通道的连接和关闭。
 * 只发读命令，不发任何认证或圈存命令。
 *
 * 认出卡以后读到多少给多少：余额读到了，卡信息、记录没读成只各记一条缺口；
 * 余额没读成时不再读记录，卡信息也没有就整体失败（通信断了是 [TransitResult.Lost]）。
 */
internal object WalletReader {
    /** 读交通联合钱包。 */
    fun read(apdu: ApduTransport): TransitResult = try {
        when (val read = read(apdu, TUnionWallet)) {
            WalletRead.Absent -> TransitResult.NotTransitCard
            is WalletRead.Refused ->
                TransitResult.Failed(TUnionWallet.scheme, TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.REFUSED, read.sw))
            is WalletRead.Recognized -> read.result
        }
    } catch (_: ApduLostException) {
        // 选应用这一步就断了：还没认出是哪种卡
        TransitResult.Lost(null)
    }

    /**
     * 选中 [variant] 的应用并读完。选应用那一步通信断了时抛 [ApduLostException]（分不清是卡不理这条命令还是卡拿开了，
     * 留给调用方判断）；选中以后的一切异常都变成结果里的缺口。[outOfTime] 在开始读每个记录文件之前看一次。
     * [onOpened] 在选中之后、发第一条读命令之前调一次（探测器在这里把超时放宽）。
     */
    fun read(
        apdu: ApduTransport,
        variant: WalletVariant,
        outOfTime: () -> Boolean = { false },
        onOpened: () -> Unit = {},
    ): WalletRead =
        when (val open = variant.open(apdu)) {
            WalletOpen.Absent -> WalletRead.Absent
            is WalletOpen.Refused -> WalletRead.Refused(open.sw)
            is WalletOpen.Opened -> {
                onOpened()
                WalletRead.Recognized(readOpened(apdu, variant, open, outOfTime))
            }
        }

    private fun readOpened(
        apdu: ApduTransport,
        variant: WalletVariant,
        selected: WalletOpen.Opened,
        outOfTime: () -> Boolean,
    ): TransitResult {
        val scheme = variant.scheme
        val opened = try {
            variant.enterWallet(apdu, selected)
        } catch (_: ApduLostException) {
            // 认出了卡，还没读到任何东西就断了
            return TransitResult.Lost(scheme)
        }
        val early = opened.info
        // 钱包应用没进去：不发余额和记录的命令，读到的卡信息照样显示
        opened.walletGap?.let { return withoutBalance(scheme, early, it) }

        val balance = try {
            readBalance(apdu, variant)
        } catch (_: ApduLostException) {
            return withoutBalance(scheme, early, TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST))
        }
        // 值不合常理时照常往下读：卡信息和记录不受余额字段的影响
        if (balance.minor == null && balance.gap?.cause != TransitGap.Cause.IMPLAUSIBLE) {
            return withoutBalance(scheme, early, checkNotNull(balance.gap))
        }

        val info = try {
            early ?: variant.readInfo(apdu)
        } catch (_: ApduLostException) {
            // 余额不合常理又没读到卡信息：一项能显示的都没有，按卡被拿开处理
            if (balance.minor == null) return TransitResult.Lost(scheme)
            return TransitResult.Success(
                listOf(
                    TransitCard(
                        scheme = scheme,
                        cardNumber = null,
                        balanceMinor = balance.minor,
                        validFrom = null,
                        validUntil = null,
                        transactions = emptyList(),
                        gaps = listOfNotNull(
                            balance.gap,
                            TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.LOST),
                            TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST),
                        ),
                    ),
                ),
            )
        }

        val records = readRecords(apdu, variant, outOfTime)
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
                    facts = info.facts,
                    notices = info.notices + variant.recordNotices(records.transactions),
                ),
            ),
        )
    }

    /** 余额没读成：选应用时已经读到卡信息的照样显示，否则整体失败。记录不再读。 */
    private fun withoutBalance(scheme: TransitScheme, early: WalletInfo?, balanceGap: TransitGap): TransitResult {
        if (early == null || !early.readable) {
            return if (balanceGap.cause == TransitGap.Cause.LOST) TransitResult.Lost(scheme) else TransitResult.Failed(scheme, balanceGap)
        }
        val transactionsGap = TransitGap(TransitPart.TRANSACTIONS, balanceGap.cause, balanceGap.sw, skipped = true)
        return TransitResult.Success(
            listOf(
                TransitCard(
                    scheme = scheme,
                    cardNumber = early.cardNumber,
                    balanceMinor = null,
                    validFrom = early.validFrom,
                    validUntil = early.validUntil,
                    transactions = emptyList(),
                    gaps = listOfNotNull(early.gap, balanceGap, transactionsGap),
                    facts = early.facts,
                    notices = early.notices,
                ),
            ),
        )
    }

    private class Balance(val minor: Long?, val gap: TransitGap?)

    private fun readBalance(apdu: ApduTransport, variant: WalletVariant): Balance {
        val reply = apdu.send("805C000204".hexToByteArray())
        if (!reply.ok) return Balance(null, TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, reply.sw))
        if (reply.data.size != 4) return Balance(null, TransitGap(TransitPart.BALANCE, TransitGap.Cause.MALFORMED))
        var minor = decodeWalletBalance(reply.data)
        if (minor == 0L && variant.queriesOverdraft) {
            // 分开维护实际余额和已透支金额的卡，实际余额为零时仍可能有欠款。
            // 很多卡不支持这条查询（回 6A86、6D00 等）：当作没有透支信息，余额就是读到的 0。通信断了照常报错。
            val debt = apdu.send("805C020204".hexToByteArray())
            if (debt.ok && debt.data.size == 4) minor = -debt.data.uint32At(0)
        }
        if (minor !in WALLET_BALANCE_RANGE) {
            return Balance(null, TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE))
        }
        return Balance(minor, null)
    }

    private class Records(val transactions: List<TransitTransaction>, val gap: TransitGap?)

    /**
     * 按 [WalletVariant.recordFiles] 逐个文件读，每个文件最多 10 条，记录 1 最新。
     * 第一个文件出错记缺口；后面的文件是可选的，被拒绝或长度不对只是这个文件到此为止，通信断了才记缺口并停下。
     */
    private fun readRecords(apdu: ApduTransport, variant: WalletVariant, outOfTime: () -> Boolean): Records {
        val read = mutableListOf<WalletRecord>()
        var filesWithRecords = 0
        var gap: TransitGap? = null
        files@ for ((index, sfi) in variant.recordFiles.withIndex()) {
            if (outOfTime()) {
                gap = TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME, read = read.size)
                break
            }
            val required = index == 0
            val before = read.size
            for (recordNumber in 1..RECORDS_PER_FILE) {
                val command = byteArrayOf(0, 0xB2.toByte(), recordNumber.toByte(), (sfi * 8 + 4).toByte(), 0)
                val reply = try {
                    apdu.send(command)
                } catch (_: ApduLostException) {
                    gap = TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, read = read.size)
                    // 断开前这个文件已读到的记录也要算进去，否则几个文件的记录不会去重和排序
                    if (read.size > before) filesWithRecords++
                    break@files
                }
                if (reply.sw == 0x6A83) break
                if (!reply.ok) {
                    if (required) {
                        gap = TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, reply.sw, read.size)
                        break@files
                    }
                    break
                }
                val record = reply.data
                if (record.size != RECORD_SIZE) {
                    if (required) {
                        gap = TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.MALFORMED, read = read.size)
                        break@files
                    }
                    break
                }
                if (record.all { it == 0.toByte() } || record.all { it == 0xFF.toByte() }) break
                read.add(WalletRecord(record, variant.parseRecord(record)))
            }
            if (read.size > before) filesWithRecords++
        }
        val transactions = if (filesWithRecords > 1) mergeRecords(read) else read.map { it.transaction }
        return Records(transactions.take(MAX_TRANSACTIONS), gap)
    }
}

/** 一个钱包余额的合理范围（分）：−1000 元到 1 万元。只用来挡偏移读错时那种离谱的数。 */
internal val WALLET_BALANCE_RANGE = -100_000L..1_000_000L

private const val RECORDS_PER_FILE = 10
private const val RECORD_SIZE = 23

/** 一条记录的原始字节和解析结果；合并几个文件时按原始字节去重。 */
private class WalletRecord(val raw: ByteArray, val transaction: TransitTransaction)

/**
 * 4 字节余额 → 分。最高位是标志位、不是符号位，去掉以后剩下 31 位按补码读。
 * 对绝对值小于 2^30 的数，结果和把 4 字节当 32 位有符号数读完全一样。
 */
internal fun decodeWalletBalance(raw: ByteArray): Long {
    val low = raw.uint32At(0) and 0x7FFF_FFFFL
    return if (low >= 0x4000_0000L) low - 0x8000_0000L else low
}

/**
 * 几个记录文件读到的记录合在一起：第 5 到 22 字节完全相同的算同一笔，只留第一次出现的；
 * 按时间从新到旧排，没有时间的排最后、彼此保持原顺序。
 */
private fun mergeRecords(records: List<WalletRecord>): List<TransitTransaction> {
    val seen = HashSet<String>()
    return records
        .filter { seen.add(it.raw.toHexString(5, it.raw.size)) }
        .map { it.transaction }
        .sortedWith(compareBy<TransitTransaction, LocalDateTime?>(nullsLast(reverseOrder())) { it.time ?: it.date?.atStartOfDay() })
}

internal fun ByteArray.u8(offset: Int): Int = this[offset].toInt() and 0xFF

/** 高字节在前的 16 位无符号数。 */
internal fun ByteArray.uint16BeAt(offset: Int): Int = (u8(offset) shl 8) or u8(offset + 1)

internal fun Int.hex4(): String = toString(16).uppercase().padStart(4, '0')

internal fun ByteArray.uint32At(offset: Int): Long {
    var value = 0L
    for (i in offset until offset + 4) value = (value shl 8) or (this[i].toLong() and 0xFF)
    return value
}

/** 一个字节的 BCD 两位数；不是 BCD 时为 −1。 */
internal fun ByteArray.bcdAt(offset: Int): Int {
    val value = this[offset].toInt() and 0xFF
    val tens = value ushr 4
    val ones = value and 15
    return if (tens <= 9 && ones <= 9) tens * 10 + ones else -1
}

/** 4 字节 BCD 的 YYYYMMDD；解析不出时为 null。 */
internal fun ByteArray.dateAt(offset: Int): LocalDate? {
    val century = bcdAt(offset)
    val year = bcdAt(offset + 1)
    if (century <= 0 || year < 0) return null
    return try {
        LocalDate.of(century * 100 + year, bcdAt(offset + 2), bcdAt(offset + 3))
    } catch (_: DateTimeException) {
        null
    }
}

/** 7 字节 BCD 的 YYYYMMDDhhmmss；解析不出时为 null。 */
internal fun ByteArray.dateTimeAt(offset: Int): LocalDateTime? {
    val date = dateAt(offset) ?: return null
    return try {
        date.atTime(bcdAt(offset + 4), bcdAt(offset + 5), bcdAt(offset + 6))
    } catch (_: DateTimeException) {
        null
    }
}
