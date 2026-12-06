package dev.toolbox.feature.bankcard

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nfc.NfcAvailability
import dev.toolbox.core.nfc.NfcReader
import dev.toolbox.core.nfc.apdu.swHex
import dev.toolbox.core.nfc.emv.AppKind
import dev.toolbox.core.nfc.emv.CardNetwork
import dev.toolbox.core.nfc.emv.EmvApp
import dev.toolbox.core.nfc.emv.EmvCard
import dev.toolbox.core.nfc.emv.EmvLogEntry
import dev.toolbox.core.nfc.emv.EmvProblem
import dev.toolbox.core.nfc.emv.EmvStep
import dev.toolbox.core.nfc.emv.LogStatus
import dev.toolbox.core.nfc.emv.networkOf
import dev.toolbox.feature.nfc.FieldCard
import dev.toolbox.feature.nfc.Separator
import dev.toolbox.feature.nfc.TagRing
import dev.toolbox.feature.nfc.rememberNfcReading
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

/**
 * 银行卡入口。签名固定，导航图直接调用。
 *
 * 读卡模式只轮询 ISO 14443 A / B、跳过系统的 NDEF 探测；只在这一页处于前台、转场走完、NFC 已开、没暂停时打开。
 */
@Composable
fun BankCardRoute(nav: AppNavigator) {
    val vm = appViewModel { BankCardViewModel() }
    val state by vm.state.collectAsStateWithLifecycle()
    val reading = rememberNfcReading(wanted = state.listening, techs = NfcReader.TECH_ISO_DEP, skipNdefCheck = true) { tag ->
        vm.onTag(AndroidBankCardHandle(tag))
    }
    BankCardScreen(
        state = state,
        availability = reading.availability,
        onBack = nav::back,
        onOpenSettings = reading.openSettings,
        onToggleListening = vm::toggleListening,
        onClear = vm::clear,
    )
}

/** 银行卡页（无状态）：分类色读数区（状态、贴卡圆环、提示）+ 结果白卡片 + 限制说明 + 底部按钮。 */
@Composable
fun BankCardScreen(
    state: BankCardUiState,
    availability: NfcAvailability,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleListening: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    // 一张卡读完时的触感（规则见 BankCardUiState.outcomeHaptic）
    TransitionHaptic(state.finished, origin = "bankcard") { from, to -> if (to > from) state.outcomeHaptic() else null }
    ToolScaffold(
        title = stringResource(R.string.tool_bank_card),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.bankcard_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = when (availability) {
            NfcAvailability.UNSUPPORTED -> null
            NfcAvailability.DISABLED -> {
                { ToolActionRow(primary = { PrimaryActionButton(stringResource(R.string.bankcard_open_settings), onOpenSettings, Modifier.fillMaxWidth()) }) }
            }
            NfcAvailability.READY -> {
                { BankCardActionRow(state, onToggleListening, onClear) }
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.bankcard_info_title),
                closeContentDescription = stringResource(R.string.bankcard_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.bankcard_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.bankcard_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.bankcard_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.bankcard_info_failure)),
                ),
            )
        },
    ) {
        if (availability != NfcAvailability.READY) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val unsupported = availability == NfcAvailability.UNSUPPORTED
                StatusChip(stringResource(if (unsupported) R.string.bankcard_status_unsupported else R.string.bankcard_status_disabled))
                Text(
                    stringResource(if (unsupported) R.string.bankcard_unsupported_text else R.string.bankcard_disabled_text),
                    style = typography.bodyStrong,
                    color = colors.ink,
                )
            }
            NoteBar(text = stringResource(R.string.bankcard_limit), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }

        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // 结果是读卡线程上异步出来的：标签从「正在读取」变回「等待」时读屏念出来，用户知道读完了、可以拿开
            StatusChip(
                stringResource(
                    when {
                        state.busy -> R.string.bankcard_status_reading
                        state.listening -> R.string.bankcard_status_waiting
                        else -> R.string.bankcard_status_paused
                    },
                ),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            TagRing(waiting = !state.busy && state.listening, modifier = Modifier.align(Alignment.CenterHorizontally))
            Text(
                stringResource(
                    when {
                        state.busy -> R.string.bankcard_hint_hold
                        state.listening -> R.string.bankcard_hint_place
                        else -> R.string.bankcard_hint_paused
                    },
                ),
                style = typography.secondaryButton,
                color = colors.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        ResultSection(state.result)
        NoteBar(text = stringResource(R.string.bankcard_limit), label = stringResource(R.string.ui_note_limit))
    }
}

