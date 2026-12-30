package dev.toolbox.feature.nfc

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import dev.toolbox.core.nfc.NdefInfo
import dev.toolbox.core.nfc.NfcAvailability
import dev.toolbox.core.nfc.NfcTagSummary
import dev.toolbox.core.nfc.emv.AppKind
import dev.toolbox.core.nfc.emv.CardNetwork
import dev.toolbox.core.nfc.emv.EmvApp
import dev.toolbox.core.nfc.emv.EmvCard
import dev.toolbox.core.nfc.emv.EmvLogEntry
import dev.toolbox.core.nfc.emv.LogStatus
import dev.toolbox.core.nfc.transit.TransitCard
import dev.toolbox.core.nfc.transit.TransitGap
import dev.toolbox.core.nfc.transit.TransitPart
import dev.toolbox.core.nfc.transit.TransitScheme
import dev.toolbox.core.nfc.transit.TransitTransaction
import dev.toolbox.core.nfc.uriRecord
import dev.toolbox.ui.theme.ToolboxTheme
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

@Composable
private fun NfcPreviewFrame(
    state: NfcUiState = NfcUiState(),
    content: TagContentState = TagContentState(),
    availability: NfcAvailability = NfcAvailability.READY,
    canEmulate: Boolean = true,
) = ToolboxTheme(reducedMotion = true) { NfcScreen(state, content, availability, canEmulate, NfcActions()) }

private val previewTag = NfcTagSummary(
    uidHex = "04:A2:3F:1A:6C:80:00",
    techs = listOf("NfcA", "MifareUltralight", "Ndef"),
    typeLabel = "NTAG213",
    atqaHex = "4400",
    sakHex = "00",
    maxTransceiveLength = 253,
    mifareClassic = null,
    ultralight = null,
    ndef = NdefInfo("org.nfcforum.ndef.type2", 137, isWritable = true, canMakeReadOnly = true, message = listOf(uriRecord("https://example.com"))),
)

private fun tagRead(summary: NfcTagSummary = previewTag, chip: ChipFacts? = null) =
    ReadOutcome.Tag(tagFacts(summary), summary.ndef?.message.orEmpty(), chip)

private fun content(kind: ContentKind, inputs: ContentInputs) = TagContentState(kind, inputs, contentDraft(kind, inputs))

private val previewUri = content(ContentKind.URI, ContentInputs(uri = "example.com"))

private val previewTransitCard = TransitCard(
    scheme = TransitScheme.T_UNION,
    cardNumber = "3100000000000000001",
    balanceMinor = 2350,
    validFrom = LocalDate.of(2024, 2, 29),
    validUntil = LocalDate.of(2034, 2, 28),
    transactions = listOf(
        TransitTransaction(LocalDateTime.of(2026, 12, 29, 14, 17), 200, TransitTransaction.Kind.PURCHASE, "000000000001"),
        TransitTransaction(LocalDateTime.of(2026, 12, 28, 9, 2), 200, TransitTransaction.Kind.PURCHASE, "000000000001"),
        TransitTransaction(LocalDateTime.of(2026, 12, 1, 9, 30), 5000, TransitTransaction.Kind.RECHARGE, null),
    ),
)

private val previewBankCard = EmvCard(
    network = CardNetwork.UNIONPAY,
    apps = listOf(EmvApp("A000000333010101", "UNIONPAY DEBIT", AppKind.DEBIT)),
    panLast4 = "1234",
    panLength = 19,
    expiry = YearMonth.of(2032, 8),
    effective = null,
    issuerCountry = 156,
    atc = 38,
    pinTries = 3,
    cashBalanceMinor = null,
    log = listOf(EmvLogEntry(LocalDateTime.of(2024, 12, 1, 14, 30, 25), 1250, 156, 0, "COFFEE SHOP")),
    logStatus = LogStatus.READ,
    problem = null,
)

@Preview(name = "等待贴卡", widthDp = 390, heightDp = 844)
@Composable
private fun NfcWaitingPreview() = NfcPreviewFrame()

@Preview(name = "读到标签", widthDp = 390, heightDp = 1500)
@Composable
private fun NfcTagPreview() = NfcPreviewFrame(NfcUiState(read = tagRead(chip = chipFacts(previewNtag213Inspection()))))

