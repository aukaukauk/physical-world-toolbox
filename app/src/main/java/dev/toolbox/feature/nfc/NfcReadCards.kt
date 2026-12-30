package dev.toolbox.feature.nfc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.toolbox.R
import dev.toolbox.core.nfc.apdu.swHex
import dev.toolbox.core.nfc.emv.EmvCard
import dev.toolbox.core.nfc.emv.EmvLogEntry
import dev.toolbox.core.nfc.emv.EmvProblem
import dev.toolbox.core.nfc.emv.LogStatus
import dev.toolbox.ui.components.FactCard
import dev.toolbox.ui.components.FactLine
import dev.toolbox.ui.components.ListRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 读到的卡在圆环里写不下的那些：标签、交通卡、银行卡各一种排法。 */
@Composable
internal fun ReadSection(read: ReadOutcome?) {
    when (read) {
        is ReadOutcome.Tag -> TagCards(read)
        is ReadOutcome.Transit -> {
            val cards = read.outcome.listedCards().orEmpty()
            Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
                cards.forEach { TransitCardView(it, showBalance = cards.size > 1) }
            }
        }
        is ReadOutcome.Bank -> (read.outcome as? BankCardOutcome.Read)?.let { BankCards(it.card) }
        null, ReadOutcome.BankFound, ReadOutcome.Failed -> Unit
    }
}



/** 一笔记录：时间在左，金额在右；[detail] 不为空时在时间下面多一行小字。 */
@Composable
internal fun LogRow(time: String, detail: String, amount: String) = ListRow(time, detail, captionLines = 2) {
    NumericText(amount, style = ToolboxTheme.typography.readingRow, color = ToolboxTheme.colors.ink)
}

// ── 标签 ──

/** 标签：内容、容量、UID 一张，下面是芯片的细节和内存，全部列出来。 */
@Composable
private fun TagCards(read: ReadOutcome.Tag) {
    val f = read.facts
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
        FactCard {
            f.records?.forEach { row ->
                if (row.kind != RecordKind.EMPTY) {
                    FactLine(stringResource(recordName(row.kind)), row.body.ifEmpty { stringResource(R.string.value_missing) })
                }
            }
            (f.capacity ?: f.classic?.sizeBytes)?.let { capacity ->
                val used = f.usedBytes
                if (used == null) {
                    FactLine(stringResource(R.string.nfc_key_capacity), stringResource(R.string.nfc_bytes, capacity))
                } else {
                    FactLine(stringResource(R.string.nfc_key_used), stringResource(R.string.nfc_bytes_of, used, capacity))
                }
            }
            if (f.writable == false) FactLine(stringResource(R.string.nfc_key_writable), stringResource(R.string.nfc_writable_no))
            if (f.uid.isNotEmpty()) FactLine(stringResource(R.string.nfc_key_uid), f.uid)
        }
        ChipDetails(f, read.chip)
    }
}

private fun recordName(kind: RecordKind): Int = when (kind) {
    RecordKind.TEXT -> R.string.nfc_record_text
    RecordKind.URI -> R.string.nfc_record_uri
    RecordKind.SMART_POSTER -> R.string.nfc_record_poster
    RecordKind.WIFI -> R.string.nfc_record_wifi
    RecordKind.CONTACT -> R.string.nfc_record_contact
    RecordKind.MIME -> R.string.nfc_record_mime
    RecordKind.ANDROID_APP -> R.string.nfc_record_app
    RecordKind.EXTERNAL, RecordKind.UNKNOWN, RecordKind.EMPTY -> R.string.nfc_record_unknown
}

// ── 银行卡 ──