@Composable
private fun BankCardActionRow(state: BankCardUiState, onToggleListening: () -> Unit, onClear: () -> Unit) {
    val category = Category.WIRELESS.color
    ToolActionRow(
        primary = {
            PrimaryActionButton(
                text = stringResource(if (state.listening) R.string.bankcard_stop else R.string.bankcard_start),
                onClick = onToggleListening,
                modifier = Modifier.fillMaxWidth(),
                active = state.listening,
                activeContainerColor = category.container,
                activeContentColor = ToolboxTheme.colors.ink,
            )
        },
        secondary = if (state.result != null) {
            { SecondaryActionButton(stringResource(R.string.bankcard_clear), onClear) }
        } else {
            null
        },
    )
}

/** 结果的种类：同一种之间（换了一张卡）直接换内容，换了种类才淡入淡出。 */
private enum class ResultKind { NONE, FAILED, READ }

@Composable
private fun ResultSection(result: BankCardOutcome?) {
    val kind = when (result) {
        null -> ResultKind.NONE
        is BankCardOutcome.Read -> ResultKind.READ
        else -> ResultKind.FAILED
    }
    // 退出的过渡期间 result 已经换了，退出的那一份画最后一次的
    val lastRead = rememberLastNonNull(result as? BankCardOutcome.Read)
    val lastFailed = rememberLastNonNull(result?.takeIf { it !is BankCardOutcome.Read })
    val swap = ToolboxTheme.motion
    AnimatedContent(targetState = kind, transitionSpec = { swap.contentSwap() }, label = "bankcard-result") { shown ->
        SwapPane(ToolboxDimens.SectionGapCompact) {
            when (shown) {
                ResultKind.NONE -> MessageCard(stringResource(R.string.bankcard_empty), secondary = true)
                ResultKind.FAILED -> lastFailed?.let { MessageCard(failureText(it), secondary = false) }
                ResultKind.READ -> lastRead?.let { CardView(it.card) }
            }
        }
    }
}

