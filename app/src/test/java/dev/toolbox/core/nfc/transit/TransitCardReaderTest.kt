package dev.toolbox.core.nfc.transit

import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitCardReaderTest {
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

    private fun read(vararg exchanges: Pair<String, String>): TransitResult {
        val remaining = exchanges.iterator()
        val result = TransitCardReader.read { actual ->
            if (!remaining.hasNext()) throw AssertionError("多余的 APDU：${actual.toHexString()}")
            val (command, response) = remaining.next()
            assertArrayEquals(command.hexToByteArray(), actual)
            if (response == "断开") throw IOException()
            response.hexToByteArray()
        }
        assertTrue("卡片回放尚有未发出的命令", !remaining.hasNext())
        return result
    }

    @Test fun readsWalletAndReturnsTransactionsInCyclicFileOrder() {
        val card = (read(
            *prefix,
            "00B201C400" to "0002000000000001F409000000000001202412291417409000",
            "00B202C400" to "00010000000000271002000000000002202412010930009000",
            "00B203C400" to "6A83",
        ) as TransitResult.Success).card

        assertEquals(TransitScheme.T_UNION, card.scheme)
        assertEquals("3100000000000000001", card.cardNumber)
        assertEquals(2755L, card.balanceFen)
        assertEquals(LocalDate.of(2024, 2, 29), card.validFrom)
        assertEquals(LocalDate.of(2034, 2, 28), card.validUntil)
        assertEquals(listOf(
            TransitTransaction(LocalDateTime.of(2024, 12, 29, 14, 17, 40), 500,
                TransitTransaction.Kind.PURCHASE, "000000000001"),
            TransitTransaction(LocalDateTime.of(2024, 12, 1, 9, 30), 10000,
                TransitTransaction.Kind.RECHARGE, "000000000002"),
        ), card.transactions)
        assertNull(card.transactionsError)
    }

    @Test fun readsSignedAndSeparateOverdraftBalances() {
        val tail = arrayOf(info to publicInfo, "00B201C400" to "6A83")
        val signed = read(select to "9000", balance to "FFFFFF839000", *tail) as TransitResult.Success
        assertEquals(-125L, signed.card.balanceFen)

        // JT/T 978.2 附录 C 的 GET BALANCE，P1=02 查已透支金额。
        for (debt in listOf(0, 125)) {
            val response = debt.toString(16).padStart(8, '0') + "9000"
            val split = read(select to "9000", balance to "000000009000", "805C020204" to response, *tail)
            assertEquals(-debt.toLong(), (split as TransitResult.Success).card.balanceFen)
        }
    }

    @Test fun identifiesOnlyMissingApplicationAsUnsupported() {
        assertEquals(TransitResult.NotTransitCard, read(select to "6A82"))
        val error = read(select to "6985") as TransitResult.Failed
        assertTrue(error.reason.contains("选择") && error.reason.contains("6985"))
    }

    @Test fun reportsStageOfIoStatusLengthAndFormatFailures() {
        val cases = listOf(
            read(select to "9000", balance to "断开") to "余额",
            read(select to "9000", balance to "9000") to "余额",
            read(select to "90") to "选择",
            read(select to "9000", balance to balanceResponse, info to "01029000") to "公共应用信息",
            read(select to "9000", balance to balanceResponse, info to publicInfo.replace(pan, "03100000B00000000001")) to "卡号",
            read(select to "9000", balance to "000000009000", "805C020204" to "断开") to "已透支金额",
        )
        for ((result, detail) in cases) assertTrue((result as TransitResult.Failed).reason.contains(detail))
    }

    @Test fun zeroBalanceStaysReadableWhenTheOverdraftQueryIsRejected() {
        // 很多卡不支持 P1=02：回错误状态字或长度不对时，没有透支信息，余额照常是 0，后面照常读
        for (reply in listOf("6A86", "6D00", "6982", "00009000")) {
            val card = (read(
                select to "9000", balance to "000000009000", "805C020204" to reply,
                info to publicInfo, "00B201C400" to "6A83",
            ) as TransitResult.Success).card
            assertEquals(reply, 0L, card.balanceFen)
            assertEquals("3100000000000000001", card.cardNumber)
            assertNull(card.transactionsError)
        }
    }

    @Test fun keepsBalanceNumberAndEarlierRecordsWhenARecordFails() {
        val first = "0002000000000001F409000000000001202412291417409000"
        val second = "00010000000000271002000000000002202412010930009000"
        for ((failing, detail) in listOf("6A82" to "6A82", "6F00" to "6F00", "00809000" to "第 3 条", "断开" to "第 3 条")) {
            val card = (read(
                *prefix,
                "00B201C400" to first,
                "00B202C400" to second,
                "00B203C400" to failing,
            ) as TransitResult.Success).card
            assertEquals(2755L, card.balanceFen)
            assertEquals("3100000000000000001", card.cardNumber)
            assertEquals(LocalDate.of(2034, 2, 28), card.validUntil)
            assertEquals(2, card.transactions.size)
            assertEquals(LocalDateTime.of(2024, 12, 1, 9, 30), card.transactions[1].time)
            val error = card.transactionsError
            assertTrue("$failing → $error", error != null && error.contains(detail))
        }
        // 第一条就失败：没有记录，但有标记，不当成「卡里没有记录」
        val none = (read(*prefix, "00B201C400" to "6A82") as TransitResult.Success).card
        assertTrue(none.transactions.isEmpty())
        assertTrue(none.transactionsError!!.contains("第 1 条"))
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
        assertEquals(2755L, (result as TransitResult.Success).card.balanceFen)
    }

    @Test fun boundsRetriesAndRecognizesUnwrittenRecords() {
        val retries = Array(8) { select to "6C00" }
        val failure = read(*retries) as TransitResult.Failed
        assertTrue(failure.reason.contains("选择"))
        for (fill in listOf("00", "FF")) {
            val card = (read(*prefix, "00B201C400" to fill.repeat(23) + "9000") as TransitResult.Success).card
            assertTrue(card.transactions.isEmpty())
        }
    }

    @Test fun preservesUnsignedAmountsAndTransactionsWithUnavailableMetadata() {
        val invalidDates = publicInfo.replace("2024022920340228", "20230229203A1201")
        val card = (read(
            select to "9000", balance to balanceResponse, info to invalidDates,
            "00B201C400" to "0002000000FFFFFFFF7F000000000000202412292400009000",
            "00B202C400" to "00010000000000006306FFFFFFFFFFFFFFFFFFFF0000009000",
            "00B203C400" to "6A83",
        ) as TransitResult.Success).card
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
        val card = (read(select to "9000", balance to balanceResponse, info to padded, *records) as TransitResult.Success).card
        assertEquals("3100000000000000001", card.cardNumber)
        assertEquals(10, card.transactions.size)
    }
}