/** 银行卡：卡面信息一张，交易记录一张。没读到的不列。 */
@Composable
private fun BankCards(card: EmvCard) {
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
        FactCard {
            FactLine(stringResource(R.string.nfc_bank_key_network), stringResource(networkName(card.network)))
            card.apps.firstNotNullOfOrNull { it.kind }?.let {
                FactLine(stringResource(R.string.nfc_bank_key_kind), stringResource(appKindName(it)))
            }
            card.issuerCountry?.let { code ->
                FactLine(stringResource(R.string.nfc_bank_key_country), countryName(code)?.let { stringResource(it) } ?: countryCode(code))
            }
            card.expiry?.let { FactLine(stringResource(R.string.nfc_bank_key_expiry), formatYearMonth(it)) }
            card.atc?.let { FactLine(stringResource(R.string.nfc_bank_key_atc), stringResource(R.string.nfc_bank_times, it)) }
            card.pinTries?.let { FactLine(stringResource(R.string.nfc_bank_key_pin_tries), stringResource(R.string.nfc_bank_times, it)) }
            card.cashBalanceMinor?.let { FactLine(stringResource(R.string.nfc_bank_key_cash), moneyText(formatMoney(it, CNY))) }
        }
        card.problem?.let { NoteBar(text = bankProblemText(it), tone = NoteTone.Caution) }
        if (card.log.isNotEmpty()) FactCard(description = stringResource(R.string.nfc_transit_tx_title)) { card.log.forEach { BankLogRow(it) } }
        val note = when (card.logStatus) {
            LogStatus.NONE, LogStatus.READ -> null
            LogStatus.UNREADABLE -> stringResource(R.string.nfc_bank_log_unreadable)
            LogStatus.PARTIAL -> stringResource(R.string.nfc_bank_log_partial, card.log.size)
        }
        if (note != null) NoteBar(text = note, tone = NoteTone.Caution)
    }
}

@Composable
private fun BankLogRow(entry: EmvLogEntry) {
    val missing = stringResource(R.string.value_missing)
    val kind = entry.type?.let { type ->
        when (val k = txKind(type)) {
            TxKind.Purchase -> stringResource(R.string.nfc_bank_tx_purchase)
            TxKind.Cash -> stringResource(R.string.nfc_bank_tx_cash)
            TxKind.Refund -> stringResource(R.string.nfc_bank_tx_refund)
            is TxKind.Other -> stringResource(R.string.nfc_bank_tx_other, k.hex)
        }
    }
    LogRow(
        time = entry.time?.let(::formatDateTime) ?: missing,
        detail = listOfNotNull(kind, entry.merchant).joinToString("\u00A0· "),
        amount = entry.amountMinor?.let { moneyText(formatMoney(it, entry.currency)) } ?: missing,
    )
}

@Composable
private fun moneyText(money: Money): String = when (val unit = money.unit) {
    MoneyUnit.Yuan -> stringResource(R.string.nfc_bank_amount_yuan, money.amount)
    is MoneyUnit.Code -> stringResource(R.string.nfc_bank_amount_code, money.amount, unit.code)
    is MoneyUnit.Unknown -> stringResource(R.string.nfc_bank_amount_unknown, money.amount, unit.numeric)
    MoneyUnit.None -> money.amount
}

@Composable
private fun bankProblemText(problem: EmvProblem): String {
    val step = stringResource(stepName(problem.step))
    val sw = problem.sw
    return if (sw != null) stringResource(R.string.nfc_bank_problem_rejected, step, swHex(sw)) else stringResource(R.string.nfc_bank_problem_lost, step)
}

/** 银行卡没读成的原因；读到了或者不是银行卡（圆环里已经写了）时为 null。 */
@Composable
internal fun bankFailureText(outcome: BankCardOutcome): String? = when (outcome) {
    is BankCardOutcome.Read, BankCardOutcome.NotCpuCard, BankCardOutcome.NotPaymentCard -> null
    BankCardOutcome.ConnectFailed -> stringResource(R.string.nfc_bank_connect_failed)
    is BankCardOutcome.Failed -> {
        val step = stringResource(stepName(outcome.problem.step))
        val sw = outcome.problem.sw
        if (sw != null) stringResource(R.string.nfc_bank_failed_rejected, step, swHex(sw)) else stringResource(R.string.nfc_bank_failed_lost, step)
    }
}