/** [secondary] 为假时是没读成的原因，出现、换掉时读屏念出来。 */
@Composable
private fun MessageCard(text: String, secondary: Boolean) {
    val colors = ToolboxTheme.colors
    ControlCard(title = stringResource(R.string.bankcard_title)) {
        Text(
            text,
            style = ToolboxTheme.typography.note,
            color = if (secondary) colors.inkSecondary else colors.ink,
            modifier = if (secondary) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
private fun failureText(outcome: BankCardOutcome): String = when (outcome) {
    BankCardOutcome.NotCpuCard -> stringResource(R.string.bankcard_not_cpu)
    BankCardOutcome.NotPaymentCard -> stringResource(R.string.bankcard_not_payment)
    BankCardOutcome.ConnectFailed -> stringResource(R.string.bankcard_connect_failed)
    is BankCardOutcome.Failed -> {
        val step = stringResource(stepName(outcome.problem.step))
        val sw = outcome.problem.sw
        if (sw != null) stringResource(R.string.bankcard_failed_rejected, step, swHex(sw)) else stringResource(R.string.bankcard_failed_lost, step)
    }
    is BankCardOutcome.Read -> ""
}

@Composable
private fun CardView(card: EmvCard) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val primary = card.apps.firstOrNull()
    val rows = buildList {
        add(stringResource(R.string.bankcard_key_network) to stringResource(networkName(card.network)))
        add(stringResource(R.string.bankcard_key_app) to (primary?.label ?: missing))
        val last4 = card.panLast4
        val length = card.panLength
        add(
            stringResource(R.string.bankcard_key_pan) to
                if (last4 != null && length != null) stringResource(R.string.bankcard_pan_value, maskedPan(last4), length) else missing,
        )
        add(stringResource(R.string.bankcard_key_expiry) to (card.expiry?.let(::formatYearMonth) ?: missing))
        card.effective?.let { add(stringResource(R.string.bankcard_key_effective) to formatDay(it)) }
        card.issuerCountry?.let { code ->
            add(stringResource(R.string.bankcard_key_country) to (countryName(code)?.let { stringResource(it) } ?: countryCode(code)))
        }
        card.atc?.let { add(stringResource(R.string.bankcard_key_atc) to stringResource(R.string.bankcard_times, it)) }
        card.pinTries?.let { add(stringResource(R.string.bankcard_key_pin_tries) to stringResource(R.string.bankcard_times, it)) }
        card.cashBalanceMinor?.let { add(stringResource(R.string.bankcard_key_cash) to moneyText(formatMoney(it, 156))) }
    }
    FieldCard(stringResource(R.string.bankcard_title), rows)
    card.problem?.let { problem ->
        ControlCard {
            Text(
                problemText(problem),
                style = typography.note,
                color = colors.ink,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
    if (card.apps.size > 1) AppsCard(card.apps)
    LogCard(card)
}

@Composable
private fun problemText(problem: EmvProblem): String {
    val step = stringResource(stepName(problem.step))
    val sw = problem.sw
    return if (sw != null) stringResource(R.string.bankcard_problem_rejected, step, swHex(sw)) else stringResource(R.string.bankcard_problem_lost, step)
}

@Composable
private fun AppsCard(apps: List<EmvApp>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.bankcard_apps_title)) {
        apps.forEachIndexed { index, app ->
            if (index > 0) Separator()
            Column(
                Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val name = app.label ?: stringResource(networkName(networkOf(app.aidHex)))
                val kind = app.kind?.let { stringResource(appKindName(it)) }
                Text(if (kind != null) "$name · $kind" else name, style = typography.bodyStrong, color = colors.ink)
                Text(
                    stringResource(R.string.bankcard_app_aid, formatAid(app.aidHex)),
                    style = typography.numericCaption,
                    color = colors.inkSecondary,
                )
            }
        }
    }
}

@Composable
private fun LogCard(card: EmvCard) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val entries = card.log
    val trailing: (@Composable () -> Unit)? = if (entries.isEmpty()) {
        null
    } else {
        { Text(stringResource(R.string.bankcard_log_count, entries.size), style = typography.label, color = colors.inkSecondary) }
    }
    ControlCard(title = stringResource(R.string.bankcard_log_title), trailing = trailing) {
        when (card.logStatus) {
            LogStatus.NONE -> Text(stringResource(R.string.bankcard_log_none), style = typography.note, color = colors.inkSecondary)
            LogStatus.UNREADABLE -> Text(stringResource(R.string.bankcard_log_unreadable), style = typography.note, color = colors.ink)
            LogStatus.PARTIAL -> if (entries.isEmpty()) {
                Text(stringResource(R.string.bankcard_log_partial_none), style = typography.note, color = colors.ink)
            } else {
                Text(stringResource(R.string.bankcard_log_partial, entries.size), style = typography.note, color = colors.ink)
                Separator()
            }
            LogStatus.READ -> if (entries.isEmpty()) {
                Text(stringResource(R.string.bankcard_log_empty), style = typography.note, color = colors.inkSecondary)
            }
        }
        entries.forEachIndexed { index, entry ->
            if (index > 0) Separator()
            LogRow(entry)
        }
    }
}

@Composable
private fun LogRow(entry: EmvLogEntry) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val kind = entry.type?.let { type ->
        when (val k = txKind(type)) {
            TxKind.Purchase -> stringResource(R.string.bankcard_tx_purchase)
            TxKind.Cash -> stringResource(R.string.bankcard_tx_cash)
            TxKind.Refund -> stringResource(R.string.bankcard_tx_refund)
            is TxKind.Other -> stringResource(R.string.bankcard_tx_other, k.hex)
        }
    }
    val detail = listOfNotNull(kind, entry.merchant).joinToString(" · ")
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(entry.time?.let(::formatLogTime) ?: missing, style = typography.numericLabel, color = colors.ink)
            if (detail.isNotEmpty()) Text(detail, style = typography.label, color = colors.inkSecondary)
        }
        Text(
            entry.amountMinor?.let { moneyText(formatMoney(it, entry.currency)) } ?: missing,
            style = typography.readingInline,
            color = colors.ink,
        )
    }
}

