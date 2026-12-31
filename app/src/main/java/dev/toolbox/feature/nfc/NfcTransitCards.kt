package dev.toolbox.feature.nfc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import dev.toolbox.R
import dev.toolbox.core.nfc.apdu.swHex
import dev.toolbox.core.nfc.transit.TransitCard
import dev.toolbox.core.nfc.transit.TransitCode
import dev.toolbox.core.nfc.transit.TransitCurrency
import dev.toolbox.core.nfc.transit.TransitFact
import dev.toolbox.core.nfc.transit.TransitFactKey
import dev.toolbox.core.nfc.transit.TransitField
import dev.toolbox.core.nfc.transit.TransitGap
import dev.toolbox.core.nfc.transit.TransitNotice
import dev.toolbox.core.nfc.transit.TransitPart
import dev.toolbox.core.nfc.transit.TransitScheme
import dev.toolbox.core.nfc.transit.TransitTransaction
import dev.toolbox.core.sentenceGap
import dev.toolbox.ui.components.FactCard
import dev.toolbox.ui.components.FactLine
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.theme.ToolboxDimens
import java.time.LocalDate

/**
 * 一张交通卡（一个应用）：卡种和有效期打头的一张卡，下面是记录，没读到的部分在最后写明原因。
 * [showBalance] 为 true 时余额也写在这里（卡上有几个应用时）；只有一个应用时余额在圆环里。
 */
