package dev.toolbox.core.nfc.transit

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 日本交通 IC 卡（Suica、PASMO、ICOCA 等全国互通卡，系统码 0003）的只读查询：余额块和最近 20 条履历。
 * 十种卡格式相同，从卡上分不出是哪一家发的。只发不加密的读，不读进出站记录（块的新旧顺序没有可靠资料）。
 */
internal object JapanIcReader : FelicaCardReader {
    override val systemCode = 0x0003

    override val scheme = TransitScheme.JAPAN_IC

    /** 属性和余额，1 块。 */
    private const val SERVICE_BALANCE = 0x008B

    /** 利用履历，最多 20 块，第 0 块最新。 */
    private const val SERVICE_HISTORY = 0x090F

    private const val HISTORY_BLOCKS = 20

    override fun read(felica: FelicaTransport, idm: ByteArray, outOfTime: () -> Boolean): TransitResult {
        val balanceBlock = felica.readBlocks(idm, SERVICE_BALANCE, 0, 1, batch = 1)
        if (balanceBlock.gap == TransitGap.Cause.LOST) return TransitResult.Lost(scheme)
        val stored = balanceBlock.blocks.firstOrNull()?.uint16LeAt(BALANCE_OFFSET)
        val storedGap = balanceBlock.gap?.let { TransitGap(TransitPart.BALANCE, it, balanceBlock.flags) }

        val history: List<TransitTransaction>
        val historyGap: TransitGap?
        if (outOfTime()) {
            history = emptyList()
            historyGap = TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME)
        } else {
            // 空记录之后不会再有记录：一帧里见到空记录就不再读下一帧
            val blocks = felica.readBlocks(idm, SERVICE_HISTORY, 0, HISTORY_BLOCKS, FELICA_MAX_BLOCKS_PER_FRAME) { frame ->
                frame.none(::isEmptyJapanIcRecord)
            }
            history = parseJapanIcHistory(blocks.blocks)
            historyGap = blocks.gap?.let { TransitGap(TransitPart.TRANSACTIONS, it, blocks.flags, read = history.size) }
        }

        // 余额以余额块为准；它没读到时用最新一条记录的交易后余额
        val raw = stored ?: history.firstOrNull()?.balanceAfterMinor
        val balance = raw?.takeIf { it in JAPAN_IC_BALANCE_RANGE }
        val balanceGap = when {
            balance != null -> null
            raw != null -> TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE)
            else -> checkNotNull(storedGap)
        }

        if (balance == null && history.isEmpty()) {
            if (historyGap?.cause == TransitGap.Cause.LOST) return TransitResult.Lost(scheme)
            // 读到了一个不合常理的余额也要说出来；别的情况一项都没读到。记录那部分照实带上：
            // 可能读过、卡里本来就没有记录（没有缺口），也可能被拒绝或到点没读
            if (balanceGap?.cause != TransitGap.Cause.IMPLAUSIBLE) {
                return TransitResult.Failed(scheme, checkNotNull(balanceGap), otherGaps = listOfNotNull(historyGap))
            }
        }
        return TransitResult.Success(
            listOf(
                TransitCard(
                    scheme = scheme,
                    cardNumber = null,
                    balanceMinor = balance,
                    validFrom = null,
                    validUntil = null,
                    transactions = history,
                    gaps = listOfNotNull(balanceGap, historyGap),
                    notices = listOf(TransitNotice.JAPAN_IC),
                ),
            ),
        )
    }
}

/** 余额的合理范围（日元）。两个字节最大 65535，没有资料给出上限，取宽松值，只用来挡偏移读错时那种离谱的数。 */
internal val JAPAN_IC_BALANCE_RANGE = 0L..50_000L

/** 余额块里余额的位置：2 字节，低字节在前。 */
private const val BALANCE_OFFSET = 11

/** 履历的一条，16 字节。除了余额，多字节字段都是高字节在前。 */
internal class JapanIcRecord(
    /** 第 0 字节：终端类型，决定第 6 到 9 字节怎么读。 */
    val terminal: Int,
    /** 第 1 字节的低 7 位：处理类型（最高位是「并用了现金或别的卡」，不用）。 */
    val process: Int,
    val date: LocalDate?,
    /** 只有零售终端、自动售货机的记录带时分秒。 */
    val time: LocalDateTime?,
    val codes: List<TransitCode>,
    /** 第 10、11 字节：交易后余额（日元），低字节在前。 */
    val balanceAfter: Long,
)

/** 日期字段（第 4、5 字节）是 0 的就是空记录：卡还没写满，这一条和后面的都不是记录。 */
internal fun isEmptyJapanIcRecord(block: ByteArray): Boolean = block[4].toInt() == 0 && block[5].toInt() == 0

