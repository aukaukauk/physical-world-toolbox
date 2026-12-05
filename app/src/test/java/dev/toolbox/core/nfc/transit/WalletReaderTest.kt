package dev.toolbox.core.nfc.transit

import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletReaderTest {
    // JT/T 978.2 附录 B（电子钱包应用文件）、附录 C（命令）。
    // DB11/T 1867.1 第 6.5.1 节表 41、45 给出字段位置。卡号、终端及日期为构造数据。
    private val select = "00A4040008A00000063201010500"
    private val balance = "805C000204"
    private val info = "00B095001E"
    private val pan = "03100000000000000001"
    private val publicInfo = "00000000000000000201" + pan + "202402292034022800009000"

    // T-Union Master 公开“卡片数据格式说明 / 读卡内余额”的已知响应。
    private val balanceResponse = "00000AC39000"
    private val prefix = arrayOf(select to "9000", balance to balanceResponse, info to publicInfo)

    /** 一串「命令 → 响应」的回放：命令不符或多发都算失败。响应写「断开」时抛通信异常。 */
    private class Replay(exchanges: Array<out Pair<String, String>>) : ApduTransport {
        private val remaining = exchanges.iterator()

        override fun transceive(command: ByteArray): ByteArray {
            if (!remaining.hasNext()) throw AssertionError("多余的 APDU：${command.toHexString()}")
            val (expected, response) = remaining.next()
            assertArrayEquals(expected.hexToByteArray(), command)
            if (response == "断开") throw IOException()
            return response.hexToByteArray()
        }

        fun assertDone() = assertTrue("卡片回放尚有未发出的命令", !remaining.hasNext())
    }

    private fun read(vararg exchanges: Pair<String, String>): TransitResult {
        val replay = Replay(exchanges)
        val result = WalletReader.read(replay)
        replay.assertDone()
        return result
    }

    private fun readWith(
        variant: WalletVariant,
        vararg exchanges: Pair<String, String>,
        outOfTime: () -> Boolean = { false },
    ): WalletRead {
        val replay = Replay(exchanges)
        val result = WalletReader.read(replay, variant, outOfTime)
        replay.assertDone()
        return result
    }

    private fun cardOf(result: TransitResult): TransitCard = (result as TransitResult.Success).cards.single()

    private fun cardOf(read: WalletRead): TransitCard = cardOf((read as WalletRead.Recognized).result)

    private fun failedGap(result: TransitResult): TransitGap {
        val failed = result as TransitResult.Failed
        assertEquals(TransitScheme.T_UNION, failed.scheme)
        return failed.gap
    }

    /** 23 字节的通用记录加 9000。[time] 是 14 位 BCD。 */
    private fun record(time: String, amount: Int = 100, type: String = "06", serial: String = "0001") =
        serial + "000000" + amount.toString(16).padStart(8, '0') + type + "000000000001" + time + "9000"

    @Test fun readsWalletAndReturnsTransactionsInCyclicFileOrder() {
        val card = cardOf(read(
            *prefix,
            "00B201C400" to "0002000000000001F409000000000001202412291417409000",
            "00B202C400" to "00010000000000271002000000000002202412010930009000",
            "00B203C400" to "6A83",
        ))

        assertEquals(TransitScheme.T_UNION, card.scheme)
        assertEquals("3100000000000000001", card.cardNumber)
        assertEquals(2755L, card.balanceMinor)
        assertEquals(LocalDate.of(2024, 2, 29), card.validFrom)
        assertEquals(LocalDate.of(2034, 2, 28), card.validUntil)
        assertEquals(listOf(
            TransitTransaction(LocalDateTime.of(2024, 12, 29, 14, 17, 40), 500,
                TransitTransaction.Kind.PURCHASE, "000000000001"),
            TransitTransaction(LocalDateTime.of(2024, 12, 1, 9, 30), 10000,
                TransitTransaction.Kind.RECHARGE, "000000000002"),
        ), card.transactions)
        assertTrue(card.gaps.isEmpty())
    }

    @Test fun readsSignedAndSeparateOverdraftBalances() {
        val tail = arrayOf(info to publicInfo, "00B201C400" to "6A83")
        val signed = cardOf(read(select to "9000", balance to "FFFFFF839000", *tail))
        assertEquals(-125L, signed.balanceMinor)

        // JT/T 978.2 附录 C 的 GET BALANCE，P1=02 查已透支金额。
        for (debt in listOf(0, 125)) {
            val response = debt.toString(16).padStart(8, '0') + "9000"
            val split = read(select to "9000", balance to "000000009000", "805C020204" to response, *tail)
            assertEquals(-debt.toLong(), cardOf(split).balanceMinor)
        }
    }

    @Test fun identifiesOnlyMissingApplicationAsUnsupported() {
        assertEquals(TransitResult.NotTransitCard, read(select to "6A82"))
        assertEquals(
            TransitResult.Failed(TransitScheme.T_UNION, TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.REFUSED, sw = 0x6985)),
            read(select to "6985"),
        )
    }

    @Test fun selectingTheApplicationHasThreeOutcomes() {
        val opened = TUnionWallet.open(Replay(arrayOf(select to "9000"))) as WalletOpen.Opened
        assertNull(opened.info)
        assertNull(opened.walletGap)
        assertEquals(WalletOpen.Absent, TUnionWallet.open(Replay(arrayOf(select to "6A82"))))
        assertEquals(WalletOpen.Refused(0x6985), TUnionWallet.open(Replay(arrayOf(select to "6985"))))

        // 没选中时一条读命令都不发
        assertEquals(WalletRead.Absent, readWith(TUnionWallet, select to "6A82"))
        assertEquals(WalletRead.Refused(0x6985), readWith(TUnionWallet, select to "6985"))
    }

    @Test fun reportsPartAndCauseOfIoStatusLengthAndFormatFailures() {
        val lost = TransitResult.Lost(TransitScheme.T_UNION)
        assertEquals(lost, read(select to "9000", balance to "断开"))
        assertEquals(lost, read(select to "9000", balance to "000000009000", "805C020204" to "断开"))
        // 选应用这一步就断了：还没认出卡种。应答不足两字节同样算通信断了
        assertEquals(TransitResult.Lost(null), read(select to "断开"))
        assertEquals(TransitResult.Lost(null), read(select to "90"))

        assertEquals(
            TransitGap(TransitPart.BALANCE, TransitGap.Cause.MALFORMED),
            failedGap(read(select to "9000", balance to "9000")),
        )
        assertEquals(
            TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6982),
            failedGap(read(select to "9000", balance to "6982")),
        )
    }

    @Test fun keepsBalanceWhenCardInfoIsMalformedOrRefused() {
        val malformedNumber = publicInfo.replace(pan, "03100000B00000000001")
        val cases = listOf(
            "01029000" to TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED),
            malformedNumber to TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED),
            "6A82" to TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.REFUSED, sw = 0x6A82),
        )
        for ((reply, gap) in cases) {
            val card = cardOf(read(
                select to "9000", balance to balanceResponse, info to reply,
                "00B201C400" to record("20241229141740"),
                "00B202C400" to "6A83",
            ))
            assertEquals(reply, 2755L, card.balanceMinor)
            assertNull(reply, card.cardNumber)
            assertEquals(reply, listOf(gap), card.gaps)
            assertEquals(reply, 1, card.transactions.size)
        }
        // 卡号格式不对时，两个日期是各自独立的字段，照常给出
        val card = cardOf(read(
            select to "9000", balance to balanceResponse, info to malformedNumber, "00B201C400" to "6A83",
        ))
        assertEquals(LocalDate.of(2034, 2, 28), card.validUntil)
    }

    @Test fun stopsAfterCardInfoWhenTheCardIsRemoved() {
        val card = cardOf(read(select to "9000", balance to balanceResponse, info to "断开"))
        assertEquals(2755L, card.balanceMinor)
        assertNull(card.cardNumber)
        assertTrue(card.transactions.isEmpty())
        assertEquals(
            listOf(
                TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.LOST),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST),
            ),
            card.gaps,
        )
    }

    @Test fun zeroBalanceStaysReadableWhenTheOverdraftQueryIsRejected() {
        // 很多卡不支持 P1=02：回错误状态字或长度不对时，没有透支信息，余额照常是 0，后面照常读
        for (reply in listOf("6A86", "6D00", "6982", "00009000")) {
            val card = cardOf(read(
                select to "9000", balance to "000000009000", "805C020204" to reply,
                info to publicInfo, "00B201C400" to "6A83",
            ))
            assertEquals(reply, 0L, card.balanceMinor)
            assertEquals("3100000000000000001", card.cardNumber)
            assertTrue(card.gaps.isEmpty())
        }
    }

    @Test fun keepsBalanceNumberAndEarlierRecordsWhenARecordFails() {
        val first = "0002000000000001F409000000000001202412291417409000"
        val second = "00010000000000271002000000000002202412010930009000"
        val expected = listOf(
            "6A82" to TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6A82, read = 2),
            "6F00" to TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6F00, read = 2),
            "00809000" to TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.MALFORMED, read = 2),
            "断开" to TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, read = 2),
        )
        for ((failing, gap) in expected) {
            val card = cardOf(read(
                *prefix,
                "00B201C400" to first,
                "00B202C400" to second,
                "00B203C400" to failing,
            ))
            assertEquals(2755L, card.balanceMinor)
            assertEquals("3100000000000000001", card.cardNumber)
            assertEquals(LocalDate.of(2034, 2, 28), card.validUntil)
            assertEquals(2, card.transactions.size)
            assertEquals(LocalDateTime.of(2024, 12, 1, 9, 30), card.transactions[1].time)
            assertEquals(failing, listOf(gap), card.gaps)
        }
        // 第一条就失败：没有记录，但有标记，不当成「卡里没有记录」
        val none = cardOf(read(*prefix, "00B201C400" to "6A82"))
        assertTrue(none.transactions.isEmpty())
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6A82, read = 0)), none.gaps)
    }

    @Test fun handlesCorrectLengthAndChainedResponse() {
        // ISO/IEC 7816-4 的 6Cxx 和 61xx。续取命令也可能被要求调整 Le。
        val result = read(
            select to "6C30",
            "00A4040008A00000063201010530" to "9000",
            balance to "00006102",
            "00C0000002" to "6C02",
            "00C0000002" to "0AC39000",
            info to publicInfo,
            "00B201C400" to "6A83",
        )
        assertEquals(2755L, cardOf(result).balanceMinor)
    }

    @Test fun boundsRetriesAndRecognizesUnwrittenRecords() {
        // 卡一直要求重发：当成通信出了问题，还没认出卡种
        val retries = Array(8) { select to "6C00" }
        assertEquals(TransitResult.Lost(null), read(*retries))
        for (fill in listOf("00", "FF")) {
            val card = cardOf(read(*prefix, "00B201C400" to fill.repeat(23) + "9000"))
            assertTrue(card.transactions.isEmpty())
            assertTrue(card.gaps.isEmpty())
        }
    }

    @Test fun preservesUnsignedAmountsAndTransactionsWithUnavailableMetadata() {
        val invalidDates = publicInfo.replace("2024022920340228", "20230229203A1201")
        val card = cardOf(read(
            select to "9000", balance to balanceResponse, info to invalidDates,
            "00B201C400" to "0002000000FFFFFFFF7F000000000000202412292400009000",
            "00B202C400" to "00010000000000006306FFFFFFFFFFFFFFFFFFFF0000009000",
            "00B203C400" to "6A83",
        ))
        assertNull(card.validFrom)
        assertNull(card.validUntil)
        assertEquals(TransitTransaction(null, 4294967295L, TransitTransaction.Kind.OTHER, null), card.transactions[0])
        assertEquals(TransitTransaction(null, 99L, TransitTransaction.Kind.PURCHASE, null), card.transactions[1])
    }

    @Test fun processesAllTenSlotsAndRightPaddedPan() {
        val padded = publicInfo.replace(pan, "3100000000000000001F")
        val records = Array(10) { i ->
            val number = (i + 1).toString(16).padStart(2, '0')
            "00B2${number}C400" to "00010000000000000102000000000001202401010000009000"
        }
        val card = cardOf(read(select to "9000", balance to balanceResponse, info to padded, *records))
        assertEquals("3100000000000000001", card.cardNumber)
        assertEquals(10, card.transactions.size)
    }

    @Test fun decodesBalanceWithTheTopBitAsAFlag() {
        val expected = listOf(
            "00000064" to 100L,
            "80000064" to 100L,
            "FFFFFF9C" to -100L,
            "7FFFFF9C" to -100L,
            "000F4241" to 1000001L,
            "800006E0" to 1760L,
            "FFFFFF83" to -125L,
        )
        for ((raw, fen) in expected) assertEquals(raw, fen, decodeWalletBalance(raw.hexToByteArray()))
    }

    @Test fun showsNoBalanceOutsideThePlausibleRange() {
        fun readBalance(reply: String) = cardOf(read(
            select to "9000", balance to reply + "9000", info to publicInfo, "00B201C400" to "6A83",
        ))
        assertEquals(1760L, readBalance("800006E0").balanceMinor)
        assertEquals(1_000_000L, readBalance("000F4240").balanceMinor)
        assertEquals(-100_000L, readBalance("FFFE7960").balanceMinor)

        for (reply in listOf("000F4241", "FFFE795F")) {
            val card = readBalance(reply)
            assertNull(reply, card.balanceMinor)
            assertEquals(reply, listOf(TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE)), card.gaps)
            assertEquals(reply, "3100000000000000001", card.cardNumber)
        }

        // 余额不合常理、读卡信息时卡被拿开：一项能显示的都没有
        assertEquals(
            TransitResult.Lost(TransitScheme.T_UNION),
            read(select to "9000", balance to "000F42419000", info to "断开"),
        )
    }

    @Test fun recognizesRechargeAndPurchaseTypeCodes() {
        val card = cardOf(read(
            *prefix,
            "00B201C400" to record("20241203100000", type = "01"),
            "00B202C400" to record("20241202100000", type = "05"),
            "00B203C400" to record("20241201100000", type = "03"),
            "00B204C400" to "6A83",
        ))
        assertEquals(
            listOf(TransitTransaction.Kind.RECHARGE, TransitTransaction.Kind.PURCHASE, TransitTransaction.Kind.OTHER),
            card.transactions.map { it.kind },
        )
    }

    @Test fun skipsTheOverdraftQueryForCardsWithoutIt() {
        val variant = object : WalletVariant by TUnionWallet {
            override val queriesOverdraft = false
        }
        val card = cardOf(readWith(
            variant, select to "9000", balance to "000000009000", info to publicInfo, "00B201C400" to "6A83",
        ))
        assertEquals(0L, card.balanceMinor)
    }

    private val multiFile = object : WalletVariant by TUnionWallet {
        override val recordFiles = listOf(0x18, 0x10, 0x1A, 0x06)
    }

    @Test fun mergesSeveralRecordFilesNewestFirstWithoutDuplicates() {
        val newest = "20241203100000"
        val middle = "20241202100000"
        val oldest = "20241201100000"
        val card = cardOf(readWith(
            multiFile, *prefix,
            "00B201C400" to record(newest),
            "00B202C400" to record(oldest, amount = 300),
            "00B203C400" to "6A83",
            "00B2018400" to "6A82",
            "00B201D400" to record("00000000000000", amount = 7),
            "00B202D400" to record(middle, amount = 200),
            // 交易序号不同、其余完全相同：同一笔
            "00B203D400" to record(oldest, amount = 300, serial = "0099"),
            "00B204D400" to "6A83",
            "00B2013400" to "6A82",
        ))
        assertEquals(
            listOf(LocalDateTime.of(2024, 12, 3, 10, 0), LocalDateTime.of(2024, 12, 2, 10, 0), LocalDateTime.of(2024, 12, 1, 10, 0), null),
            card.transactions.map { it.time },
        )
        assertEquals(listOf(100L, 200L, 300L, 7L), card.transactions.map { it.amountMinor })
        assertTrue(card.gaps.isEmpty())
    }

    @Test fun treatsLaterRecordFilesAsOptionalUntilTheCardIsRemoved() {
        val card = cardOf(readWith(
            multiFile, *prefix,
            "00B201C400" to record("20241203100000"),
            "00B202C400" to "6A83",
            // 后面的文件被拒绝或长度不对：这个文件到此为止，不算缺口
            "00B2018400" to "6982",
            "00B201D400" to record("20241202100000"),
            "00B202D400" to "00809000",
            "00B2013400" to record("20241201100000"),
            "00B2023400" to "6A83",
        ))
        assertEquals(3, card.transactions.size)
        assertTrue(card.gaps.isEmpty())

        val lost = cardOf(readWith(
            multiFile, *prefix,
            "00B201C400" to record("20241203100000"),
            "00B202C400" to "6A83",
            "00B2018400" to "6A82",
            "00B201D400" to record("20241204100000", amount = 400),
            // 和第一个文件里那条只差交易序号：同一笔
            "00B202D400" to record("20241203100000", serial = "0099"),
            "00B203D400" to "断开",
        ))
        // 断开前读到的几个文件照样合并：去重，按时间从新到旧
        assertEquals(
            listOf(LocalDateTime.of(2024, 12, 4, 10, 0), LocalDateTime.of(2024, 12, 3, 10, 0)),
            lost.transactions.map { it.time },
        )
        assertEquals(listOf(400L, 100L), lost.transactions.map { it.amountMinor })
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, read = 3)), lost.gaps)
        assertEquals(2755L, lost.balanceMinor)
    }

    @Test fun stopsBeforeTheNextRecordFileWhenOutOfTime() {
        var checks = 0
        val card = cardOf(readWith(
            multiFile, *prefix,
            "00B201C400" to record("20241203100000"),
            "00B202C400" to "6A83",
            outOfTime = { checks++ >= 1 },
        ))
        assertEquals(1, card.transactions.size)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME, read = 1)), card.gaps)
    }

    @Test fun keepsTheTwentyNewestMergedRecords() {
        val files = listOf("C4", "84", "D4")
        val exchanges = mutableListOf(*prefix)
        for ((f, p2) in files.withIndex()) {
            for (n in 1..10) {
                val day = (f * 10 + n).toString().padStart(2, '0')
                exchanges += "00B2${n.toString(16).padStart(2, '0').uppercase()}${p2}00" to record("202411${day}120000")
            }
        }
        exchanges += "00B2013400" to "6A82"
        val card = cardOf(readWith(multiFile, *exchanges.toTypedArray()))
        assertEquals(MAX_TRANSACTIONS, card.transactions.size)
        assertEquals((30 downTo 11).toList(), card.transactions.map { it.time?.dayOfMonth })
    }

    /** 选应用时就带出卡信息的卡；[walletGap] 不为 null 时钱包没进去。 */
    private fun openedWithInfo(info: WalletInfo, walletGap: TransitGap? = null) = object : WalletVariant by TUnionWallet {
        override fun open(apdu: ApduTransport): WalletOpen = WalletOpen.Opened(info, walletGap)
    }

    private val earlyInfo = WalletInfo("5100001234", null, LocalDate.of(2030, 12, 31))

    @Test fun showsCardInfoFromSelectionWhenTheBalanceIsMissing() {
        val unselected = cardOf(
            readWith(openedWithInfo(earlyInfo, walletGap = TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6A82))),
        )
        assertEquals("5100001234", unselected.cardNumber)
        assertNull(unselected.balanceMinor)
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6A82),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6A82, skipped = true),
            ),
            unselected.gaps,
        )

        val refused = cardOf(readWith(openedWithInfo(earlyInfo), balance to "6985"))
        assertEquals(LocalDate.of(2030, 12, 31), refused.validUntil)
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6985),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6985, skipped = true),
            ),
            refused.gaps,
        )

        val removed = cardOf(readWith(openedWithInfo(earlyInfo), balance to "断开"))
        assertEquals("5100001234", removed.cardNumber)
        assertEquals(TransitGap.Cause.LOST, removed.gaps.single { it.part == TransitPart.TRANSACTIONS }.cause)
        // 余额没读成就没有去读记录：记录的缺口标明是没去读，不是读的时候断的
        assertTrue(removed.gaps.single { it.part == TransitPart.TRANSACTIONS }.skipped)

        // 卡信息里一项能显示的都没有：和没有卡信息一样整体失败
        val empty = WalletInfo.missing(TransitGap.Cause.MALFORMED)
        val failed = (readWith(openedWithInfo(empty), balance to "6985") as WalletRead.Recognized).result
        assertEquals(
            TransitResult.Failed(TransitScheme.T_UNION, TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6985)),
            failed,
        )
    }

    @Test fun `facts and notices from the card info reach the card even without a balance`() {
        val facts = listOf(TransitFact(TransitFactKey.CITY_CODE, TransitFactValue.Code("7100")))
        val notices = listOf(TransitNotice.CITY_UNION_SERIAL)
        val info = WalletInfo(null, null, null, facts = facts, notices = notices)

        val read = cardOf(readWith(openedWithInfo(info), balance to balanceResponse, "00B201C400" to "6A83"))
        assertEquals(facts, read.facts)
        assertEquals(notices, read.notices)

        // 只有事实行也算读到了能显示的东西：余额被拒时照样列出这张卡
        val refused = cardOf(readWith(openedWithInfo(info), balance to "6985"))
        assertNull(refused.balanceMinor)
        assertEquals(facts, refused.facts)
        assertEquals(notices, refused.notices)
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6985),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6985, skipped = true),
            ),
            refused.gaps,
        )
    }

    @Test fun usesCardInfoFromSelectionWithoutReadingItAgain() {
        val card = cardOf(readWith(openedWithInfo(earlyInfo), balance to balanceResponse, "00B201C400" to "6A83"))
        assertEquals("5100001234", card.cardNumber)
        assertEquals(2755L, card.balanceMinor)
        assertTrue(card.gaps.isEmpty())
    }
}
