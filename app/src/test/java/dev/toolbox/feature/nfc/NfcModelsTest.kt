package dev.toolbox.feature.nfc

import dev.toolbox.R
import dev.toolbox.core.nfc.MifareClassicInfo
import dev.toolbox.core.nfc.NdefInfo
import dev.toolbox.core.nfc.NdefRecordData
import dev.toolbox.core.nfc.NdefWriteResult
import dev.toolbox.core.nfc.NfcTagSummary
import dev.toolbox.core.nfc.UltralightInfo
import dev.toolbox.core.nfc.textRecord
import dev.toolbox.core.nfc.uriRecord
import dev.toolbox.core.nfc.transit.TransitCard
import dev.toolbox.core.nfc.transit.TransitCode
import dev.toolbox.core.nfc.transit.TransitCurrency
import dev.toolbox.core.nfc.transit.TransitFact
import dev.toolbox.core.nfc.transit.TransitFactKey
import dev.toolbox.core.nfc.transit.TransitFactValue
import dev.toolbox.core.nfc.transit.TransitField
import dev.toolbox.core.nfc.transit.TransitGap
import dev.toolbox.core.nfc.transit.TransitPart
import dev.toolbox.core.nfc.transit.TransitScheme
import dev.toolbox.core.nfc.transit.TransitTransaction
import dev.toolbox.core.nfc.transit.TransitYearlessTime
import dev.toolbox.ui.haptics.HapticKind
import java.io.File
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
    fun `yen amounts have no decimal point`() {
        val jpy = TransitCurrency.JPY
        assertEquals("10674", formatMoney(10674, jpy))
        assertEquals("0", formatMoney(0, jpy))
        assertEquals("−290", formatMoney(-290, jpy))
        val ride = TransitTransaction(null, 290, TransitTransaction.Kind.PURCHASE, null)
        assertEquals("−290", formatTransactionAmount(ride, jpy))
        assertEquals("+3000", formatTransactionAmount(ride.copy(amountMinor = 3000, kind = TransitTransaction.Kind.RECHARGE), jpy))
        assertEquals("0", formatTransactionAmount(ride.copy(amountMinor = 0, kind = TransitTransaction.Kind.OTHER), jpy))
        // 最旧一条算不出金额
        assertNull(formatTransactionAmount(ride.copy(amountMinor = null), jpy))
    }

    @Test
    fun `a Japanese IC card has neither a card number nor a validity row`() {
        val card = TransitCard(TransitScheme.JAPAN_IC, null, 10674, null, null, emptyList())
        assertTrue(card.fieldRows().isEmpty())
        // 乘车只有日期，买东西带时分
        val ride = TransitTransaction(null, 290, TransitTransaction.Kind.PURCHASE, null, date = LocalDate.of(2022, 11, 4))
        assertEquals("2022-11-04", transitWhen(ride))
        val shop = ride.copy(time = LocalDateTime.of(2022, 11, 3, 11, 36, 8), date = LocalDate.of(2022, 11, 3))
        assertEquals("2022-11-03 11:36", transitWhen(shop))
    }

    @Test
    fun `Hong Kong dollars show one decimal place`() {
        val hkd = TransitCurrency.HKD
        assertEquals("450.0", formatMoney(4500, hkd))
        assertEquals("0.0", formatMoney(0, hkd))
        assertEquals("−50.0", formatMoney(-500, hkd))
        assertEquals("−15.0", formatMoney(-150, hkd))
        assertEquals("10000.0", formatMoney(100_000, hkd))
    }

    @Test
    fun `an Octopus card shows only its balance`() {
        val card = TransitCard(TransitScheme.OCTOPUS, null, 4500, null, null, emptyList())
        // 没有卡号、有效期两行，也没有记录卡
        assertTrue(card.fieldRows().isEmpty())
        assertTrue(TransitScheme.OCTOPUS.fields.isEmpty())
        // 余额没读成时，那句话说的是余额
        assertEquals(R.string.nfc_transit_part_balance, transitPartLabel(TransitPart.BALANCE, TransitScheme.OCTOPUS, card))
    }

    @Test
    fun `won amounts have no decimal point`() {
        val krw = TransitCurrency.KRW
        assertEquals("1590", formatMoney(1590, krw))
        assertEquals("0", formatMoney(0, krw))
        assertEquals("5000000", formatMoney(5_000_000, krw))
        val ride = TransitTransaction(null, 1250, TransitTransaction.Kind.PURCHASE, null, balanceAfterMinor = 1590)
        assertEquals("−1250", formatTransactionAmount(ride, krw))
        assertEquals("+10000", formatTransactionAmount(ride.copy(amountMinor = 10000, kind = TransitTransaction.Kind.RECHARGE), krw))
    }

    @Test
    fun `Korean cards show a card number and a validity row`() {
        for (scheme in listOf(TransitScheme.TMONEY, TransitScheme.CASHBEE)) {
            assertEquals(TransitCurrency.KRW, scheme.currency)
            val card = TransitCard(scheme, null, 1590, null, null, emptyList())
            assertEquals(listOf(TransitRow.CardNumber, TransitRow.Validity), card.fieldRows())
            // 钱包信息整个取不出来：卡号、有效期两行都是「—」
            assertEquals(R.string.nfc_transit_part_card_info, transitPartLabel(TransitPart.CARD_INFO, scheme, card))
            // 卡号里有字母、日期照常读出：只说卡号没读到
            val dated = card.copy(validFrom = LocalDate.of(2024, 4, 18), validUntil = LocalDate.of(2029, 4, 17))
            assertEquals(R.string.nfc_transit_part_card_number, transitPartLabel(TransitPart.CARD_INFO, scheme, dated))
        }
        assertEquals("1234 5678 9012 3456", formatCardNumber("1234567890123456"))
    }

    @Test
    fun `a lone start date is not shown as if it were the expiry`() {
        val from = LocalDate.of(2024, 4, 18)
        val until = LocalDate.of(2029, 4, 17)
        val card = TransitCard(TransitScheme.TMONEY, "5839462715836247", 1590, from, until, emptyList())
        // 两个日期都有：区间
        assertEquals(TransitValidityText.Range("2024-04-18", "2029-04-17"), card.validityText())
        assertEquals("2024-04-18 至 2029-04-17", validityShown(card))
        // 到期日那一栏全 FF 或解析不出：写明是从哪天起，不能单写一个日期
        val since = card.copy(validUntil = null)
        assertEquals(TransitValidityText.Since("2024-04-18"), since.validityText())
        assertEquals("2024-04-18 起", validityShown(since))
        // 只有到期日（岭南通、新加坡卡、Clipper）：照旧只写这一天
        val expiry = card.copy(validFrom = null)
        assertEquals(TransitValidityText.Until("2029-04-17"), expiry.validityText())
        assertEquals("2029-04-17", validityShown(expiry))
        // 两个都没有：「—」
        val undated = card.copy(validFrom = null, validUntil = null)
        assertNull(undated.validityText())
        assertEquals("—", validityShown(undated))
    }

    /** 页面上有效期一行的文字：按字符串资源里的写法代入日期，两个日期都没有时写「—」。 */
    private fun validityShown(card: TransitCard): String {
        // 单元测试的工作目录是 app 模块
        fun string(file: String, name: String): String {
            val xml = File("src/main/res/values/$file.xml").readText()
            return Regex("""<string name="$name">(.*?)</string>""").find(xml)!!.groupValues[1]
        }
        return when (val text = card.validityText()) {
            is TransitValidityText.Range -> string("strings_nfc", "nfc_valid_range").format(text.from, text.until)
            is TransitValidityText.Since -> string("strings_nfc_transit", "nfc_transit_valid_from").format(text.from)
            is TransitValidityText.Until -> text.until
            null -> string("strings", "value_missing")
        }
    }

    @Test
    fun `Australian dollars show two decimal places`() {
        val aud = TransitCurrency.AUD
        assertEquals("−1.82", formatMoney(-182, aud))
        assertEquals("12.50", formatMoney(1250, aud))
        assertEquals("0.00", formatMoney(0, aud))
        assertEquals("−100.00", formatMoney(-10_000, aud))
        assertEquals("1000.00", formatMoney(100_000, aud))
    }

    @Test
    fun `an Opal card shows a card number and its facts but no validity or records`() {
        assertEquals(TransitCurrency.AUD, TransitScheme.OPAL.currency)
        val lastTap = TransitFact(TransitFactKey.LAST_TAP, TransitFactValue.Moment(LocalDateTime.of(2015, 7, 27, 18, 24)))
        val trips = TransitFact(TransitFactKey.WEEKLY_TRIPS, TransitFactValue.Count(2))
        val card = TransitCard(TransitScheme.OPAL, null, -182, null, null, emptyList(), facts = listOf(lastTap, trips))
        assertEquals(listOf(TransitRow.CardNumber, TransitRow.Fact(lastTap), TransitRow.Fact(trips)), card.fieldRows())
        assertFalse(TransitField.TRANSACTIONS in TransitScheme.OPAL.fields)
        // 卡号不合常理时那句话说的是卡号；没有有效期一行，不提有效期
        assertEquals(R.string.nfc_transit_part_card_number, transitPartLabel(TransitPart.CARD_INFO, TransitScheme.OPAL, card))
        assertEquals(R.string.nfc_transit_part_card_number, transitPartLabel(TransitPart.CARD_INFO, TransitScheme.OPAL))
        assertEquals("3085 2201 2345 6783", formatCardNumber("3085220123456783"))
    }

    @Test
    fun `the Opal notice says the trip count belongs to the week of the last tap, not the current week`() {
        // 卡里的次数只在刷卡时由闸机改写，卡不会自己清零：它属于上次刷卡那一周，不一定是现在这一周
        val xml = File("src/main/res/values/strings_nfc_transit.xml").readText()
        fun string(name: String) = Regex("""<string name="$name">(.*?)</string>""").find(xml)!!.groupValues[1]
        val trips = string("nfc_transit_fact_weekly_trips")
        assertFalse(trips, "本周" in trips)
        // 行名要短（见下一条），是哪一周写在 Opal 的提示条里：点出这一行，说明是上次刷卡那一周、卡不会自己清零
        val notice = string("nfc_transit_notice_opal")
        assertTrue(notice, "「$trips」" in notice)
        assertTrue(notice, "${string("nfc_transit_fact_last_tap")}那一周" in notice)
        assertTrue(notice, "不会自己清零" in notice)
    }

    @Test
    fun `transit field labels leave the value room on a narrow screen at the largest font`() {
        // 字段卡一行里行名先占宽度，值只拿剩下的。360 dp 宽的屏上内容区是 288 dp（屏幕两边各 20、卡片两边各 16），
        // 字号 200% 时行名一个汉字约 25 dp。行名不超过 6 个字（NFC 页现有行名最长的也是 6 个字）时，扣掉 12 dp 间距，
        // 值还有 126 dp；行名到 11 个字时值只剩 1 dp，「8 次」「15 次或更多」都会被裁掉
        val transit = File("src/main/res/values/strings_nfc_transit.xml").readText()
        val nfc = File("src/main/res/values/strings_nfc.xml").readText()
        val facts = Regex("""<string name="nfc_transit_fact_\w+">(.*?)</string>""").findAll(transit).map { it.groupValues[1] }.toList()
        // 每一种特有的行都有一个行名
        assertEquals(TransitFactKey.entries.size, facts.size)
        val common = listOf("nfc_key_scheme", "nfc_key_card_number", "nfc_key_valid")
            .map { name -> Regex("""<string name="$name">(.*?)</string>""").find(nfc)!!.groupValues[1] }
        assertEquals(emptyList<String>(), (common + facts).filter { it.codePointCount(0, it.length) > 6 })
    }

    @Test
    fun `US dollars show two decimal places`() {
        val usd = TransitCurrency.USD
        assertEquals("−2.50", formatMoney(-250, usd))
        assertEquals("327.67", formatMoney(32_767, usd))
        assertEquals("−100.00", formatMoney(-10_000, usd))
        val trip = TransitTransaction(null, 300, TransitTransaction.Kind.PURCHASE, null)
        assertEquals("−3.00", formatTransactionAmount(trip, usd))
        assertEquals("+20.00", formatTransactionAmount(trip.copy(amountMinor = 2000, kind = TransitTransaction.Kind.RECHARGE), usd))
        // 票价最高位是 1 的不显示金额
        assertNull(formatTransactionAmount(trip.copy(amountMinor = null), usd))
    }

    @Test
    fun `a Clipper card shows a card number, an expiry and records`() {
        assertEquals(TransitCurrency.USD, TransitScheme.CLIPPER.currency)
        val until = LocalDate.of(2030, 1, 1)
        val card = TransitCard(TransitScheme.CLIPPER, "12345678", -250, null, until, emptyList())
        assertEquals(listOf(TransitRow.CardNumber, TransitRow.Validity), card.fieldRows())
        assertTrue(TransitField.TRANSACTIONS in TransitScheme.CLIPPER.fields)
        // 卡号是不补零的十进制，照样每 4 位空一格
        assertEquals("1234 5678", formatCardNumber("12345678"))
        assertEquals("1000 2345 67", formatCardNumber("1000234567"))
        // 卡号是 0、有效期照常：说卡号；卡号在、读有效期时卡拿开：说有效期
        assertEquals(R.string.nfc_transit_part_card_number, transitPartLabel(TransitPart.CARD_INFO, TransitScheme.CLIPPER, card.copy(cardNumber = null)))
        assertEquals(R.string.nfc_transit_part_validity, transitPartLabel(TransitPart.CARD_INFO, TransitScheme.CLIPPER, card.copy(validUntil = null)))
        // 行程、充值第二行接的代码：机构、进出站
        val trip = TransitTransaction(
            LocalDateTime.of(2025, 6, 1, 10, 30), 300, TransitTransaction.Kind.PURCHASE, null,
            codes = listOf(
                TransitCode(TransitCode.Kind.AGENCY, "0004"),
                TransitCode(TransitCode.Kind.FROM, "0008"),
                TransitCode(TransitCode.Kind.TO, "000E"),
            ),
        )
        assertEquals("2025-06-01 10:30", transitWhen(trip))
        // 进站时间是 0 的行程没有时间：写「—」
        assertNull(transitWhen(trip.copy(time = null)))
    }

    @Test
    fun `the Clipper card is not on the list of cards the page says it knows`() {
        // 没有拿真卡试过，等待页「目前认得」的名单里不列它
        val xml = File("src/main/res/values/strings_nfc_transit.xml").readText()
        val known = Regex("""<string name="nfc_transit_known">(.*?)</string>""").find(xml)!!.groupValues[1]
        assertTrue("悉尼 Opal" in known)
        assertFalse("Clipper" in known)
        assertTrue(xml.contains("""<string name="nfc_transit_scheme_clipper">Clipper</string>"""))
    }

    @Test
    fun `Singapore dollars show two decimal places`() {
        val sgd = TransitCurrency.SGD
        assertEquals("8.38", formatMoney(838, sgd))
        assertEquals("−1.50", formatMoney(-150, sgd))
        assertEquals("0.00", formatMoney(0, sgd))
        assertEquals("1000.00", formatMoney(100_000, sgd))
        val ride = TransitTransaction(null, 187, TransitTransaction.Kind.PURCHASE, null, note = "AAA-BBB")
        assertEquals("−1.87", formatTransactionAmount(ride, sgd))
        assertEquals("+20.00", formatTransactionAmount(ride.copy(amountMinor = 2000, kind = TransitTransaction.Kind.RECHARGE), sgd))
    }

    @Test
    fun `Singapore cards show a card number, a validity row and records`() {
        for (scheme in listOf(TransitScheme.EZ_LINK, TransitScheme.NETS_FLASHPAY, TransitScheme.CEPAS_OTHER)) {
            assertEquals(TransitCurrency.SGD, scheme.currency)
            assertTrue(TransitField.TRANSACTIONS in scheme.fields)
            val card = TransitCard(scheme, null, 838, null, LocalDate.of(2029, 12, 8), emptyList())
            assertEquals(listOf(TransitRow.CardNumber, TransitRow.Validity), card.fieldRows())
            // 卡号不是 16 位数字、到期日照常读出：只说卡号没读到
            assertEquals(R.string.nfc_transit_part_card_number, transitPartLabel(TransitPart.CARD_INFO, scheme, card))
            // 到期日是 0（没写）而卡号在：说有效期
            val undated = card.copy(cardNumber = "1009876543210123", validUntil = null)
            assertEquals(R.string.nfc_transit_part_validity, transitPartLabel(TransitPart.CARD_INFO, scheme, undated))
        }
        assertEquals("1009 8765 4321 0123", formatCardNumber("1009876543210123"))
    }

    @Test
    fun `a Singapore card whose history was refused still says its records are incomplete`() {
        // 记录被拒，页面上只有钱包里自带的最近一笔：余额照常读到，说记录没读全
        val latest = TransitTransaction(LocalDateTime.of(2024, 3, 1, 8, 30), 187, TransitTransaction.Kind.PURCHASE, null, note = "AAA-BBB")
        val card = TransitCard(
            TransitScheme.EZ_LINK, "1009876543210123", 838, null, LocalDate.of(2029, 12, 8), listOf(latest),
            gaps = listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6700)),
        )
        assertEquals(TransitTxNote.PARTIAL, card.transactionsNote())
        assertEquals(R.string.nfc_transit_part_transactions, transitPartLabel(TransitPart.TRANSACTIONS, TransitScheme.EZ_LINK, card))
    }

    @Test
    fun `fact values are written according to their row`() {
        fun text(key: TransitFactKey, value: TransitFactValue) = TransitFact(key, value).text()
        assertEquals(TransitFactText.Raw("7100"), text(TransitFactKey.CITY_CODE, TransitFactValue.Code("7100")))
        // 时间到分钟，原样显示
        assertEquals(
            TransitFactText.Raw("2015-07-27 18:24"),
            text(TransitFactKey.LAST_TAP, TransitFactValue.Moment(LocalDateTime.of(2015, 7, 27, 18, 24, 59))),
        )
        assertEquals(
            TransitFactText.Raw("2026-01-02 03:04"),
            text(TransitFactKey.LAST_TAP, TransitFactValue.Moment(LocalDateTime.of(2026, 1, 2, 3, 4))),
        )
        // 交通方式按序号取数组里的名字；没有名字的序号照原样写
        val modes = arrayOf("铁路", "渡轮或轻轨", "巴士")
        for (index in 0..2) {
            val mode = text(TransitFactKey.LAST_MODE, TransitFactValue.Choice(index))
            assertEquals(TransitFactText.ArrayItem(R.array.nfc_transit_opal_modes, index), mode)
            assertEquals(modes[index], (mode as TransitFactText.ArrayItem).pick(modes))
        }
        val unnamed = text(TransitFactKey.LAST_MODE, TransitFactValue.Choice(3))
        assertEquals(TransitFactText.ArrayItem(R.array.nfc_transit_opal_modes, 3), unnamed)
        assertEquals("3", (unnamed as TransitFactText.ArrayItem).pick(modes))
        assertEquals("-1", TransitFactText.ArrayItem(R.array.nfc_transit_opal_modes, -1).pick(modes))
        // 次数带「次」；到 15 写「15 次或更多」
        assertEquals(TransitFactText.Res(R.string.nfc_transit_count_trips, 0), text(TransitFactKey.WEEKLY_TRIPS, TransitFactValue.Count(0)))
        assertEquals(TransitFactText.Res(R.string.nfc_transit_count_trips, 14), text(TransitFactKey.WEEKLY_TRIPS, TransitFactValue.Count(14)))
        assertEquals(TransitFactText.Res(R.string.nfc_transit_count_trips_max), text(TransitFactKey.WEEKLY_TRIPS, TransitFactValue.Count(15)))
        // 开关的说法看是哪一行
        assertEquals(TransitFactText.Res(R.string.nfc_transit_flag_on), text(TransitFactKey.AUTO_TOP_UP, TransitFactValue.Flag(true)))
        assertEquals(TransitFactText.Res(R.string.nfc_transit_flag_off), text(TransitFactKey.AUTO_TOP_UP, TransitFactValue.Flag(false)))
        assertEquals(TransitFactText.Res(R.string.nfc_transit_blocked_yes), text(TransitFactKey.BLOCKED, TransitFactValue.Flag(true)))
        assertEquals(TransitFactText.Res(R.string.nfc_transit_blocked_no), text(TransitFactKey.BLOCKED, TransitFactValue.Flag(false)))
    }

    @Test
    fun `the Opal mode names follow the codes on the card`() {
        // 单元测试的工作目录是 app 模块
        val xml = File("src/main/res/values/strings_nfc_transit.xml").readText()
        val array = Regex("""<string-array name="nfc_transit_opal_modes">(.*?)</string-array>""", RegexOption.DOT_MATCHES_ALL)
            .find(xml)!!.groupValues[1]
        val items = Regex("""<item>(.*?)</item>""").findAll(array).map { it.groupValues[1] }.toList()
        // 0 铁路、1 渡轮或轻轨、2 巴士：读卡器只给这三个序号
        assertEquals(listOf("铁路", "渡轮或轻轨", "巴士"), items)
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

    @Test
    fun `the part that was not read is named the same way for every scheme`() {
        val others = mapOf(
            TransitPart.IDENTIFY to R.string.nfc_transit_part_identify,
            TransitPart.BALANCE to R.string.nfc_transit_part_balance,
            TransitPart.TRANSACTIONS to R.string.nfc_transit_part_transactions,
            TransitPart.EXTRA to R.string.nfc_transit_part_extra,
        )
        for (scheme in TransitScheme.entries) {
            val card = TransitCard(scheme, null, null, null, null, emptyList())
            for ((part, label) in others) {
                assertEquals("$scheme $part", label, transitPartLabel(part, scheme))
                assertEquals("$scheme $part", label, transitPartLabel(part, scheme, card))
            }
        }
    }

    @Test
    fun `without a card the card info part follows the rows the scheme has`() {
        // 整体没读成、没有卡可看时：有卡号一行的说「卡号和有效期」，没有的说「卡信息」
        assertEquals(R.string.nfc_transit_part_card_info, transitPartLabel(TransitPart.CARD_INFO, TransitScheme.T_UNION))
        assertEquals(R.string.nfc_transit_part_card_info, transitPartLabel(TransitPart.CARD_INFO, TransitScheme.SHENZHEN))
        assertEquals(R.string.nfc_transit_part_card_info, transitPartLabel(TransitPart.CARD_INFO, TransitScheme.LINGNAN))
        assertEquals(R.string.nfc_transit_part_card_details, transitPartLabel(TransitPart.CARD_INFO, TransitScheme.CITY_UNION))
        assertEquals(R.string.nfc_transit_part_card_details, transitPartLabel(TransitPart.CARD_INFO, TransitScheme.WUHAN))
    }

    @Test
    fun `a card info gap names only the rows the page shows as missing`() {
        fun label(card: TransitCard) = transitPartLabel(TransitPart.CARD_INFO, card.scheme, card)
        val malformed = listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED))
        val until = LocalDate.of(2030, 12, 31)

        // 岭南通卡号不是十位数字、有效期照常读出：有效期一行有日期，只能说卡号没读到
        val lingnan = TransitCard(TransitScheme.LINGNAN, null, 2000, null, until, emptyList(), gaps = malformed)
        assertEquals(R.string.nfc_transit_part_card_number, label(lingnan))
        // 卡号在、有效期没有
        assertEquals(R.string.nfc_transit_part_validity, label(lingnan.copy(cardNumber = "5100001234", validUntil = null)))
        // 卡信息整个没读到
        val lost = lingnan.copy(validUntil = null, gaps = listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.LOST)))
        assertEquals(R.string.nfc_transit_part_card_info, label(lost))
        // 只有启用日也算有效期一行有内容
        assertEquals(R.string.nfc_transit_part_card_number, label(lost.copy(validFrom = LocalDate.of(2020, 1, 1))))

        // 深圳通卡号是 0、交通联合卡号格式不对：日期照常显示
        val shenzhen = TransitCard(TransitScheme.SHENZHEN, null, 1760, LocalDate.of(2020, 1, 1), until, emptyList(), gaps = malformed)
        assertEquals(R.string.nfc_transit_part_card_number, label(shenzhen))
        assertEquals(R.string.nfc_transit_part_card_number, label(shenzhen.copy(scheme = TransitScheme.T_UNION)))

        // 武汉通两个日期不成对：没有卡号一行，笼统说卡信息
        val wuhan = TransitCard(TransitScheme.WUHAN, null, 3120, null, null, emptyList(), gaps = malformed)
        assertEquals(R.string.nfc_transit_part_card_details, label(wuhan))

        // 住建部卡信息被拒
        val cityUnion = TransitCard(
            TransitScheme.CITY_UNION, null, 1400, null, null, emptyList(),
            gaps = listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.REFUSED, sw = 0x6982)),
        )
        assertEquals(R.string.nfc_transit_part_card_details, label(cityUnion))
    }

    @Test
    fun `records that were never read because the balance was not are not called incomplete`() {
        val lingnan = TransitCard(TransitScheme.LINGNAN, "5100001234", null, null, LocalDate.of(2030, 12, 31), emptyList())

        // 选钱包应用被拒：余额和记录的缺口带同一个状态字，读卡器标明记录没去读
        val refused = lingnan.copy(
            gaps = listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6A82),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6A82, skipped = true),
            ),
        )
        assertEquals(TransitTxNote.SKIPPED, refused.transactionsNote())

        // 选钱包应用时断开
        val lost = lingnan.copy(
            gaps = listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, skipped = true),
            ),
        )
        assertEquals(TransitTxNote.SKIPPED, lost.transactionsNote())

        // 两个应用的卡里，后一个选中以后就拿开了：三部分各记一条
        val unread = TransitCard(
            TransitScheme.LINGNAN, null, null, null, null, emptyList(),
            gaps = listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST),
                TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.LOST),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, skipped = true),
            ),
        )
        assertEquals(TransitTxNote.SKIPPED, unread.transactionsNote())

        // 余额只是数不合常理：记录照常读了，读记录时出的错是记录自己的
        val implausible = lingnan.copy(
            gaps = listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST),
            ),
        )
        assertEquals(TransitTxNote.PARTIAL, implausible.transactionsNote())
        assertNull(implausible.copy(gaps = implausible.gaps.take(1)).transactionsNote())

        // 余额读到了，读记录时出错：照旧说记录没读全
        val tx = TransitTransaction(null, 200, TransitTransaction.Kind.PURCHASE, null, yearless = TransitYearlessTime(12, 5, 14, 17))
        val partial = lingnan.copy(
            balanceMinor = 2000,
            transactions = listOf(tx),
            gaps = listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, read = 1)),
        )
        assertEquals(TransitTxNote.PARTIAL, partial.transactionsNote())
        // 余额读到了，读卡信息时断开、记录没来得及读：余额在页面上，「余额不受影响」成立
        val infoLost = lingnan.copy(
            balanceMinor = 2000,
            gaps = listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.LOST), TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST)),
        )
        assertEquals(TransitTxNote.PARTIAL, infoLost.transactionsNote())
        // 余额没读到，但记录没有缺口
        assertNull(lingnan.copy(gaps = refused.gaps.take(1)).transactionsNote())
    }

    @Test
    fun `records the reader tried on its own are not said to be skipped after the balance`() {
        // 同一张卡上八达通读到了、日本卡没读成：日本卡读卡器余额没读成时照样读记录，记录的缺口是它自己的
        val japan = TransitCard(TransitScheme.JAPAN_IC, null, null, null, null, emptyList())
        val balanceRefused = TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x01A6)

        // 读了记录也被拒绝：说记录没读到、卡拒绝了，不说「没有接着读」，也不说「余额不受影响」
        val refused = japan.copy(gaps = listOf(balanceRefused, TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x01A6)))
        assertEquals(TransitTxNote.UNREAD, refused.transactionsNote())

        // 到点没开始读记录：原因是读得太久，不是余额没读成
        val outOfTime = japan.copy(gaps = listOf(balanceRefused, TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME)))
        assertEquals(TransitTxNote.UNREAD, outOfTime.transactionsNote())

        // 格式不对
        val malformed = japan.copy(
            gaps = listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.MALFORMED),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.MALFORMED),
            ),
        )
        assertEquals(TransitTxNote.UNREAD, malformed.transactionsNote())

        // 同样的缺口，钱包读卡器标了「没去读」的才说没有接着读
        val wallet = TransitCard(TransitScheme.SHENZHEN, null, null, null, null, emptyList())
        val walletGaps = listOf(
            TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6985),
            TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6985),
        )
        assertEquals(TransitTxNote.UNREAD, wallet.copy(gaps = walletGaps).transactionsNote())
        assertEquals(
            TransitTxNote.SKIPPED,
            wallet.copy(gaps = listOf(walletGaps[0], walletGaps[1].copy(skipped = true))).transactionsNote(),
        )

        // 记录的缺口说的是「记录」
        assertEquals(R.string.nfc_transit_part_transactions, transitPartLabel(TransitPart.TRANSACTIONS, TransitScheme.JAPAN_IC, refused))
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
        val unread = card.copy(cardNumber = null, balanceMinor = null, gaps = listOf(gap))
        assertEquals(TransitPhase.UNREAD, phase(TransitOutcome.Unread(listOf(unread, unread.copy(scheme = TransitScheme.SHENZHEN)))))
        // 暂停了，上一次的结果照常显示
        assertEquals(TransitPhase.NOT_TRANSIT, phase(TransitOutcome.NotTransit, listening = false))
    }

    @Test
    fun `several applications get one card each and a note that says whether any was read`() {
        val read = TransitCard(TransitScheme.T_UNION, "3100000000000000001", 2755, null, null, emptyList())
        val gap = TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6985)
        val refused = TransitCard(TransitScheme.SHENZHEN, null, null, null, null, emptyList(), gaps = listOf(gap))
        val lifted = refused.copy(gaps = listOf(TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST)))

        // 只有一张：不加说明
        assertEquals(listOf(read), TransitOutcome.Cards(listOf(read)).listedCards())
        assertNull(TransitOutcome.Cards(listOf(read)).listNote())
        // 有读成的：一条用法说明，说认出了几个、分开列出
        assertEquals(listOf(read, refused), TransitOutcome.Cards(listOf(read, refused)).listedCards())
        assertEquals(
            TransitListNote(R.string.nfc_transit_multi, failure = false),
            TransitOutcome.Cards(listOf(read, refused)).listNote(),
        )
        // 一个都没读成：每个照样各一张，顶上换成「一个都没读成」那句；这句是读卡失败的结果，不是用法说明
        assertEquals(listOf(refused, lifted), TransitOutcome.Unread(listOf(refused, lifted)).listedCards())
        assertEquals(
            TransitListNote(R.string.nfc_transit_multi_unread, failure = true),
            TransitOutcome.Unread(listOf(refused, lifted)).listNote(),
        )
        // 别的结果只有一句话：没有逐张的卡，也没有这条说明
        for (outcome in listOf(
            TransitOutcome.NotTransit,
            TransitOutcome.NoTech,
            TransitOutcome.ConnectFailed,
            TransitOutcome.Interrupted(TransitScheme.SHENZHEN),
            TransitOutcome.Failed(TransitScheme.T_UNION, gap),
        )) {
            assertNull(outcome.toString(), outcome.listedCards())
            assertNull(outcome.toString(), outcome.listNote())
        }
    }

    @Test
    fun `the note over several applications draws no conclusion about their balances`() {
        // 同一张卡上的几个应用是不是一个钱包还没有定论：两句都只说认出了几个，不提余额
        val xml = File("src/main/res/values/strings_nfc_transit.xml").readText()
        for (name in listOf("nfc_transit_multi", "nfc_transit_multi_unread")) {
            val text = Regex("""<string name="$name">(.*?)</string>""").find(xml)?.groupValues?.get(1)
            assertTrue(name, text != null && text.contains("%1\$d"))
            assertFalse(name, text.orEmpty().contains("余额"))
        }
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
            // 几个应用一个都没读成，和只认出一个、没读成一样
            TransitOutcome.Unread(
                listOf(
                    TransitCard(TransitScheme.T_UNION, null, null, null, null, emptyList(), gaps = listOf(gap)),
                    TransitCard(TransitScheme.SHENZHEN, null, null, null, null, emptyList(), gaps = listOf(gap)),
                ),
            ),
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

    @Test
    fun `hyphenated card names are not split at the hyphen`() {
        // 单元测试的工作目录是 app 模块
        val xml = File("src/main/res/values/strings_nfc_transit.xml").readText()
        // 单条字符串的内容和字符串数组的每一项；<string-array> 这个标签名自己带连字符，不算进来
        val texts = Regex("""<string\s[^>]*>(.*?)</string>|<item\b[^>]*>(.*?)</item>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml).map { it.groupValues[1] + it.groupValues[2] }.toList()
        assertTrue(texts.isNotEmpty())
        assertTrue(xml.contains("<string-array"))
        assertTrue("渡轮或轻轨" in texts)
        // 连字符后面紧跟字母或数字就是没放 U+2060，窄屏上会在连字符处断行
        val bare = texts.flatMap { text -> Regex("""[A-Za-z0-9]-[A-Za-z0-9]""").findAll(text).map { it.value } }
        assertEquals(emptyList<String>(), bare)
        assertTrue(xml.contains("韩国 T-\\u2060money"))
        assertTrue(xml.contains(">T-\\u2060money</string>"))
        assertTrue(xml.contains("新加坡 EZ-\\u2060Link"))
        assertTrue(xml.contains(">EZ-\\u2060Link</string>"))
    }
}
