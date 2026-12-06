package dev.toolbox.core.nfc.transit

import java.time.LocalDate
import java.time.LocalDateTime

/** 卡上有哪些字段。页面只画这种卡本来就有的；有但这次没读到的写「—」。 */
enum class TransitField { CARD_NUMBER, VALIDITY, TRANSACTIONS }

/** [fractionDigits] 是这种卡记账的最小单位有几位小数，不一定是币种本身的。 */
enum class TransitCurrency(val fractionDigits: Int) { CNY(2), JPY(0), HKD(1), KRW(0), SGD(2), AUD(2), USD(2) }

/** 认得的卡种，自带显示要用的币种和字段。 */
enum class TransitScheme(val currency: TransitCurrency, val fields: Set<TransitField>) {
    T_UNION(TransitCurrency.CNY, setOf(TransitField.CARD_NUMBER, TransitField.VALIDITY, TransitField.TRANSACTIONS)),

    /** 住建部城市一卡通互联互通卡。卡里的序列号怎么换算成卡面号码没有定论：没有「卡号」一行，原始序列号放在 [TransitCard.facts] 里。 */
    CITY_UNION(TransitCurrency.CNY, setOf(TransitField.VALIDITY, TransitField.TRANSACTIONS)),
    SHENZHEN(TransitCurrency.CNY, setOf(TransitField.CARD_NUMBER, TransitField.VALIDITY, TransitField.TRANSACTIONS)),

    /** 武汉通。卡里有两套编号，哪套是卡面号码没有定论：没有「卡号」一行。 */
    WUHAN(TransitCurrency.CNY, setOf(TransitField.VALIDITY, TransitField.TRANSACTIONS)),

    /** 岭南通 / 羊城通。记录里没有年份，见 [TransitTransaction.yearless]。 */
    LINGNAN(TransitCurrency.CNY, setOf(TransitField.CARD_NUMBER, TransitField.VALIDITY, TransitField.TRANSACTIONS)),

    /**
     * 日本交通 IC 卡（Suica、PASMO、ICOCA 等十种互通卡）。从卡上分不出是哪一家发的；
     * IDm 不是卡面上的号，没有「卡号」一行，卡里也没有有效期。
     */
    JAPAN_IC(TransitCurrency.JPY, setOf(TransitField.TRANSACTIONS)),

    /** 香港八达通。只读得到余额，按 0.1 港元记账；没有卡号、有效期，交易记录不认证读不到。 */
    OCTOPUS(TransitCurrency.HKD, emptySet()),

    /** 韩国 T-money（KS X 6924）。 */
    TMONEY(TransitCurrency.KRW, setOf(TransitField.CARD_NUMBER, TransitField.VALIDITY, TransitField.TRANSACTIONS)),

    /** 韩国 Cashbee。和 T-money 同一个标准，按同一套布局读。 */
    CASHBEE(TransitCurrency.KRW, setOf(TransitField.CARD_NUMBER, TransitField.VALIDITY, TransitField.TRANSACTIONS)),

    /** 新加坡 EZ-Link 旧式卡（卡内储值的 CEPAS 卡，卡号以 100 开头）。有效期只有余额的到期日。 */
    EZ_LINK(TransitCurrency.SGD, setOf(TransitField.CARD_NUMBER, TransitField.VALIDITY, TransitField.TRANSACTIONS)),

    /** 新加坡 NETS FlashPay（CEPAS 卡，卡号以 111 开头）。读法和 EZ-Link 一样。 */
    NETS_FLASHPAY(TransitCurrency.SGD, setOf(TransitField.CARD_NUMBER, TransitField.VALIDITY, TransitField.TRANSACTIONS)),

    /** 别的新加坡 CEPAS 卡：卡号的开头归属说法不一，或者卡号没读出来。读法和 EZ-Link 一样。 */
    CEPAS_OTHER(TransitCurrency.SGD, setOf(TransitField.CARD_NUMBER, TransitField.VALIDITY, TransitField.TRANSACTIONS)),

    /**
     * 悉尼 Opal。不认证能读的只有一个 16 字节的文件：余额、卡号和最后一次刷卡的情况在 [TransitCard.facts] 里；
     * 卡里没有有效期，逐笔记录不认证读不到。
     */
    OPAL(TransitCurrency.AUD, setOf(TransitField.CARD_NUMBER)),

    /**
     * 旧金山湾区 Clipper。有效期只有到期日。已经升级到新一代系统的卡从卡上认不出来，余额可能是升级之前的旧数，
     * 见 [TransitNotice.CLIPPER_MAY_BE_STALE]。
     */
    CLIPPER(TransitCurrency.USD, setOf(TransitField.CARD_NUMBER, TransitField.VALIDITY, TransitField.TRANSACTIONS)),
}