@Composable
private fun moneyText(money: Money): String = when (val unit = money.unit) {
    MoneyUnit.Yuan -> stringResource(R.string.bankcard_amount_yuan, money.amount)
    is MoneyUnit.Code -> stringResource(R.string.bankcard_amount_code, money.amount, unit.code)
    is MoneyUnit.Unknown -> stringResource(R.string.bankcard_amount_unknown, money.amount, unit.numeric)
    MoneyUnit.None -> money.amount
}

// ── 预览 ──

@Composable
private fun BankCardPreviewFrame(state: BankCardUiState, availability: NfcAvailability = NfcAvailability.READY) {
    ToolboxTheme(reducedMotion = true) {
        BankCardScreen(state, availability, onBack = {}, onOpenSettings = {}, onToggleListening = {}, onClear = {})
    }
}

private val previewCard = EmvCard(
    network = CardNetwork.UNIONPAY,
    apps = listOf(
        EmvApp("A000000333010101", "UNIONPAY DEBIT", AppKind.DEBIT),
        EmvApp("A000000333010106", "UNIONPAY ECASH", AppKind.CASH),
    ),
    panLast4 = "1234",
    panLength = 19,
    expiry = YearMonth.of(2030, 8),
    effective = LocalDate.of(2020, 8, 1),
    issuerCountry = 156,
    atc = 37,
    pinTries = 3,
    cashBalanceMinor = 1234,
    log = listOf(
        EmvLogEntry(LocalDateTime.of(2024, 12, 1, 14, 30, 25), 1250, 156, 0x00, "COFFEE SHOP"),
        EmvLogEntry(LocalDateTime.of(2024, 11, 28, 9, 5, 0), 4999, 840, 0x20, null),
    ),
    logStatus = LogStatus.READ,
    problem = null,
)

@Preview(name = "等待贴卡", widthDp = 390, heightDp = 844)
@Composable
private fun BankCardWaitingPreview() = BankCardPreviewFrame(BankCardUiState())

@Preview(name = "读到 · 银联借记 + 两条记录", widthDp = 390, heightDp = 1500)
@Composable
private fun BankCardReadPreview() = BankCardPreviewFrame(BankCardUiState(result = BankCardOutcome.Read(previewCard)))

@Preview(name = "读到 · 没有日志 · 360 dp 大字", widthDp = 360, heightDp = 1400, fontScale = 1.3f)
@Composable
private fun BankCardNoLogPreview() = BankCardPreviewFrame(
    BankCardUiState(
        result = BankCardOutcome.Read(
            previewCard.copy(
                network = CardNetwork.VISA,
                apps = listOf(EmvApp("A0000000031010", "VISA CREDIT", null)),
                panLength = 16,
                effective = null,
                issuerCountry = 840,
                pinTries = null,
                cashBalanceMinor = null,
                log = emptyList(),
                logStatus = LogStatus.NONE,
                problem = EmvProblem(EmvStep.DATA, null),
            ),
        ),
    ),
)

@Preview(name = "不是银行卡", widthDp = 390, heightDp = 844)
@Composable
private fun BankCardNotPaymentPreview() = BankCardPreviewFrame(BankCardUiState(listening = false, result = BankCardOutcome.NotPaymentCard))

@Preview(name = "NFC 没开", widthDp = 390, heightDp = 844)
@Composable
private fun BankCardDisabledPreview() = BankCardPreviewFrame(BankCardUiState(), NfcAvailability.DISABLED)

@Preview(name = "本机没有 NFC", widthDp = 390, heightDp = 844)
@Composable
private fun BankCardUnsupportedPreview() = BankCardPreviewFrame(BankCardUiState(), NfcAvailability.UNSUPPORTED)
