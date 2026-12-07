package dev.toolbox.feature.bankcard

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.nfc.emv.AppKind
import dev.toolbox.core.nfc.emv.CardNetwork
import dev.toolbox.core.nfc.emv.EmvCard
import dev.toolbox.core.nfc.emv.EmvProblem
import dev.toolbox.core.nfc.emv.EmvStep
import dev.toolbox.ui.haptics.HapticKind
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.util.Currency
import java.util.Locale

/**
 * 银行卡页的界面状态（纯数据）。卡的内容只在这里，随 ViewModel 一起清掉，不进保存的页面状态。
 *
 * @property listening 是否在等卡（用户可以暂停）。
 * @property busy 正在读一张卡。
 * @property result 上一次读卡的结果；还没读或清除了为 null。
 * @property finished 读完了几张卡。每读完一张加 1，和 [result]、[busy] 在同一次更新里写入，
 *   页面靠它出触感：[busy] 的 true 可能只存在几微秒，按帧收集时会被合并掉，看不到。
 */
data class BankCardUiState(
    val listening: Boolean = true,
    val busy: Boolean = false,
    val result: BankCardOutcome? = null,
    val finished: Int = 0,
)

/** 一次读卡的结果。 */
sealed interface BankCardOutcome {
    data class Read(val card: EmvCard) : BankCardOutcome

    /** 不是 CPU 卡（没有 IsoDep），不可能是银行卡的芯片。 */
    data object NotCpuCard : BankCardOutcome

    /** CPU 卡，但上面没有支付应用。 */
    data object NotPaymentCard : BankCardOutcome

    /** 连不上，多半是贴上马上又移开了。 */
    data object ConnectFailed : BankCardOutcome

    /** 一个应用都没选中就停了。 */
    data class Failed(val problem: EmvProblem) : BankCardOutcome
}

/** 读完一张卡时出哪种触感：读到了不出（贴卡时系统已经振过），没读成出「拒绝」。 */
fun BankCardUiState.outcomeHaptic(): HapticKind? = when (result) {
    null, is BankCardOutcome.Read -> null
    else -> HapticKind.REJECT
}

/** 卡号只显示后四位：「•••• 1234」（不换行）。 */
fun maskedPan(last4: String): String = "••••\u00A0$last4"

/** 一笔金额的数字和单位。 */
data class Money(val amount: String, val unit: MoneyUnit)

sealed interface MoneyUnit {
    /** 人民币，写「元」。 */
    data object Yuan : MoneyUnit

    /** 认得的外币，写三字母代码。 */
    data class Code(val code: String) : MoneyUnit

    /** 认不出的货币码（四位数字），金额按两位小数写。 */
    data class Unknown(val numeric: String) : MoneyUnit

    /** 卡里没写货币。 */
    data object None : MoneyUnit
}

/**
 * 以最小货币单位计的金额按货币的小数位数写出来：156 → 「12.50」元；其余查 ISO 4217 的小数位和三字母代码
 * （日元 0 位）；查不到的按两位小数，带上数字码。
 */
fun formatMoney(minor: Long, currency: Int?): Money {
    if (currency == null) return Money(decimal(minor, 2), MoneyUnit.None)
    if (currency == CNY) return Money(decimal(minor, 2), MoneyUnit.Yuan)
    val known = currencyOf(currency)
    return if (known != null) {
        Money(decimal(minor, known.defaultFractionDigits.coerceAtLeast(0)), MoneyUnit.Code(known.currencyCode))
    } else {
        Money(decimal(minor, 2), MoneyUnit.Unknown(String.format(Locale.ROOT, "%04d", currency)))
    }
}

private fun currencyOf(numeric: Int): Currency? = try {
    Currency.getAvailableCurrencies().firstOrNull { it.numericCode == numeric }
} catch (_: RuntimeException) {
    null
}

private fun decimal(minor: Long, digits: Int): String {
    val negative = minor < 0
    val abs = minor.toBigInteger().abs()
    if (digits == 0) return (if (negative) "−" else "") + abs.toString()
    val scale = 10.toBigInteger().pow(digits)
    val whole = abs.divide(scale)
    val frac = abs.mod(scale).toString().padStart(digits, '0')
    return (if (negative) "−" else "") + "$whole.$frac"
}

/** 交易类型字节：00 消费、01 取现、20 退货，其余原样给出十六进制。 */
sealed interface TxKind {
    data object Purchase : TxKind
    data object Cash : TxKind
    data object Refund : TxKind
    data class Other(val hex: String) : TxKind
}

fun txKind(type: Int): TxKind = when (type) {
    0x00 -> TxKind.Purchase
    0x01 -> TxKind.Cash
    0x20 -> TxKind.Refund
    else -> TxKind.Other(type.toString(16).uppercase().padStart(2, '0'))
}

/** 常见的发卡国家 / 地区码的名字；其余为 null（只写数字码）。 */
@StringRes
fun countryName(code: Int): Int? = when (code) {
    156 -> R.string.bankcard_country_cn
    344 -> R.string.bankcard_country_hk
    446 -> R.string.bankcard_country_mo
    840 -> R.string.bankcard_country_us
    else -> null
}

/** ISO 3166 数字码写成三位。 */
fun countryCode(code: Int): String = String.format(Locale.ROOT, "%03d", code)

@StringRes
fun networkName(network: CardNetwork): Int = when (network) {
    CardNetwork.UNIONPAY -> R.string.bankcard_network_unionpay
    CardNetwork.VISA -> R.string.bankcard_network_visa
    CardNetwork.MASTERCARD -> R.string.bankcard_network_mastercard
    CardNetwork.AMEX -> R.string.bankcard_network_amex
    CardNetwork.JCB -> R.string.bankcard_network_jcb
    CardNetwork.DISCOVER -> R.string.bankcard_network_discover
    CardNetwork.OTHER -> R.string.bankcard_network_other
}

@StringRes
fun appKindName(kind: AppKind): Int = when (kind) {
    AppKind.DEBIT -> R.string.bankcard_kind_debit
    AppKind.CREDIT -> R.string.bankcard_kind_credit
    AppKind.QUASI_CREDIT -> R.string.bankcard_kind_quasi_credit
    AppKind.CASH -> R.string.bankcard_kind_cash
}

/** 页面上提到某一步时的叫法。 */
@StringRes
fun stepName(step: EmvStep): Int = when (step) {
    EmvStep.DIRECTORY -> R.string.bankcard_step_directory
    EmvStep.SELECT -> R.string.bankcard_step_select
    EmvStep.PROCESSING_OPTIONS -> R.string.bankcard_step_gpo
    EmvStep.RECORDS -> R.string.bankcard_step_records
    EmvStep.DATA -> R.string.bankcard_step_data
    EmvStep.LOG -> R.string.bankcard_step_log
}

/** 应用标识每 2 个字节空一格，方便对照。 */
fun formatAid(aidHex: String): String = aidHex.uppercase().chunked(4).joinToString(" ")

fun formatYearMonth(value: YearMonth): String = String.format(Locale.ROOT, "%04d-%02d", value.year, value.monthValue)

fun formatDay(date: LocalDate): String = String.format(Locale.ROOT, "%04d-%02d-%02d", date.year, date.monthValue, date.dayOfMonth)

fun formatLogTime(time: LocalDateTime): String =
    String.format(Locale.ROOT, "%04d-%02d-%02d %02d:%02d", time.year, time.monthValue, time.dayOfMonth, time.hour, time.minute)

private const val CNY = 156