/**
 * 读到的一张卡。卡号保留完整数字，只在内存里；金额以 [TransitScheme.currency] 的最小记账单位计；时间是卡内的本地时间。
 *
 * @property cardNumber 没有可读卡面号的卡、或这次没读到时为 null。
 * @property balanceMinor 余额，有透支时为负；没读到为 null。实际余额为 0、卡片又不回答透支查询时就是 0
 *   （没有透支信息，不是查到没透支）。
 * @property transactions 最多 [MAX_TRANSACTIONS] 条，读卡器已经截好。
 * @property gaps 没读成的部分；记录没读全时 [transactions] 只有出错之前读到的那几条。
 * @property facts 这种卡特有的几行（城市代码、原始序列号……），按显示顺序。
 * @property notices 页面上必须写明的限制，由解析函数按读到的内容给出。
 */
data class TransitCard(
    val scheme: TransitScheme,
    val cardNumber: String?,
    val balanceMinor: Long?,
    val validFrom: LocalDate?,
    val validUntil: LocalDate?,
    val transactions: List<TransitTransaction>,
    val gaps: List<TransitGap> = emptyList(),
    val facts: List<TransitFact> = emptyList(),
    val notices: List<TransitNotice> = emptyList(),
)

/** 字段卡里多出来的一行。页面按 [key] 取行名，按 [value] 的种类变成文字。 */
data class TransitFact(val key: TransitFactKey, val value: TransitFactValue)

/** [TransitFact] 的值。怎么写成文字由页面按 [TransitFact.key] 定。 */
sealed interface TransitFactValue {
    /** 卡里的原始代码，十六进制大写，原样显示。 */
    data class Code(val hex: String) : TransitFactValue

    /** 一个次数。 */
    data class Count(val n: Int) : TransitFactValue

    /** 一个开关。 */
    data class Flag(val on: Boolean) : TransitFactValue

    /** 卡内的本地时间，原样显示，不换时区。 */
    data class Moment(val time: LocalDateTime) : TransitFactValue

    /** 一个小枚举的序号（交通方式 0、1、2），页面按键和序号取文字。 */
    data class Choice(val index: Int) : TransitFactValue
}

/** 字段卡里多出来的行是哪一种。 */
enum class TransitFactKey {
    /** 城市代码，4 位，等于城市邮政编码的前 4 位。 */
    CITY_CODE,

    /** 卡里存的原始应用序列号，不一定等于卡面上印的号码。 */
    SERIAL_RAW,

    /** 最后一次刷卡的时间（[TransitFactValue.Moment]）。 */
    LAST_TAP,

    /** 最后一次刷卡乘的交通方式（[TransitFactValue.Choice]：0 铁路、1 渡轮或轻轨、2 巴士）。 */
    LAST_MODE,

    /**
     * 上次刷卡那一周已经计费的行程数（[TransitFactValue.Count]），到 [OPAL_WEEKLY_TRIPS_CAP] 就不再增加。
     * 只在刷卡时由闸机改写，卡不会自己清零，不一定是现在这一周的。
     */
    WEEKLY_TRIPS,

    /** 自动充值开没开（[TransitFactValue.Flag]）。 */
    AUTO_TOP_UP,

    /** 卡是不是被冻结了（[TransitFactValue.Flag]）。 */
    BLOCKED,
}

/** 页面上必须写明的一条限制。 */
enum class TransitNotice {
    /** 应用序列号不一定等于卡面号码。 */
    CITY_UNION_SERIAL,

    /** 记录里只有月、日和时分，没有年份。 */
    LINGNAN_NO_YEAR,

    /** 十种互通卡分不出发卡方；站点只有原始代码；乘车记录只到日；金额是余额相减算的；后付费卡的余额没有意义。 */
    JAPAN_IC,

    /** 余额是卡里存的数减去一个固定值，这里统一按 50 港元减；早年发的卡可能该减 35 港元，从卡上分不出。 */
    OCTOPUS_OFFSET,

    /** 韩国卡的卡类型不是普通储值卡（后付费的交通信用卡、手机里的卡……），余额可能没有意义。 */
    KSX_NOT_PREPAID,

    /** 卡里只有余额和最后一次刷卡的情况，没有逐笔记录；计费行程数是上次刷卡那一周的；时间是悉尼当地时间。 */
    OPAL_NO_HISTORY,

    /** 新加坡的账户制卡余额记在运营方那里，从卡上认不出转没转：读到的余额可能是转之前的旧数。 */
    CEPAS_ACCOUNT_BASED,