@Preview(name = "长型号、没读完 · 360 dp 大字", widthDp = 360, heightDp = 1200, fontScale = 1.3f)
@Composable
private fun NfcIncompletePreview() = NfcPreviewFrame(
    NfcUiState(read = tagRead(previewTag.copy(typeLabel = "MIFARE Ultralight EV1 (128 B)", ndef = previewTag.ndef?.copy(message = null)))),
)

@Preview(name = "交通卡", widthDp = 390, heightDp = 1200)
@Composable
private fun NfcTransitPreview() =
    NfcPreviewFrame(NfcUiState(read = ReadOutcome.Transit(TransitOutcome.Cards(listOf(previewTransitCard)))))

@Preview(name = "交通卡 · 两个应用、记录没读全", widthDp = 390, heightDp = 1500)
@Composable
private fun NfcTransitTwoPreview() = NfcPreviewFrame(
    NfcUiState(
        read = ReadOutcome.Transit(
            TransitOutcome.Cards(
                listOf(
                    previewTransitCard,
                    previewTransitCard.copy(
                        scheme = TransitScheme.SHENZHEN,
                        transactions = previewTransitCard.transactions.take(1),
                        gaps = listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6A82, read = 1)),
                    ),
                ),
            ),
        ),
    ),
)

@Preview(name = "认出银行卡", widthDp = 390, heightDp = 844)
@Composable
private fun NfcBankFoundPreview() = NfcPreviewFrame(NfcUiState(read = ReadOutcome.BankFound))

@Preview(name = "银行卡", widthDp = 390, heightDp = 1200)
@Composable
private fun NfcBankPreview() = NfcPreviewFrame(NfcUiState(read = ReadOutcome.Bank(BankCardOutcome.Read(previewBankCard))))

@Preview(name = "写入", widthDp = 390, heightDp = 844)
@Composable
private fun NfcWritePreview() = NfcPreviewFrame(NfcUiState(mode = NfcMode.WRITE), previewUri)

@Preview(name = "写入 · 等标签", widthDp = 390, heightDp = 844)
@Composable
private fun NfcWriteArmedPreview() = NfcPreviewFrame(NfcUiState(mode = NfcMode.WRITE, armed = TagJob.WRITE), previewUri)

@Preview(name = "写入 · 内容太大", widthDp = 390, heightDp = 1000)
@Composable
private fun NfcWriteTooLargePreview() = NfcPreviewFrame(
    NfcUiState(mode = NfcMode.WRITE, done = JobOutcome(TagJob.WRITE, JobProblem.TooLarge(180, 137)), lastCapacity = 10),
    content(ContentKind.CONTACT, ContentInputs(name = "张三", phone = "10086")),
)

@Preview(name = "模拟 · Wi-Fi", widthDp = 390, heightDp = 1000)
@Composable
private fun NfcEmulatePreview() =
    NfcPreviewFrame(NfcUiState(mode = NfcMode.EMULATE), content(ContentKind.WIFI, ContentInputs(ssid = "Home", password = "password1")))

@Preview(name = "模拟中", widthDp = 390, heightDp = 1000)
@Composable
private fun NfcEmulatingPreview() =
    NfcPreviewFrame(NfcUiState(mode = NfcMode.EMULATE), previewUri.copy(emulating = true, preferred = false, reads = 2))

@Preview(name = "NFC 没开", widthDp = 390, heightDp = 844)
@Composable
private fun NfcDisabledPreview() = NfcPreviewFrame(availability = NfcAvailability.DISABLED)

@Preview(name = "管理标签", widthDp = 390, heightDp = 844)
@Composable
private fun NfcManagePreview() = ToolboxTheme(reducedMotion = true) {
    ManageSheet(visible = true, tag = tagRead(chip = chipFacts(previewNtag213Inspection())), actions = NfcActions(), openedAt = 1, onDismiss = {})
}

@Preview(name = "芯片细节", widthDp = 390, heightDp = 1200, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun NfcChipDetailsPreview() = ToolboxTheme(reducedMotion = true) {
    ChipDetails(tagFacts(previewTag), chipFacts(previewNtag213Inspection()))
}
