package dev.toolbox.core.nfc.transit

import java.math.BigInteger
import java.time.LocalDate

/**
 * 悉尼 Opal（DESFire 应用 31 45 53）的只读查询。整张卡只有文件 7 不用认证就能读，它正好 16 字节，
 * 余额、卡号和最后一次刷卡的情况都在里面；逐笔记录不认证读不到，不试。
 */
internal object OpalReader : DesfireCardReader {
    override val scheme = TransitScheme.OPAL

    override val application = byteArrayOf(0x31, 0x45, 0x53)

    /** 唯一不用认证就能读的文件。 */
    private const val FILE_CARD = 0x07

    /** 只有这一个文件，它就是认出卡以后要读的第一部分，所以不看 [outOfTime]。 */
    override fun read(desfire: DesfireTransport, outOfTime: () -> Boolean): TransitResult {
        val reply = try {
            desfire.readData(FILE_CARD)
        } catch (_: CardLostException) {
            return TransitResult.Lost(scheme)
        } catch (notDesfire: NotDesfireException) {
            // 选中应用以后又回了不是 91 xx 的状态字：照实记下卡回的两个字节
            return failed(TransitGap.Cause.REFUSED, notDesfire.sw)
        }
        if (reply.status != DESFIRE_OK) return failed(TransitGap.Cause.REFUSED, desfireSw(reply.status))
        if (reply.data.size != OPAL_FILE_SIZE) return failed(TransitGap.Cause.MALFORMED, null)
        return TransitResult.Success(listOf(parseOpalFile(reply.data)))
    }

    /** 文件没读成：余额和卡号在同一个文件里，两样都没有，原因相同。 */
    private fun failed(cause: TransitGap.Cause, sw: Int?) = TransitResult.Failed(
        scheme,
        TransitGap(TransitPart.BALANCE, cause, sw),
        otherGaps = listOf(TransitGap(TransitPart.CARD_INFO, cause, sw)),
    )
}

/** 文件 7 的长度。 */
internal const val OPAL_FILE_SIZE = 16

/** 本周计费行程数到这个数就不再增加：卡里存的是 15，实际可能更多。 */
internal const val OPAL_WEEKLY_TRIPS_CAP = 15

/** 余额的合理范围（澳分）：−100 到 1000 澳元，宽松值，只用来挡位置读错时那种离谱的数。 */
internal val OPAL_BALANCE_RANGE = -10_000L..100_000L

/** 卡号的前 6 位：卡里不存，各张卡都一样。 */
private const val OPAL_CARD_PREFIX = "308522"

/** 日期是从这一天起的天数。 */
private val OPAL_EPOCH: LocalDate = LocalDate.of(1980, 1, 1)

/** Opal 2012 年底才启用：比这更早的「上次刷卡」日期是读错了，不显示。 */
private val OPAL_FIRST_DAY: LocalDate = LocalDate.of(2012, 1, 1)

private const val MINUTES_PER_DAY = 1440

/** 交通方式只认这几个：0 铁路、1 渡轮或轻轨、2 巴士，其余是保留值。 */
private val OPAL_MODES = 0..2

/**
 * 文件 7 → 一张卡。16 字节当成一个 128 位的无符号整数，第 0 个字节是最低字节；各字段按「最低位、位数」取：
 *
 * | 最低位 | 位数 | 字段 |
 * | --- | --- | --- |
 * | 0 | 32 | 卡号的序列号 |
 * | 32 | 4 | 卡号的校验位 |
 * | 36 | 1 | 冻结 |
 * | 37 | 16 | 交易序号（不用） |
 * | 53 | 21 | 余额，澳分，21 位补码 |
 * | 74 | 15 | 上次刷卡的日期，从 1980-01-01 起的天数 |
 * | 89 | 11 | 上次刷卡的时间，从当天 0 点起的分钟数 |
 * | 100 | 3 | 上次乘的交通方式 |
 * | 103 | 4 | 上次刷卡的动作，0 表示卡还没用过 |
 * | 107 | 1 | 自动充值 |
 * | 108 | 4 | 本周计费行程数 |
 * | 112 | 16 | 校验值（不用） |
 *
 * 卡号、余额不合常理时为 null 并记一条缺口；上次刷卡、上次乘坐不合常理时不出那一行。校验位、校验值的算法各只有
 * 一个样本能对上，不拿它们决定显不显示。时间是卡里存的悉尼当地时间，原样给出，不换时区。
 */
internal fun parseOpalFile(file: ByteArray): TransitCard {
    require(file.size == OPAL_FILE_SIZE)
    val bits = BigInteger(1, file.reversedArray())
    fun field(lowest: Int, width: Int): Long = bits.shiftRight(lowest).toLong() and ((1L shl width) - 1)

    val serial = field(0, 32)
    val checkDigit = field(32, 4)
    val blocked = field(36, 1) == 1L
    val balance = opalBalance(field(53, 21))
    val days = field(74, 15)
    val minutes = field(89, 11)
    val mode = field(100, 3).toInt()
    val used = field(103, 4) != 0L
    val autoTopUp = field(107, 1) == 1L
    val weeklyTrips = field(108, 4).toInt()

    // 序列号超过 9 位时卡号怎么写没有资料，不猜
    val cardNumber = if (checkDigit <= 9 && serial <= 999_999_999L) {
        OPAL_CARD_PREFIX + serial.toString().padStart(9, '0') + checkDigit
    } else {
        null
    }
    val lastTap = OPAL_EPOCH.plusDays(days)
        .takeIf { used && minutes < MINUTES_PER_DAY && !it.isBefore(OPAL_FIRST_DAY) }
        ?.atStartOfDay()?.plusMinutes(minutes)
    return TransitCard(
        scheme = TransitScheme.OPAL,
        cardNumber = cardNumber,
        balanceMinor = balance,
        validFrom = null,
        validUntil = null,
        transactions = emptyList(),
        gaps = listOfNotNull(
            TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE).takeIf { balance == null },
            TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.IMPLAUSIBLE).takeIf { cardNumber == null },
        ),
        facts = listOfNotNull(
            lastTap?.let { TransitFact(TransitFactKey.LAST_TAP, TransitFactValue.Moment(it)) },
            TransitFact(TransitFactKey.LAST_MODE, TransitFactValue.Choice(mode)).takeIf { used && mode in OPAL_MODES },
            TransitFact(TransitFactKey.WEEKLY_TRIPS, TransitFactValue.Count(weeklyTrips)),
            TransitFact(TransitFactKey.AUTO_TOP_UP, TransitFactValue.Flag(autoTopUp)),
            TransitFact(TransitFactKey.BLOCKED, TransitFactValue.Flag(blocked)),
        ),
        notices = listOf(TransitNotice.OPAL_NO_HISTORY),
    )
}

/** 21 位补码 → 余额（澳分）；超出合理范围为 null。 */
private fun opalBalance(raw: Long): Long? {
    val signed = if (raw >= 0x100000L) raw - 0x200000L else raw
    return signed.takeIf { it in OPAL_BALANCE_RANGE }
}