    /** Clipper 升级到新一代系统以后余额记在运营方那里，从卡上认不出升没升级：卡里的数可能停在升级之前；时间是旧金山当地时间。 */
    CLIPPER_MAY_BE_STALE,
}

/**
 * 一条交易记录。
 *
 * @property amountMinor 记录里的无符号金额；记录里没有金额的卡为 null。
 * @property date 只有日期没有时间的记录（[time] 为 null 时看它）。
 * @property balanceAfterMinor 记录里带「交易后余额」的卡。
 * @property codes 站点、线路、机构等原始代码，原样显示。
 * @property yearless 只有月日时分、没有年的记录（[time]、[date] 都为 null 时看它）。
 * @property note 卡里原样存的一小段可打印文字（站码、线路号之类），含义不解释，页面原样显示。
 */
data class TransitTransaction(
    val time: LocalDateTime?,
    val amountMinor: Long?,
    val kind: Kind,
    val terminal: String?,
    val date: LocalDate? = null,
    val balanceAfterMinor: Long? = null,
    val codes: List<TransitCode> = emptyList(),
    val yearless: TransitYearlessTime? = null,
    val note: String? = null,
) {
    enum class Kind { PURCHASE, RECHARGE, OTHER }
}

/** 没有年份的记录时间：月 1–12、日不超过这个月最多的天数（2 月按 29 天）、时 0–23、分 0–59。年份不猜。 */
data class TransitYearlessTime(val month: Int, val day: Int, val hour: Int, val minute: Int)

/** 记录里的一个原始代码，[hex] 原样显示。 */
data class TransitCode(val kind: Kind, val hex: String) {
    enum class Kind { FROM, TO, LINE, AGENCY }
}

/** 一张卡最多带出这么多条记录，读卡器截好，页面不再截。 */
const val MAX_TRANSACTIONS = 20

/**
 * 一张卡里没读成的一部分。[sw] 是卡回的状态：APDU 是两个状态字节；FeliCa 是「状态标志 1 × 256 + 状态标志 2」；
 * DESFire 是 0x9100 加 DESFire 的状态码（包装成 APDU 时卡回的就是这两个字节）。
 * [read] 是出错前已经读到的条数。不带任何命令或应答的内容。
 *
 * @property skipped 余额没读成，读卡器就没有去读这一部分：[cause]、[sw] 跟着余额记，不是这一部分自己的。
 *   别的原因没读成（读了被拒绝、读到一半断了、到点没开始读……）都是 false。
 */
data class TransitGap(
    val part: TransitPart,
    val cause: Cause,
    val sw: Int? = null,
    val read: Int = 0,
    val skipped: Boolean = false,
) {
    enum class Cause {
        /** 通信断了。 */
        LOST,

        /** 卡回了错误状态，见 [sw]。 */
        REFUSED,

        /** 长度或格式不对。 */
        MALFORMED,

        /** 读得太久，没有开始读这一部分。 */
        OUT_OF_TIME,

        /** 读到的值不合常理。 */
        IMPLAUSIBLE,
    }
}

/** 读卡的几个部分。 */
enum class TransitPart { IDENTIFY, BALANCE, CARD_INFO, TRANSACTIONS, EXTRA }

sealed interface TransitResult {
    /** 读到了能显示的东西，至少一张卡。同一张卡上认出的别的应用没读成时也各占一张，各处为 null，缺口说明原因。 */
    data class Success(val cards: List<TransitCard>) : TransitResult

    /**
     * 同一张卡上认出了几个应用，一个都没读到能显示的东西（被拒绝、格式不对，或者读到一半卡被拿开）。
     * 每个认出的应用各一张，各处为 null，缺口说明原因。只认出一个时不用它，见 [Failed]、[Lost]。
     */
    data class Unread(val cards: List<TransitCard>) : TransitResult

    data object NotTransitCard : TransitResult

    /** 卡的射频技术这里读不了。 */
    data object NoSupportedTech : TransitResult

    /** 还没读到任何能显示的东西，卡就断了；[scheme] 是断开前已经认出的卡种。 */
    data class Lost(val scheme: TransitScheme?) : TransitResult

    /**
     * 认出来了，关键一步被拒绝或格式不对。
     *
     * @property otherGaps 读卡器给出的其余各部分没读成的原因（空表是其余部分都读过、没有缺口）。同一张卡上
     *   别的应用读到了、这一项要一起列出时用它；为 null 时读卡器没有给，按 [gap] 推断。
     */
    data class Failed(val scheme: TransitScheme, val gap: TransitGap, val otherGaps: List<TransitGap>? = null) : TransitResult
}