/** 一块 → 一条记录；空记录为 null。日期、时间组不成合法值时为 null，记录照样保留。 */
internal fun parseJapanIcRecord(block: ByteArray): JapanIcRecord? {
    require(block.size == FELICA_BLOCK_SIZE)
    if (isEmptyJapanIcRecord(block)) return null
    val terminal = block.u8(0)
    val date = japanIcDate(block.uint16BeAt(4))
    val first = block.uint16BeAt(6)
    val second = block.uint16BeAt(8)
    var time: LocalDateTime? = null
    val codes = mutableListOf<TransitCode>()
    when (terminal) {
        // 零售终端、自动售货机：第 6、7 字节是时间，第 8、9 字节是终端号，不显示
        TERMINAL_RETAIL, TERMINAL_VENDING -> time = date?.let { japanIcTime(it, first) }
        // 车载终端（公交）：第 6、7 字节是线路；第 8、9 字节是站点，各处叫法不一，不显示
        TERMINAL_BUS -> if (first != 0) codes += TransitCode(TransitCode.Kind.LINE, first.hex4())
        // 闸机、售票机、充值机等：进站和出站的线路码加站码；售票机类、充值只有第一个，第二个是 0，自然不显示
        else -> {
            if (first != 0) codes += TransitCode(TransitCode.Kind.FROM, first.hex4())
            if (second != 0) codes += TransitCode(TransitCode.Kind.TO, second.hex4())
        }
    }
    return JapanIcRecord(
        terminal = terminal,
        process = block.u8(1) and 0x7F,
        date = date,
        time = time,
        codes = codes,
        balanceAfter = block.uint16LeAt(10),
    )
}

/**
 * 履历的块（第 0 块最新）→ 交易，从新到旧，遇到空记录就停。记录里没有金额：
 * 每条的金额 = 更旧那条的余额 − 这条的余额，正的是消费、负的是充值、0 是其他；
 * 最旧的一条算不出金额，收支按处理类型归类。
 */
internal fun parseJapanIcHistory(blocks: List<ByteArray>): List<TransitTransaction> {
    val records = blocks.asSequence().map(::parseJapanIcRecord).takeWhile { it != null }.filterNotNull()
        .take(MAX_TRANSACTIONS).toList()
    return records.mapIndexed { i, record ->
        val older = records.getOrNull(i + 1)
        // 正负号只看余额差：余额是确定的字段，处理类型和钱进出的对应是自己归的类
        val (kind, amount) = when {
            older == null -> japanIcKind(record.process) to null
            older.balanceAfter > record.balanceAfter -> TransitTransaction.Kind.PURCHASE to older.balanceAfter - record.balanceAfter
            older.balanceAfter < record.balanceAfter -> TransitTransaction.Kind.RECHARGE to record.balanceAfter - older.balanceAfter
            else -> TransitTransaction.Kind.OTHER to 0L
        }
        TransitTransaction(
            time = record.time,
            amountMinor = amount,
            kind = kind,
            terminal = null,
            date = record.date,
            balanceAfterMinor = record.balanceAfter,
            codes = record.codes,
        )
    }
}

/** 最旧一条的收支：充值类、付款类的处理类型；别的都算其他。 */
private fun japanIcKind(process: Int): TransitTransaction.Kind = when (process) {
    in RECHARGE_PROCESSES -> TransitTransaction.Kind.RECHARGE
    in PURCHASE_PROCESSES -> TransitTransaction.Kind.PURCHASE
    else -> TransitTransaction.Kind.OTHER
}

/** 充值、进出站时自动充值、公交充值、赠送充值、收银台充值。 */
private val RECHARGE_PROCESSES = setOf(0x02, 0x14, 0x15, 0x1F, 0x48, 0x49)

/** 运费、买票、精算、窗口出站、窗口扣款、公交、新干线、企划票、购物、进站时购物。 */
private val PURCHASE_PROCESSES = setOf(0x01, 0x03, 0x04, 0x05, 0x06, 0x08, 0x0D, 0x0F, 0x13, 0x23, 0x46, 0x4B)

private const val TERMINAL_BUS = 0x05
private const val TERMINAL_RETAIL = 0xC7
private const val TERMINAL_VENDING = 0xC8

/** 日期：高 7 位是年（加 2000），中间 4 位月，低 5 位日。组不成合法日期为 null。 */
private fun japanIcDate(value: Int): LocalDate? = try {
    LocalDate.of(2000 + (value ushr 9), (value ushr 5) and 0x0F, value and 0x1F)
} catch (_: DateTimeException) {
    null
}

/** 时间：高 5 位时、中间 6 位分、低 5 位是秒除以 2。超出范围为 null。 */
private fun japanIcTime(date: LocalDate, value: Int): LocalDateTime? {
    val hour = value ushr 11
    val minute = (value ushr 5) and 0x3F
    val second = (value and 0x1F) * 2
    if (hour > 23 || minute > 59 || second > 59) return null
    return date.atTime(hour, minute, second)
}

private fun Int.hex4(): String = toString(16).uppercase().padStart(4, '0')

private fun ByteArray.u8(offset: Int): Int = this[offset].toInt() and 0xFF

private fun ByteArray.uint16BeAt(offset: Int): Int = (u8(offset) shl 8) or u8(offset + 1)

private fun ByteArray.uint16LeAt(offset: Int): Long = ((u8(offset + 1) shl 8) or u8(offset)).toLong()
