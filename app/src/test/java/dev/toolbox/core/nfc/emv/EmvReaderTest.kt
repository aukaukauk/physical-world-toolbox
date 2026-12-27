package dev.toolbox.core.nfc.emv

import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmvReaderTest {
    // 构造的银联借记卡：卡号、日期、日志都是编出来的。读卡日期 2026-12-05，不可预知数 01020304。
    private val today = LocalDate.of(2026, 12, 5)
    private val unpredictable = "01020304".hexToByteArray()

    private val ppse = "00A404000E325041592E5359532E444446303100"
    private val ppseReply = "6F34840E325041592E5359532E4444463031A522BF0C1F611D4F08A000000333010101500E554E494F4E5041592044454249548701019000"
    private val selectDebit = "00A4040008A00000033301010100"
    private val fci = "6F338408A000000333010101A527500E554E494F4E5041592044454249549F380C9F66049F02069F37045F2A02BF0C059F4D020B0A"
    private val gpo = "80A800001283102600000000000000000001020304015600"
    private val gpoEmpty = "80A8000002830000"
    private val record1 = "00B2010C00" to "701357116200000000001234D2708201000000000F9000"
    private val record2 = "00B2020C00" to "70165F24032708315F25032208015A0862000000000012349000"
    private val atc = "80CA9F3600" to "9F360200259000"
    private val pinTries = "80CA9F1700" to "9F1701039000"
    private val cash = "80CA9F7900" to "6A88"
    private val logFormat = "80CA9F4F00" to "9F4F199A039F21039F02069F03069F1A025F2A029F4E149C019F36029000"
    private val log1 = "00B2015C00" to "24120114302500000000125000000000000001560156434F464645452053484F502020202020202020200000249000"
    private val log2End = "00B2025C00" to "6A83"

    private val fullRead = arrayOf(
        ppse to ppseReply,
        selectDebit to fci + "9000",
        gpo to "80067C00080102009000",
        record1, record2, atc, pinTries, cash, logFormat, log1, log2End,
    )

    private fun read(vararg exchanges: Pair<String, String>): EmvResult {
        val remaining = exchanges.iterator()
        val result = EmvReader.read(
            { actual ->
                if (!remaining.hasNext()) throw AssertionError("多余的 APDU：${actual.toHexString()}")
                val (command, response) = remaining.next()
                assertArrayEquals(command.hexToByteArray(), actual)
                if (response == "断开") throw IOException()
                response.hexToByteArray()
            },
            today,
            unpredictable,
        )
        assertTrue("卡片回放尚有未发出的命令", !remaining.hasNext())
        return result
    }

    private fun card(vararg exchanges: Pair<String, String>): EmvCard = (read(*exchanges) as EmvResult.Card).card

    private fun payment(vararg exchanges: Pair<String, String>): Boolean? {
        val remaining = exchanges.iterator()
        return EmvReader.hasPaymentApp { actual ->
            val (command, response) = remaining.next()
            assertArrayEquals(command.hexToByteArray(), actual)
            if (response == "断开") throw IOException()
            response.hexToByteArray()
        }
    }

    @Test fun `the payment check stops at the directory`() {
        assertEquals(true, payment(ppse to ppseReply))
        assertNull(payment(ppse to "断开"))
    }

    @Test fun `a directory that lists only other applications is not a bank card`() {
        // 公交卡也可能有支付目录，里面是交通应用
        assertEquals(false, payment(ppse to "6F21840E325041592E5359532E4444463031A50FBF0C0C610A4F08A0000006320101059000"))
    }

    @Test fun `reads a UnionPay debit card end to end`() {
        val card = card(*fullRead)
        assertEquals(CardNetwork.UNIONPAY, card.network)
        assertEquals(listOf(EmvApp("A000000333010101", "UNIONPAY DEBIT", AppKind.DEBIT)), card.apps)
        assertEquals("1234", card.panLast4)
        assertEquals(16, card.panLength)
        assertEquals(YearMonth.of(2027, 8), card.expiry)
        assertEquals(LocalDate.of(2022, 8, 1), card.effective)
        assertNull(card.issuerCountry)
        assertEquals(37, card.atc)
        assertEquals(3, card.pinTries)
        assertNull(card.cashBalanceMinor)
        assertEquals(
            listOf(EmvLogEntry(LocalDateTime.of(2024, 12, 1, 14, 30, 25), 1250, 156, 0, "COFFEE SHOP")),
            card.log,
        )
        assertEquals(LogStatus.READ, card.logStatus)
        assertNull(card.problem)
    }

    @Test fun `the full card number never shows up in any result`() {
        val results = listOf(
            read(*fullRead),
            read(ppse to ppseReply, selectDebit to fci + "9000", gpo to "80067C00080102009000", record1, "00B2020C00" to "断开"),
        )
        for (result in results) {
            val text = result.toString()
            assertFalse(text, text.contains("6200000000001234"))
            assertFalse(text, text.contains("620000000000"))
        }
    }

    @Test fun `no directory and no known application means not a payment card`() {
        val exchanges = arrayOf(ppse to "6A82") + KNOWN_AIDS.map { aid ->
            "00A40400" + "%02X".format(aid.length / 2) + aid + "00" to "6A82"
        }
        assertEquals(EmvResult.NotPaymentCard, read(*exchanges))
    }

    @Test fun `without a directory the known applications are tried one by one`() {
        val visaFci = "6F1E8407A0000000031010A513500B56495341204352454449549F38039F6604"
        val exchanges = mutableListOf(ppse to "6A82")
        KNOWN_AIDS.forEach { aid ->
            val command = "00A40400" + "%02X".format(aid.length / 2) + aid + "00"
            exchanges += command to if (aid == "A0000000031010") visaFci + "9000" else "6A82"
        }
        exchanges += "00A4040007A000000003101000" to visaFci + "9000"
        // 格式 2：二磁道等效数据直接在取处理选项的应答里
        exchanges += "80A800000683042600000000" to "771B82020080940408010100570F4000000000000010D290320100000F9000"
        exchanges += "00B2010C00" to "70055F280208409000"
        exchanges += "80CA9F3600" to "6A81"
        exchanges += "80CA9F1700" to "6A81"
        exchanges += "80CA9F7900" to "6A81"
        val card = card(*exchanges.toTypedArray())
        assertEquals(CardNetwork.VISA, card.network)
        assertEquals(EmvApp("A0000000031010", "VISA CREDIT", null), card.apps.single())
        assertEquals("0010", card.panLast4)
        assertEquals(16, card.panLength)
        assertEquals(YearMonth.of(2029, 3), card.expiry)
        assertEquals(840, card.issuerCountry)
        assertNull(card.atc)
        assertEquals(LogStatus.NONE, card.logStatus)
        assertNull(card.problem)
    }

    @Test fun `a rejected GPO is retried without PDOL then falls back to SFI 1 to 3`() {
        val card = card(
            ppse to ppseReply,
            selectDebit to fci + "9000",
            gpo to "6985",
            gpoEmpty to "6985",
            "00B2010C00" to "6A83",
            "00B2011400" to record2.second,
            "00B2021400" to "6A83",
            "00B2011C00" to "6A82",
            atc, pinTries, cash,
            "80CA9F4F00" to "6A88",
        )
        assertEquals("1234", card.panLast4)
        assertEquals(YearMonth.of(2027, 8), card.expiry)
        assertNull("卡号读到了就不算没走通", card.problem)
        assertEquals(LogStatus.UNREADABLE, card.logStatus)
    }

    @Test fun `a rejected GPO with nothing to read is reported with its status word`() {
        val card = card(
            ppse to ppseReply,
            selectDebit to fci + "9000",
            gpo to "6985",
            gpoEmpty to "6985",
            "00B2010C00" to "6A83",
            "00B2011400" to "6A83",
            "00B2011C00" to "6A83",
            "80CA9F3600" to "6A88",
            "80CA9F1700" to "6A88",
            "80CA9F7900" to "6A88",
            "80CA9F4F00" to "6A88",
        )
        assertEquals(CardNetwork.UNIONPAY, card.network)
        assertNull(card.panLast4)
        assertEquals(EmvProblem(EmvStep.PROCESSING_OPTIONS, 0x6985), card.problem)
    }

    @Test fun `format 2 response carries track 2 directly`() {
        val card = card(
            ppse to ppseReply,
            selectDebit to fci + "9000",
            gpo to "771D82027C0094040801010057116200000000001234D2708201000000000F9000",
            "00B2010C00" to "70055F280201569000",
            atc, pinTries, cash, logFormat, log1, log2End,
        )
        assertEquals("1234", card.panLast4)
        assertEquals(YearMonth.of(2027, 8), card.expiry)
        assertEquals(156, card.issuerCountry)
        assertNull(card.effective)
    }

    @Test fun `no log entry in the FCI means no log`() {
        val fciWithoutLog = "6F2B8408A000000333010101A51F500E554E494F4E5041592044454249549F380C9F66049F02069F37045F2A02"
        val card = card(
            ppse to ppseReply,
            selectDebit to fciWithoutLog + "9000",
            gpo to "80067C00080102009000",
            record1, record2, atc, pinTries, cash,
        )
        assertEquals(LogStatus.NONE, card.logStatus)
        assertTrue(card.log.isEmpty())
    }

    @Test fun `losing the card while reading records keeps what was read`() {
        val card = card(
            ppse to ppseReply,
            selectDebit to fci + "9000",
            gpo to "80067C00080102009000",
            "00B2010C00" to "断开",
        )
        assertEquals(CardNetwork.UNIONPAY, card.network)
        assertEquals("UNIONPAY DEBIT", card.apps.single().label)
        assertNull(card.panLast4)
        assertEquals(EmvProblem(EmvStep.RECORDS, null), card.problem)
    }

    @Test fun `log format that cannot be fetched is not guessed`() {
        val card = card(
            ppse to ppseReply, selectDebit to fci + "9000", gpo to "80067C00080102009000",
            record1, record2, atc, pinTries, cash,
            "80CA9F4F00" to "6A88",
        )
        assertEquals(LogStatus.UNREADABLE, card.logStatus)
        assertTrue(card.log.isEmpty())
        assertNull(card.problem)
    }

    @Test fun `losing the card on the second log record keeps the first`() {
        val card = card(
            ppse to ppseReply, selectDebit to fci + "9000", gpo to "80067C00080102009000",
            record1, record2, atc, pinTries, cash, logFormat, log1,
            "00B2025C00" to "断开",
        )
        assertEquals(LogStatus.PARTIAL, card.logStatus)
        assertEquals(1, card.log.size)
        assertEquals("COFFEE SHOP", card.log.single().merchant)
        assertEquals(EmvProblem(EmvStep.LOG, null), card.problem)
        assertEquals("1234", card.panLast4)
    }

    @Test fun `losing the card while fetching the log format is a partial log`() {
        val card = card(
            ppse to ppseReply, selectDebit to fci + "9000", gpo to "80067C00080102009000",
            record1, record2, atc, pinTries, cash,
            "80CA9F4F00" to "断开",
        )
        // 卡移开了，不是格式读不到：再贴一次可以重读
        assertEquals(LogStatus.PARTIAL, card.logStatus)
        assertTrue(card.log.isEmpty())
        assertEquals(EmvProblem(EmvStep.LOG, null), card.problem)
        assertEquals("1234", card.panLast4)
    }

    @Test fun `losing the card on the first log record is a partial log`() {
        val card = card(
            ppse to ppseReply, selectDebit to fci + "9000", gpo to "80067C00080102009000",
            record1, record2, atc, pinTries, cash, logFormat,
            "00B2015C00" to "断开",
        )
        assertEquals(LogStatus.PARTIAL, card.logStatus)
        assertTrue(card.log.isEmpty())
        assertEquals(EmvProblem(EmvStep.LOG, null), card.problem)
    }

    @Test fun `a log record the card rejects ends the log and keeps its status word`() {
        val card = card(
            ppse to ppseReply, selectDebit to fci + "9000", gpo to "80067C00080102009000",
            record1, record2, atc, pinTries, cash, logFormat, log1,
            "00B2025C00" to "6985",
        )
        // 卡没移开，是拒绝了这条：不算「没读全」，状态字留给页面显示
        assertEquals(LogStatus.READ, card.logStatus)
        assertEquals("COFFEE SHOP", card.log.single().merchant)
        assertEquals(EmvProblem(EmvStep.LOG, 0x6985), card.problem)
        assertEquals("1234", card.panLast4)
    }

    @Test fun `a rejected first log record is unreadable with its status word`() {
        val card = card(
            ppse to ppseReply, selectDebit to fci + "9000", gpo to "80067C00080102009000",
            record1, record2, atc, pinTries, cash, logFormat,
            "00B2015C00" to "6A82",
        )
        assertEquals(LogStatus.UNREADABLE, card.logStatus)
        assertTrue(card.log.isEmpty())
        assertEquals(EmvProblem(EmvStep.LOG, 0x6A82), card.problem)
    }

    @Test fun `losing the card on get data is reported as that step`() {
        val card = card(
            ppse to ppseReply, selectDebit to fci + "9000", gpo to "80067C00080102009000",
            record1, record2,
            "80CA9F3600" to "断开",
        )
        assertEquals(EmvProblem(EmvStep.DATA, null), card.problem)
        assertEquals("1234", card.panLast4)
        assertEquals(YearMonth.of(2027, 8), card.expiry)
        assertNull(card.atc)
        assertEquals(LogStatus.NONE, card.logStatus)
    }

    @Test fun `losing the card on GPO keeps the selected application`() {
        val card = card(
            ppse to ppseReply, selectDebit to fci + "9000",
            gpo to "断开",
        )
        assertEquals(EmvProblem(EmvStep.PROCESSING_OPTIONS, null), card.problem)
        assertEquals(CardNetwork.UNIONPAY, card.network)
        assertEquals(listOf(EmvApp("A000000333010101", "UNIONPAY DEBIT", AppKind.DEBIT)), card.apps)
        assertNull(card.panLast4)
    }

    @Test fun `issuer country comes from tag 5F28 in a record`() {
        val card = card(
            ppse to ppseReply, selectDebit to fci + "9000", gpo to "80067C00080102009000",
            record1,
            "00B2020C00" to "701B5F24032708315F25032208015A0862000000000012345F280201569000",
            atc, pinTries, cash, logFormat, log1, log2End,
        )
        assertEquals(156, card.issuerCountry)
    }

    @Test fun `losing the card on the directory fails before any application`() {
        assertEquals(EmvResult.Failed(EmvProblem(EmvStep.DIRECTORY, null)), read(ppse to "断开"))
    }

    @Test fun `every listed application rejected is a failed select`() {
        assertEquals(
            EmvResult.Failed(EmvProblem(EmvStep.SELECT, 0x6A81)),
            read(ppse to ppseReply, selectDebit to "6A81"),
        )
    }

    @Test fun `directory candidates are ordered by priority and capped at three`() {
        fun entry(aid: String, priority: Int?): String {
            val inner = "4F" + "%02X".format(aid.length / 2) + aid + (priority?.let { "8701" + "%02X".format(it) } ?: "")
            return "61" + "%02X".format(inner.length / 2) + inner
        }
        val entries = entry("A0000000031010", null) + entry("A000000333010102", 2) + entry("A000000333010101", 1) +
            entry("A0000000041010", 3)
        val bf0c = "BF0C" + "%02X".format(entries.length / 2) + entries
        val a5 = "A5" + "%02X".format(bf0c.length / 2) + bf0c
        val body = "840E325041592E5359532E4444463031" + a5
        val dir = "6F" + "%02X".format(body.length / 2) + body
        val card = card(
            ppse to dir + "9000",
            selectDebit to fci + "9000",
            gpo to "80067C00080102009000",
            record1, record2, atc, pinTries, cash, logFormat, log1, log2End,
        )
        assertEquals(listOf("A000000333010101", "A000000333010102", "A0000000041010"), card.apps.map { it.aidHex })
        assertEquals(listOf(AppKind.DEBIT, AppKind.CREDIT, null), card.apps.map { it.kind })
    }

    @Test fun `PDOL is filled from the table and padded or cut to the asked length`() {
        val pdol = "9F66049F02069F37049A039F3502DF0102".hexToByteArray()
        val data = pdolBytes(pdol, today, unpredictable)
        assertEquals("26000000" + "000000000000" + "01020304" + "261205" + "2200" + "0000", data.toHexString().uppercase())
        assertEquals(0, pdolBytes(null, today, unpredictable).size)
    }

    @Test fun `merchant names decode as UTF-8 then GBK and reject invisible characters`() {
        assertEquals("咖啡店", merchantName("E59296E595A1E5BA97".hexToByteArray()))
        assertEquals("咖啡店", merchantName("BFA7B7C8B5EA20202000".hexToByteArray()))
        assertNull(merchantName("4142074344".hexToByteArray()))
        assertNull(merchantName("20200000".hexToByteArray()))
    }

    @Test fun `known application identifiers map to networks and kinds`() {
        assertEquals(CardNetwork.UNIONPAY, networkOf("A000000333010106"))
        assertEquals(AppKind.CASH, appKindOf("A000000333010106"))
        assertEquals(CardNetwork.MASTERCARD, networkOf("a0000000041010"))
        assertEquals(CardNetwork.AMEX, networkOf("A00000002501"))
        assertEquals(CardNetwork.JCB, networkOf("A0000000651010"))
        assertEquals(CardNetwork.DISCOVER, networkOf("A0000001523010"))
        assertEquals(CardNetwork.OTHER, networkOf("A0000006320101"))
        assertNull(appKindOf("A0000000031010"))
    }
}
