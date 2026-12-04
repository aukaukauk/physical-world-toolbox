package dev.toolbox.feature.nfc

import dev.toolbox.core.nfc.MifareClassicInfo
import dev.toolbox.core.nfc.NdefInfo
import dev.toolbox.core.nfc.NdefRecordData
import dev.toolbox.core.nfc.NdefWriteResult
import dev.toolbox.core.nfc.NfcTagSummary
import dev.toolbox.core.nfc.UltralightInfo
import dev.toolbox.core.nfc.textRecord
import dev.toolbox.core.nfc.uriRecord
import dev.toolbox.core.nfc.transit.TransitTransaction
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

    @Test fun yuanUsesTwoDecimalsAndTrueMinus() {
        assertEquals("27.55", formatYuan(2755))
        assertEquals("0.05", formatYuan(5))
        assertEquals("0.00", formatYuan(0))
        assertEquals("−3.00", formatYuan(-300))
        assertEquals("42949672.95", formatYuan(4294967295))
    }

    @Test fun transactionAmountsAreSignedByKind() {
        fun tx(kind: TransitTransaction.Kind) = TransitTransaction(null, 200, kind, null)
        assertEquals("−2.00", formatTransactionAmount(tx(TransitTransaction.Kind.PURCHASE)))
        assertEquals("+2.00", formatTransactionAmount(tx(TransitTransaction.Kind.RECHARGE)))
        assertEquals("2.00", formatTransactionAmount(tx(TransitTransaction.Kind.OTHER)))
    }

    @Test fun cardNumberAndDatesFormat() {
        assertEquals("3100 0000 0000 0000 001", formatCardNumber("3100000000000000001"))
        assertEquals("2034-02-28", formatDate(LocalDate.of(2034, 2, 28)))
        assertNull(formatDate(null))
        assertEquals("2024-12-01 09:05", formatDateTime(LocalDateTime.of(2024, 12, 1, 9, 5, 59)))
        assertNull(formatDateTime(null))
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
        assertEquals(HapticKind.REJECT, NfcUiState(transit = TransitOutcome.NotTransit).outcomeHaptic(NfcMode.TRANSIT))
        assertEquals(HapticKind.REJECT, NfcUiState(transit = TransitOutcome.ConnectFailed).outcomeHaptic(NfcMode.TRANSIT))
        assertNull(NfcUiState().outcomeHaptic(NfcMode.TRANSIT))
        // 只看发起这次处理的页签的结果，别的页签留着的旧结果不算
        assertNull(NfcUiState(read = ReadOutcome.Failed).outcomeHaptic(NfcMode.TRANSIT))
    }
}