@Composable
internal fun TransitCardView(card: TransitCard, showBalance: Boolean) {
    val missing = stringResource(R.string.value_missing)
    val currency = card.scheme.currency
    val name = schemeName(card.scheme)
    val rows = buildList {
        // 卡种和有效期写在一行；没有有效期的卡种单独写卡种
        if (TransitField.VALIDITY in card.scheme.fields) {
            add(name to (validityValue(card) ?: missing))
        } else {
            add(stringResource(R.string.nfc_transit_key_scheme) to name)
        }
        if (showBalance) {
            val balance = card.balanceMinor?.let { stringResource(R.string.nfc_transit_money, formatMoney(it, currency), unitName(currency)) }
            add(stringResource(R.string.nfc_transit_balance) to (balance ?: missing))
        }
        if (TransitField.CARD_NUMBER in card.scheme.fields) {
            add(stringResource(R.string.nfc_key_card_number) to (formatCardNumber(card.cardNumber) ?: missing))
        }
        card.facts.forEach { add(factName(it.key) to factText(it)) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
        FactCard { rows.forEach { (label, value) -> FactLine(label, value) } }
        val hasTransactions = TransitField.TRANSACTIONS in card.scheme.fields
        if (hasTransactions && card.transactions.isNotEmpty()) {
            val year = LocalDate.now().year
            FactCard(description = stringResource(R.string.nfc_transit_tx_title)) {
                card.transactions.forEach { TransactionRow(it, currency, year) }
            }
        }
        // 没读到的部分和原因：每个缺口一句，合成一段
        val gapTexts = buildList {
            card.gaps.filter { it.part != TransitPart.TRANSACTIONS }.forEach {
                add(stringResource(R.string.nfc_transit_gap_field, partName(it.part, card.scheme, card), causeText(it)))
            }
            val txGap = card.gaps.firstOrNull { it.part == TransitPart.TRANSACTIONS }
            if (hasTransactions && txGap != null) {
                add(
                    when (card.transactionsNote()) {
                        TransitTxNote.SKIPPED -> stringResource(R.string.nfc_transit_gap_tx_skipped)
                        TransitTxNote.UNREAD ->
                            stringResource(R.string.nfc_transit_gap_field, partName(txGap.part, card.scheme, card), causeText(txGap))
                        TransitTxNote.PARTIAL, null ->
                            stringResource(R.string.nfc_transit_gap_tx, causeText(txGap), card.transactions.size)
                    },
                )
            }
        }
        if (gapTexts.isNotEmpty()) NoteBar(text = gapTexts.joinToString(sentenceGap), tone = NoteTone.Caution)
    }
}

/** 认出了卡但没读成，或者没能确认是不是这种卡：哪一步、为什么。 */
@Composable
internal fun transitFailureText(failed: TransitOutcome.Failed): String = if (failed.gap.cardRecognised()) {
    stringResource(
        R.string.nfc_transit_failed_at,
        schemeName(failed.scheme),
        partName(failed.gap.part, failed.scheme),
        causeText(failed.gap),
    )
} else {
    stringResource(R.string.nfc_transit_failed_select, schemeName(failed.scheme), causeText(failed.gap))
}

/** 一笔记录：时间在左，金额在右。正负号已经说清是花的还是充的，只有说不清的和带代码的才多一行小字。 */
@Composable
private fun TransactionRow(tx: TransitTransaction, currency: TransitCurrency, thisYear: Int) {
    val missing = stringResource(R.string.value_missing)
    val amount = formatTransactionAmount(tx, currency)
    val detail = buildList {
        if (amount == null || tx.kind == TransitTransaction.Kind.OTHER) {
            add(
                stringResource(
                    when (tx.kind) {
                        TransitTransaction.Kind.PURCHASE -> R.string.nfc_tx_purchase
                        TransitTransaction.Kind.RECHARGE -> R.string.nfc_tx_recharge
                        TransitTransaction.Kind.OTHER -> R.string.nfc_tx_other
                    },
                ),
            )
        }
        addAll(codeTexts(tx.codes))
        // 卡里原样存的文字，不解释
        tx.note?.let { add(it) }
        tx.balanceAfterMinor?.let { add(stringResource(R.string.nfc_transit_tx_balance_after, formatMoney(it, currency))) }
    }
    LogRow(transitWhen(tx, thisYear) ?: missing, detail.joinToString("\u00A0· "), amount ?: missing)
}

/** 有效期写成「2034-02-28 到期」；只知道启用日时写「2024-04-18 起」，都没有时为 null。 */
@Composable
private fun validityValue(card: TransitCard): String? = when (val text = card.validityText()) {
    is TransitValidityText.Since -> stringResource(R.string.nfc_transit_valid_from, text.from)
    is TransitValidityText.Until -> stringResource(R.string.nfc_transit_valid_until, text.until)
    null -> null
}

@Composable
internal fun schemeName(scheme: TransitScheme): String = stringResource(
    when (scheme) {
        TransitScheme.T_UNION -> R.string.nfc_scheme_tunion
        TransitScheme.CITY_UNION -> R.string.nfc_transit_scheme_city_union
        TransitScheme.SHENZHEN -> R.string.nfc_transit_scheme_shenzhen
        TransitScheme.WUHAN -> R.string.nfc_transit_scheme_wuhan
        TransitScheme.LINGNAN -> R.string.nfc_transit_scheme_lingnan
        TransitScheme.JAPAN_IC -> R.string.nfc_transit_scheme_japan_ic
        TransitScheme.OCTOPUS -> R.string.nfc_transit_scheme_octopus
        TransitScheme.TMONEY -> R.string.nfc_transit_scheme_tmoney
        TransitScheme.CASHBEE -> R.string.nfc_transit_scheme_cashbee
        TransitScheme.EZ_LINK -> R.string.nfc_transit_scheme_ez_link
        TransitScheme.NETS_FLASHPAY -> R.string.nfc_transit_scheme_nets_flashpay
        TransitScheme.CEPAS_OTHER -> R.string.nfc_transit_scheme_cepas_other
        TransitScheme.OPAL -> R.string.nfc_transit_scheme_opal
        TransitScheme.CLIPPER -> R.string.nfc_transit_scheme_clipper
    },
)

@Composable
internal fun unitName(currency: TransitCurrency): String = stringResource(
    when (currency) {
        TransitCurrency.CNY -> R.string.nfc_transit_unit_cny
        TransitCurrency.JPY -> R.string.nfc_transit_unit_jpy
        TransitCurrency.HKD -> R.string.nfc_transit_unit_hkd
        TransitCurrency.KRW -> R.string.nfc_transit_unit_krw
        TransitCurrency.SGD -> R.string.nfc_transit_unit_sgd
        TransitCurrency.AUD -> R.string.nfc_transit_unit_aud
        TransitCurrency.USD -> R.string.nfc_transit_unit_usd
    },
)

/** 哪一部分没读成；卡信息那一部分怎么说见 [transitPartLabel]。 */
@Composable
private fun partName(part: TransitPart, scheme: TransitScheme, card: TransitCard? = null): String =
    stringResource(transitPartLabel(part, scheme, card))

@Composable
private fun factName(key: TransitFactKey): String = stringResource(
    when (key) {
        TransitFactKey.CITY_CODE -> R.string.nfc_transit_fact_city_code
        TransitFactKey.SERIAL_RAW -> R.string.nfc_transit_fact_serial_raw
        TransitFactKey.LAST_TAP -> R.string.nfc_transit_fact_last_tap
        TransitFactKey.LAST_MODE -> R.string.nfc_transit_fact_last_mode
        TransitFactKey.WEEKLY_TRIPS -> R.string.nfc_transit_fact_weekly_trips
        TransitFactKey.AUTO_TOP_UP -> R.string.nfc_transit_fact_auto_top_up
        TransitFactKey.BLOCKED -> R.string.nfc_transit_fact_blocked
    },
)

/** 特有的一行的值，写法见 [text]。 */
@Composable
private fun factText(fact: TransitFact): String = when (val text = fact.text()) {
    is TransitFactText.Raw -> text.text
    is TransitFactText.Res -> if (text.count != null) stringResource(text.id, text.count) else stringResource(text.id)
    is TransitFactText.ArrayItem -> text.pick(stringArrayResource(text.id))
}

@Composable
internal fun noticeText(notice: TransitNotice): String = stringResource(
    when (notice) {
        TransitNotice.CITY_UNION_SERIAL -> R.string.nfc_transit_notice_city_union
        TransitNotice.LINGNAN_NO_YEAR -> R.string.nfc_transit_notice_lingnan
        TransitNotice.JAPAN_IC -> R.string.nfc_transit_notice_japan
        TransitNotice.OCTOPUS_OFFSET -> R.string.nfc_transit_notice_octopus
        TransitNotice.KSX_NOT_PREPAID -> R.string.nfc_transit_notice_ksx_not_prepaid
        TransitNotice.OPAL_NO_HISTORY -> R.string.nfc_transit_notice_opal
        TransitNotice.CEPAS_ACCOUNT_BASED -> R.string.nfc_transit_notice_cepas
        TransitNotice.CLIPPER_MAY_BE_STALE -> R.string.nfc_transit_notice_clipper
    },
)

@Composable
private fun causeText(gap: TransitGap): String = when (gap.cause) {
    TransitGap.Cause.LOST -> stringResource(R.string.nfc_transit_cause_lost)
    TransitGap.Cause.REFUSED ->
        stringResource(R.string.nfc_transit_cause_refused, gap.sw?.let(::swHex) ?: stringResource(R.string.value_missing))
    TransitGap.Cause.MALFORMED -> stringResource(R.string.nfc_transit_cause_malformed)
    TransitGap.Cause.OUT_OF_TIME -> stringResource(R.string.nfc_transit_cause_out_of_time)
    TransitGap.Cause.IMPLAUSIBLE -> stringResource(R.string.nfc_transit_cause_implausible)
}

/** 记录里的原始代码：机构、进出站（有进有出时合成一段）、线路，按这个顺序。 */
@Composable
private fun codeTexts(codes: List<TransitCode>): List<String> {
    fun first(kind: TransitCode.Kind) = codes.firstOrNull { it.kind == kind }?.hex
    val from = first(TransitCode.Kind.FROM)
    val to = first(TransitCode.Kind.TO)
    return buildList {
        first(TransitCode.Kind.AGENCY)?.let { add(stringResource(R.string.nfc_transit_code_agency, it)) }
        when {
            from != null && to != null -> add(stringResource(R.string.nfc_transit_code_from_to, from, to))
            from != null -> add(stringResource(R.string.nfc_transit_code_from, from))
            to != null -> add(stringResource(R.string.nfc_transit_code_to, to))
        }
        first(TransitCode.Kind.LINE)?.let { add(stringResource(R.string.nfc_transit_code_line, it)) }
    }
}
