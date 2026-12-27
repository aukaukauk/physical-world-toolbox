package dev.toolbox.feature.bankcard

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
import dev.toolbox.feature.nfc.TagRing
import dev.toolbox.feature.nfc.rememberNfcReading
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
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

/**
 * 银行卡页（无状态）：分类色读数区（等卡时是贴卡圆环，读到以后是卡号后四位，没读成是一句原因）
 * + 读数格 + 卡里的应用 + 交易记录 + 底部按钮。用法和限制在说明卡里。
 */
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
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.bankcard_info_usage)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.bankcard_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.bankcard_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.bankcard_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.bankcard_info_limit)),
                ),
            )
        },
    ) {
        val result = state.result
        // 只按种类换：换了一张卡、卡号变了不触发过渡。正在读下一张时先回到圆环
        val panel = when {
            availability == NfcAvailability.UNSUPPORTED -> CardPanel.UNSUPPORTED
            availability == NfcAvailability.DISABLED -> CardPanel.DISABLED
            state.busy || result == null -> CardPanel.RING
            result is BankCardOutcome.Read -> CardPanel.READ
            else -> CardPanel.FAILED
        }
        // 退出的过渡期间 result 已经换了，退出的那一份画最后一次的
        val lastRead = rememberLastNonNull(result as? BankCardOutcome.Read)
        val lastFailed = rememberLastNonNull(result?.takeIf { it !is BankCardOutcome.Read })
        PanelSwap(target = panel, key = { it }) { shown ->
            when (shown) {
                CardPanel.UNSUPPORTED -> MessagePanel(stringResource(R.string.bankcard_unsupported_text))
                CardPanel.DISABLED -> MessagePanel(stringResource(R.string.bankcard_disabled_text))
                CardPanel.RING -> RingPanel(state)
                CardPanel.READ -> lastRead?.let { NumberPanel(it.card) }
                CardPanel.FAILED -> lastFailed?.let { MessagePanel(failureText(it), announce = true) }
            }
        }
        if (availability != NfcAvailability.READY) return@ToolScaffold

        // 读到的卡留在下面，直到清除或读到下一张；没读到卡时下面什么也不放
        val swap = ToolboxTheme.motion
        AnimatedContent(targetState = result is BankCardOutcome.Read, transitionSpec = { swap.contentSwap() }, label = "bankcard-result") { shown ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                if (shown) lastRead?.let { CardView(it.card) }
            }
        }
    }
}

/** 主读数区放什么。 */
private enum class CardPanel { UNSUPPORTED, DISABLED, RING, READ, FAILED }

/** 圆环和卡号至少占这么高，读数区在等卡、读到卡之间不变矮。 */
private val PanelContentHeight = 120.dp

/** 一句话：本机没有 NFC、NFC 没开，或这张卡没读成的原因。[announce] 为真时出现、换掉都让读屏念出来。 */
@Composable
private fun MessagePanel(text: String, announce: Boolean = false) {
    val category = Category.WIRELESS.color
    InstrumentPanel(containerColor = category.container) {
        Text(
            text,
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = if (announce) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
        )
    }
}

/**
 * 等卡：贴卡圆环，在等时起伏，暂停、正在读时静止。在等、暂停还是正在读只给读屏；
 * 结果是读卡线程上异步出来的，从「正在读取」变回「等待」时读屏念出来，用户知道读完了、可以拿开。
 */
@Composable
private fun RingPanel(state: BankCardUiState) {
    val category = Category.WIRELESS.color
    val status = stringResource(
        when {
            state.busy -> R.string.bankcard_status_reading
            state.listening -> R.string.bankcard_status_waiting
            else -> R.string.bankcard_status_paused
        },
    )
    InstrumentPanel(containerColor = category.container) {
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = PanelContentHeight)
                .semantics {
                    contentDescription = status
                    liveRegion = LiveRegionMode.Polite
                },
            contentAlignment = Alignment.Center,
        ) {
            TagRing(waiting = !state.busy && state.listening)
        }
    }
}

