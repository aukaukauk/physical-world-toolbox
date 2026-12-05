package dev.toolbox.feature.nfc

import dev.toolbox.core.nfc.MifareClassicInfo
import dev.toolbox.core.nfc.NdefInfo
import dev.toolbox.core.nfc.NdefRecordData
import dev.toolbox.core.nfc.NdefWriteResult
import dev.toolbox.core.nfc.NfcTagSummary
import dev.toolbox.core.nfc.UltralightInfo
import dev.toolbox.core.nfc.textRecord
import dev.toolbox.core.nfc.uriRecord
import dev.toolbox.core.nfc.transit.TransitCard
import dev.toolbox.core.nfc.transit.TransitCurrency
import dev.toolbox.core.nfc.transit.TransitFact
import dev.toolbox.core.nfc.transit.TransitFactKey
import dev.toolbox.core.nfc.transit.TransitFactValue
import dev.toolbox.core.nfc.transit.TransitGap
import dev.toolbox.core.nfc.transit.TransitPart
import dev.toolbox.core.nfc.transit.TransitScheme
import dev.toolbox.core.nfc.transit.TransitTransaction
import dev.toolbox.core.nfc.transit.TransitYearlessTime
import dev.toolbox.ui.haptics.HapticKind
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NfcModelsTest {
    private fun summary(ndef: NdefInfo?, techs: List<String> = listOf("NfcA", "MifareUltralight", "Ndef")) = NfcTagSummary(
        uidHex = "04:A2:3F",
        techs = techs,
        typeLabel = "NTAG215",
        atqaHex = "4400",
        sakHex = "00",
        maxTransceiveLength = 253,
        mifareClassic = null,
        ultralight = UltralightInfo("NTAG215", "0004040201001103"),
        ndef = ndef,
    )

    @Test fun ndefTagShowsCapacityUsedBytesAndRecords() {
        val records = listOf(uriRecord("https://example.com"))
        val f = tagFacts(summary(NdefInfo("org.nfcforum.ndef.type2", 492, true, false, records)))
        assertEquals("NFC Forum Type 2", f.ndefType)
        assertEquals(492, f.capacity)
        // 头 1 + 类型长 1 + 载荷长 1 + 类型 1 + 载荷（前缀码 1 + "example.com" 11）
        assertEquals(16, f.usedBytes)
        assertEquals(true, f.writable)
        assertEquals(false, f.canLock)
        assertEquals("4400 / 00", f.atqaSak)
        assertEquals("00 04 04 02 01 00 11 03", f.versionHex)
        assertEquals(listOf(RecordRow(RecordKind.URI, null, "https://example.com", hex = false)), f.records)
        assertFalse(f.ndefIncomplete)
        assertFalse(f.hasIsoDep)
    }

    @Test fun emptyNdefMessageIsZeroBytesNotIncomplete() {
        val f = tagFacts(summary(NdefInfo("org.nfcforum.ndef.type2", 137, true, null, emptyList())))
        assertEquals(0, f.usedBytes)
        assertEquals(emptyList<RecordRow>(), f.records)
        assertFalse(f.ndefIncomplete)
    }

    @Test fun messageLostMidReadIsMarkedIncomplete() {
        val f = tagFacts(summary(NdefInfo("org.nfcforum.ndef.type2", 137, true, null, null)))
        assertTrue(f.ndefIncomplete)
        assertNull(f.records)
        assertNull(f.usedBytes)
        assertEquals(137, f.capacity)
    }

    @Test fun nonNdefTagHasNoNdefFieldsAndDetectsIsoDep() {
        val f = tagFacts(summary(null, techs = listOf("IsoDep", "NfcA")).copy(sakHex = null, ultralight = null))
        assertNull(f.ndefType)
        assertNull(f.capacity)
        assertNull(f.records)
        assertFalse(f.ndefIncomplete)
        assertTrue(f.hasIsoDep)
        assertEquals("4400", f.atqaSak)
        assertNull(f.versionHex)
    }

    @Test fun classicInfoIsPassedThrough() {
        val info = MifareClassicInfo(16, 64, 1024)
        assertEquals(info, tagFacts(summary(null).copy(mifareClassic = info)).classic)
    }

    @Test fun unknownNdefTypeIsShownVerbatim() {
        assertEquals("MIFARE Classic", ndefTypeLabel("com.nxp.ndef.mifareclassic"))
        assertEquals("vendor.custom", ndefTypeLabel("vendor.custom"))
    }

    @Test fun recordsAreShownByContentType() {
        assertEquals(RecordRow(RecordKind.TEXT, "zh", "你好", hex = false), recordRow(textRecord("你好")))
        val mime = NdefRecordData(2, "text/plain".toByteArray(), byteArrayOf(), "hi".toByteArray())
        assertEquals(RecordRow(RecordKind.MIME, "text/plain", "hi", hex = false), recordRow(mime))
        val binary = NdefRecordData(2, "image/png".toByteArray(), byteArrayOf(), byteArrayOf(0x89.toByte(), 0x50))
        assertEquals(RecordRow(RecordKind.MIME, "image/png", "89 50", hex = true), recordRow(binary))
        val app = NdefRecordData(4, "android.com:pkg".toByteArray(), byteArrayOf(), "dev.toolbox".toByteArray())
        assertEquals(RecordRow(RecordKind.ANDROID_APP, null, "dev.toolbox", hex = false), recordRow(app))
        val ext = NdefRecordData(4, "example.com:t".toByteArray(), byteArrayOf(), byteArrayOf(1, 2))
        assertEquals(RecordRow(RecordKind.EXTERNAL, "example.com:t", "01 02", hex = true), recordRow(ext))
    }

    @Test fun unknownAndEmptyRecordsFallBackToHex() {
        val unknown = NdefRecordData(5, byteArrayOf(), byteArrayOf(), byteArrayOf(0x0a, 0xff.toByte()))
        assertEquals(RecordRow(RecordKind.UNKNOWN, "TNF 5", "0A FF", hex = true), recordRow(unknown))
        // 损坏的文本记录（语言长度超过载荷）不猜内容，给十六进制
        val broken = NdefRecordData(1, byteArrayOf(0x54), byteArrayOf(), byteArrayOf(0x3f))
        assertEquals(RecordRow(RecordKind.UNKNOWN, "TNF 1 · 54", "3F", hex = true), recordRow(broken))
        assertEquals(RecordKind.EMPTY, recordRow(NdefRecordData(0, byteArrayOf(), byteArrayOf(), byteArrayOf())).kind)
    }

    @Test fun hexPreviewTruncatesLongPayloads() {
        assertEquals("", hexPreview(byteArrayOf()))
        assertEquals("00 01 02 …", hexPreview(byteArrayOf(0, 1, 2, 3), max = 3))
    }

    @Test fun uriInputGetsHttpsWhenSchemeIsMissing() {
        assertEquals("https://example.com", normalizeUri("  example.com "))
        assertEquals("http://a.b/c", normalizeUri("http://a.b/c"))
        assertEquals("tel:10086", normalizeUri("tel:10086"))
        assertEquals("MAILTO:a@b.c", normalizeUri("MAILTO:a@b.c"))
        assertNull(normalizeUri("   "))
    }

    @Test fun writeDraftReportsEncodedSize() {
        assertEquals(WriteDraft.Empty, writeDraft(WriteKind.TEXT, "  "))
        assertEquals(WriteDraft.Empty, writeDraft(WriteKind.URI, ""))
        val text = writeDraft(WriteKind.TEXT, "hi") as WriteDraft.Ready
        // 头 4 字节 + 状态字节 1 + "zh" 2 + "hi" 2
        assertEquals(9, text.sizeBytes)
        assertEquals(listOf(textRecord("hi")), text.records)
        val uri = writeDraft(WriteKind.URI, "example.com") as WriteDraft.Ready
        assertEquals("https://example.com", uri.normalized)
        assertEquals(16, uri.sizeBytes)
        assertEquals(WriteDraft.InvalidUri, writeDraft(WriteKind.URI, "a b"))
    }

    @Test fun moneyUsesTheCurrencyDecimalsAndTrueMinus() {
        val cny = TransitCurrency.CNY
        assertEquals("27.55", formatMoney(2755, cny))
        assertEquals("0.05", formatMoney(5, cny))
        assertEquals("0.00", formatMoney(0, cny))
        assertEquals("−3.00", formatMoney(-300, cny))
        assertEquals("42949672.95", formatMoney(4294967295, cny))
        assertEquals("−92233720368547758.08", formatMoney(Long.MIN_VALUE, cny))
    }

    @Test fun transactionAmountsAreSignedByKind() {
        fun tx(kind: TransitTransaction.Kind, amount: Long? = 200) = TransitTransaction(null, amount, kind, null)
        val cny = TransitCurrency.CNY
        assertEquals("−2.00", formatTransactionAmount(tx(TransitTransaction.Kind.PURCHASE), cny))
        assertEquals("+2.00", formatTransactionAmount(tx(TransitTransaction.Kind.RECHARGE), cny))
        assertEquals("2.00", formatTransactionAmount(tx(TransitTransaction.Kind.OTHER), cny))
        for (kind in TransitTransaction.Kind.entries) assertNull(formatTransactionAmount(tx(kind, amount = null), cny))
    }

    @Test fun cardNumberAndDatesFormat() {
        assertEquals("3100 0000 0000 0000 001", formatCardNumber("3100000000000000001"))
        assertNull(formatCardNumber(null))
        assertEquals("2034-02-28", formatDate(LocalDate.of(2034, 2, 28)))
        assertNull(formatDate(null))
        assertEquals("2024-12-01 09:05", formatDateTime(LocalDateTime.of(2024, 12, 1, 9, 5, 59)))
        assertNull(formatDateTime(null))
    }

    @Test fun transactionTimeFallsBackFromTimeToDate() {
        val tx = TransitTransaction(LocalDateTime.of(2024, 12, 1, 9, 5), 1, TransitTransaction.Kind.OTHER, null)
        assertEquals("2024-12-01 09:05", transitWhen(tx))
        // 有时间就不看日期
        assertEquals("2024-12-01 09:05", transitWhen(tx.copy(date = LocalDate.of(2023, 1, 1))))
        assertEquals("2024-11-30", transitWhen(tx.copy(time = null, date = LocalDate.of(2024, 11, 30))))
        assertNull(transitWhen(tx.copy(time = null)))
    }

    @Test
    fun `a record without a year shows month, day and time only`() {
        val yearless = TransitTransaction(null, 200, TransitTransaction.Kind.PURCHASE, null, yearless = TransitYearlessTime(12, 5, 14, 17))
        assertEquals("12-05 14:17", transitWhen(yearless))
        assertEquals("01-02 03:04", transitWhen(yearless.copy(yearless = TransitYearlessTime(1, 2, 3, 4))))
        // 有完整时间或日期时不看它
        assertEquals("2024-12-01 09:05", transitWhen(yearless.copy(time = LocalDateTime.of(2024, 12, 1, 9, 5))))
        assertEquals("2024-11-30", transitWhen(yearless.copy(date = LocalDate.of(2024, 11, 30))))
    }

    @Test
    fun `field rows follow the scheme and the facts that were read`() {
        val tUnion = TransitCard(TransitScheme.T_UNION, null, null, null, null, emptyList())
        // 卡号、有效期是这种卡本来就有的：没读到也画（写「—」）
        assertEquals(listOf(TransitRow.CardNumber, TransitRow.Validity), tUnion.fieldRows())

        val city = TransitFact(TransitFactKey.CITY_CODE, TransitFactValue.Code("7100"))
        val serial = TransitFact(TransitFactKey.SERIAL_RAW, TransitFactValue.Code("7100000100123456"))
        val cityUnion = TransitCard(TransitScheme.CITY_UNION, null, 1400, null, null, emptyList(), facts = listOf(city, serial))
        // 没有卡号一行；城市代码、应用序列号在有效期之前，按读卡器给的顺序
        assertEquals(
            listOf(TransitRow.Fact(city), TransitRow.Fact(serial), TransitRow.Validity),
            cityUnion.fieldRows(),
        )
        // 特有的行只画读到了的
        assertEquals(listOf(TransitRow.Validity), cityUnion.copy(facts = emptyList()).fieldRows())
    }

    @Test
    fun `Wuhan has no card number row and Lingnan has one`() {
        val wuhan = TransitCard(TransitScheme.WUHAN, null, 3120, null, null, emptyList())
        assertEquals(listOf(TransitRow.Validity), wuhan.fieldRows())
        val lingnan = TransitCard(TransitScheme.LINGNAN, null, 2000, null, LocalDate.of(2030, 12, 31), emptyList())
        assertEquals(listOf(TransitRow.CardNumber, TransitRow.Validity), lingnan.fieldRows())
    }

    @Test fun transitPhaseCoversEveryState() {
        val card = TransitCard(TransitScheme.T_UNION, "3100000000000000001", 2755, null, null, emptyList())
        val partial = card.copy(gaps = listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, read = 3)))
        val gap = TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6985)
        fun phase(transit: TransitOutcome?, listening: Boolean = true, busy: NfcMode? = null) =
            NfcUiState(mode = NfcMode.TRANSIT, listening = listening, busy = busy, transit = transit).transitPhase()

        assertEquals(TransitPhase.WAITING, phase(null))
        assertEquals(TransitPhase.PAUSED, phase(null, listening = false))
        assertEquals(TransitPhase.READING, phase(null, busy = NfcMode.TRANSIT))
        // 读卡中看的是 busy，不管上一次的结果
        assertEquals(TransitPhase.READING, phase(TransitOutcome.NotTransit, busy = NfcMode.TRANSIT))
        assertEquals(TransitPhase.CARD, phase(TransitOutcome.Cards(listOf(card))))
        assertEquals(TransitPhase.CARD_PARTIAL, phase(TransitOutcome.Cards(listOf(card, partial))))
        assertEquals(TransitPhase.NOT_TRANSIT, phase(TransitOutcome.NotTransit))
        assertEquals(TransitPhase.NO_TECH, phase(TransitOutcome.NoTech))
        assertEquals(TransitPhase.NO_CONNECTION, phase(TransitOutcome.ConnectFailed))
        assertEquals(TransitPhase.INTERRUPTED, phase(TransitOutcome.Interrupted(TransitScheme.T_UNION)))
        assertEquals(TransitPhase.INTERRUPTED, phase(TransitOutcome.Interrupted(null)))
        assertEquals(TransitPhase.FAILED, phase(TransitOutcome.Failed(TransitScheme.T_UNION, gap)))
        // 暂停了，上一次的结果照常显示
        assertEquals(TransitPhase.NOT_TRANSIT, phase(TransitOutcome.NotTransit, listening = false))
    }

    @Test
    fun `failure before the application is selected does not claim the card was recognised`() {
        assertFalse(TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.REFUSED, sw = 0x6985).cardRecognised())
        assertFalse(TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.MALFORMED).cardRecognised())
        assertTrue(TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6985).cardRecognised())
        assertTrue(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED).cardRecognised())
    }

    @Test
    fun `outcome haptic stays silent for a tag that was read`() {
        // 贴上标签的那一下系统已经振过，读出来了不再叠一次
        val read = NfcUiState(read = ReadOutcome.Read(tagFacts(summary(ndef = null))))
        assertNull(read.outcomeHaptic(NfcMode.READ))
        assertEquals(HapticKind.REJECT, NfcUiState(read = ReadOutcome.Failed).outcomeHaptic(NfcMode.READ))
        assertNull(NfcUiState().outcomeHaptic(NfcMode.READ))
    }

    @Test
    fun `outcome haptic confirms a write only when it was not read back wrong`() {
        fun write(result: NdefWriteResult, verified: Boolean? = null) =
            NfcUiState(write = WriteOutcome(result, verified)).outcomeHaptic(NfcMode.WRITE)
        assertEquals(HapticKind.CONFIRM, write(NdefWriteResult.Written, verified = true))
        assertEquals(HapticKind.CONFIRM, write(NdefWriteResult.Written, verified = null))
        assertEquals(HapticKind.REJECT, write(NdefWriteResult.Written, verified = false))
        assertEquals(HapticKind.REJECT, write(NdefWriteResult.ReadOnly))
        assertEquals(HapticKind.REJECT, write(NdefWriteResult.TooLarge(needed = 200, capacity = 137)))
        assertEquals(HapticKind.REJECT, write(NdefWriteResult.Failed("io")))
        assertNull(NfcUiState().outcomeHaptic(NfcMode.WRITE))
    }

    @Test
    fun `outcome haptic rejects a card that is not a readable transit card`() {
        val gap = TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6985)
        for (outcome in listOf(
            TransitOutcome.NotTransit,
            TransitOutcome.NoTech,
            TransitOutcome.ConnectFailed,
            TransitOutcome.Interrupted(null),
            TransitOutcome.Failed(TransitScheme.T_UNION, gap),
        )) {
            assertEquals(outcome.toString(), HapticKind.REJECT, NfcUiState(transit = outcome).outcomeHaptic(NfcMode.TRANSIT))
        }
        // 读到的卡哪怕有缺口也不振
        val card = TransitCard(TransitScheme.T_UNION, null, null, null, null, emptyList(), gaps = listOf(gap))
        assertNull(NfcUiState(transit = TransitOutcome.Cards(listOf(card))).outcomeHaptic(NfcMode.TRANSIT))
        assertNull(NfcUiState().outcomeHaptic(NfcMode.TRANSIT))
        // 只看发起这次处理的页签的结果，别的页签留着的旧结果不算
        assertNull(NfcUiState(read = ReadOutcome.Failed).outcomeHaptic(NfcMode.TRANSIT))
    }
}