/** 读到了：卡号后四位，没读到卡号时是「—」。 */
@Composable
private fun NumberPanel(card: EmvCard) {
    val category = Category.WIRELESS.color
    val last4 = card.panLast4
    val description = if (last4 != null) stringResource(R.string.bankcard_pan_description, last4) else stringResource(R.string.bankcard_pan_missing)
    InstrumentPanel(containerColor = category.container) {
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = PanelContentHeight),
            contentAlignment = Alignment.CenterStart,
        ) {
            HeroReading(
                value = last4?.let(::maskedPan) ?: stringResource(R.string.value_missing),
                unit = null,
                style = ToolboxTheme.typography.readingPanelCompact,
                modifier = Modifier.clearAndSetSemantics {
                    contentDescription = description
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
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

/** 读到的卡：两排读数格、读到一半停下的原因、卡里的应用、交易记录。 */
@Composable
private fun CardView(card: EmvCard) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val country = card.issuerCountry
    val countryText = country?.let { code -> countryName(code)?.let { stringResource(it) } }
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.bankcard_key_network),
            value = stringResource(networkName(card.network)),
            size = ReadingCardSize.Small,
            numeric = false,
        )
        ReadingCard(
            label = stringResource(R.string.bankcard_key_country),
            value = countryText ?: country?.let(::countryCode) ?: missing,
            size = ReadingCardSize.Small,
            // 认得的写名字，不认得的写三位数字码
            numeric = countryText == null,
        )
    }
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.bankcard_key_expiry),
            value = card.expiry?.let(::formatYearMonth) ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.bankcard_key_atc),
            value = card.atc?.let { stringResource(R.string.bankcard_times, it) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.bankcard_key_pin_tries),
            value = card.pinTries?.let { stringResource(R.string.bankcard_times, it) } ?: missing,
            size = ReadingCardSize.Small,
        )
    }
    // 电子现金只有少数老卡有，有才多一格
    card.cashBalanceMinor?.let {
        ReadingCard(
            label = stringResource(R.string.bankcard_key_cash),
            value = moneyText(formatMoney(it, 156)),
            modifier = Modifier.fillMaxWidth(),
            size = ReadingCardSize.Small,
        )
    }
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
    if (card.apps.isNotEmpty()) AppsCard(card.apps)
    LogCard(card)
}

@Composable
private fun problemText(problem: EmvProblem): String {
    val step = stringResource(stepName(problem.step))
    val sw = problem.sw
    return if (sw != null) stringResource(R.string.bankcard_problem_rejected, step, swHex(sw)) else stringResource(R.string.bankcard_problem_lost, step)
}

/** 卡里的应用：名字 · 种类，下面是应用标识。不带标题。 */
@Composable
private fun AppsCard(apps: List<EmvApp>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard {
        apps.forEachIndexed { index, app ->
            if (index > 0) RowDivider()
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

/** 交易记录，不带标题。卡里没有日志、日志是空的时不显示；读不出来、没读全时先写一句。 */
@Composable
private fun LogCard(card: EmvCard) {
    val entries = card.log
    val warning = when (card.logStatus) {
        LogStatus.NONE, LogStatus.READ -> null
        LogStatus.UNREADABLE -> stringResource(R.string.bankcard_log_unreadable)
        LogStatus.PARTIAL -> if (entries.isEmpty()) {
            stringResource(R.string.bankcard_log_partial_none)
        } else {
            stringResource(R.string.bankcard_log_partial, entries.size)
        }
    }
    if (warning == null && entries.isEmpty()) return
    ControlCard {
        if (warning != null) {
            Text(warning, style = ToolboxTheme.typography.note, color = ToolboxTheme.colors.ink)
            if (entries.isNotEmpty()) RowDivider()
        }
        entries.forEachIndexed { index, entry ->
            if (index > 0) RowDivider()
            LogRow(entry)
        }
    }
}

/** 行间的 2 dp 底色条。 */
@Composable
private fun RowDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(ToolboxTheme.colors.background),
    )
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

@Preview(name = "读到 · 银联借记 + 两条记录", widthDp = 390, heightDp = 1200)
@Composable
private fun BankCardReadPreview() = BankCardPreviewFrame(BankCardUiState(result = BankCardOutcome.Read(previewCard)))

@Preview(name = "读到 · 日志没读全 · 360 dp 大字", widthDp = 360, heightDp = 1400, fontScale = 1.3f)
@Composable
private fun BankCardPartialLogPreview() = BankCardPreviewFrame(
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
                log = listOf(previewCard.log.first()),
                logStatus = LogStatus.PARTIAL,
                problem = EmvProblem(EmvStep.DATA, null),
            ),
        ),
    ),
)

@Preview(name = "正在读取", widthDp = 390, heightDp = 844)
@Composable
private fun BankCardBusyPreview() = BankCardPreviewFrame(BankCardUiState(busy = true))

@Preview(name = "不是银行卡", widthDp = 390, heightDp = 844)
@Composable
private fun BankCardNotPaymentPreview() = BankCardPreviewFrame(BankCardUiState(listening = false, result = BankCardOutcome.NotPaymentCard))

@Preview(name = "NFC 没开", widthDp = 390, heightDp = 844)
@Composable
private fun BankCardDisabledPreview() = BankCardPreviewFrame(BankCardUiState(), NfcAvailability.DISABLED)

@Preview(name = "本机没有 NFC", widthDp = 390, heightDp = 844)
@Composable
private fun BankCardUnsupportedPreview() = BankCardPreviewFrame(BankCardUiState(), NfcAvailability.UNSUPPORTED)
