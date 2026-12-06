package dev.toolbox.core.nfc.transit

import dev.toolbox.core.nfc.apdu.ApduLostException
import java.io.IOException
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CepasReaderTest {
    private val select = "00A4000002400000"
    private val selectShort = "00A40000024000"
    private val readPurse = "9032030000"
    private val readPurseLong = "903203000000"

    private fun history(start: Int) = "9032030001%02X00".format(start)

    private fun historyShort(start: Int) = "9032030001%02X".format(start)

    /** 一串「命令 → 响应」的回放：命令不符或多发都算失败。响应写「断开」时抛通信异常。 */
    private class Replay(exchanges: Array<out Pair<String, String>>) : ApduTransport {
        private val remaining = exchanges.iterator()
        val sent = mutableListOf<String>()

        override fun transceive(command: ByteArray): ByteArray {
            val hex = command.toHexString().uppercase()
            sent += hex
            if (!remaining.hasNext()) throw AssertionError("多余的 APDU：$hex")
            val (expected, response) = remaining.next()
            assertArrayEquals(expected.hexToByteArray(), command)
            if (response == "断开") throw IOException()
            return response.hexToByteArray()
        }

        fun assertDone() = assertTrue("卡片回放尚有未发出的命令", !remaining.hasNext())
    }

    private var opened = 0
    private var sent: List<String> = emptyList()

    private fun read(vararg exchanges: Pair<String, String>, outOfTime: () -> Boolean = { false }): WalletRead {
        val replay = Replay(exchanges)
        val result = CepasReader.read(replay, outOfTime) { opened++ }
        replay.assertDone()
        sent = replay.sent
        return result
    }

    private fun resultOf(read: WalletRead): TransitResult = (read as WalletRead.Recognized).result

    private fun cardOf(read: WalletRead): TransitCard = (resultOf(read) as TransitResult.Success).cards.single()

    /** 认卡的两步都过。 */
    private fun recognized(purse: String) = arrayOf(select to "9000", readPurse to purse + "9000")

    /**
     * 自造的 3 号钱包（95 字节，和实卡一样长）：版本 02、状态 01、余额 3 字节、自动充值金额、卡号 8 字节、芯片序列号、
     * 到期日的天数 2 字节、创建日和最近一次充值的几项、记录条数、发卡方数据长度 32、最近一笔的参考号、
     * 最近一笔（16 字节）、发卡方数据和最后一个字节。
     */
    private fun purse(
        balance: String = "000346",
        number: String = "1009876543210123",
        days: String = "2393",
        count: String = "1E",
        latest: String = "00".repeat(16),
    ) = "0201" + balance + "000000" + number + "00".repeat(8) + days + "1B03" + "00".repeat(12) + count + "20" + "00000000" +
        latest + "00".repeat(33)

    /** 16 字节的一条记录：类型、金额（24 位补码）、从 1995-01-01 0 点起的秒数、8 个字符。 */
    private fun record(type: Int = 0x30, amount: Long, time: LocalDateTime?, note: String = "        "): String {
        val seconds = time?.let { Duration.between(LocalDateTime.of(1995, 1, 1, 0, 0), it).seconds } ?: 0L
        return ("%02X%06X%08X".format(type, amount and 0xFF_FFFF, seconds) + note.toByteArray(Charsets.US_ASCII).toHexString()).uppercase()
    }

    /** 两条照布局排的记录：一笔 1.87 元的地铁（带进出站文字），一笔 20 元的充值（文字全是空格）。 */
    private val ride = "30FFFF4536DBA1884141412D42424220"
    private val topUp = "750007D036DD87DC2020202020202020"

    @Test fun `the made-up purse and records have the real lengths`() {
        assertEquals(95, purse().length / 2)
        assertEquals(CEPAS_RECORD_SIZE, ride.length / 2)
        assertEquals(ride, record(0x30, -187, LocalDateTime.of(2024, 3, 1, 8, 30), "AAA-BBB "))
    }

    // ── 对照 ──

    @Test fun `reads an EZ-Link purse laid out from a public real-world card`() {
        // 公开资料里一张真实卡的解析结果（https://github.com/billbsing/RDM8800-EZ-Link）：那里只有解析后的值，
        // 这里的字节是照布局排的。卡号除了发卡方的开头 100 都换成了别的数字（这种卡号没有已知的校验规则）
        val card = cardOf(read(*recognized(purse(balance = "000346", number = "1007462851026417", days = "2393")), history(0) to "9000"))
        assertEquals(TransitScheme.EZ_LINK, card.scheme)
        assertEquals("1007462851026417", card.cardNumber)
        // 8.38 新元
        assertEquals(838L, card.balanceMinor)
        assertEquals(LocalDate.of(2019, 12, 8), card.validUntil)
        assertNull(card.validFrom)
        assertEquals(listOf(TransitNotice.CEPAS_ACCOUNT_BASED), card.notices)
        assertTrue(card.gaps.isEmpty())
        assertTrue(card.transactions.isEmpty())
        assertEquals(1, opened)
    }

    // ── 完整流程和记录 ──

    @Test fun `reads the purse and the history and puts the newest record first`() {
        val card = cardOf(read(*recognized(purse(count = "02")), history(0) to ride + topUp + "9000"))
        assertEquals(
            listOf(
                TransitTransaction(LocalDateTime.of(2024, 3, 2, 19, 5), 2000, TransitTransaction.Kind.RECHARGE, null),
                TransitTransaction(LocalDateTime.of(2024, 3, 1, 8, 30), 187, TransitTransaction.Kind.PURCHASE, null, note = "AAA-BBB"),
            ),
            card.transactions,
        )
        assertTrue(card.gaps.isEmpty())
        // 卡里记的两条一批就取完了：没有第二批
        assertEquals(listOf(select, readPurse, history(0)), sent)
        assertEquals(1, opened)
    }

    @Test fun `a second batch picks up where the first one ended and the newest twenty are kept`() {
        val start = LocalDateTime.of(2024, 3, 1, 6, 0)
        val records = List(30) { i -> record(amount = -(100L + i), time = start.plusHours(i.toLong())) }
        val card = cardOf(
            read(
                *recognized(purse(count = "1E")),
                history(0) to records.take(15).joinToString("") + "9000",
                history(15) to records.drop(15).joinToString("") + "9000",
            ),
        )
        assertTrue(sent.contains("90320300010F00"))
        assertEquals(MAX_TRANSACTIONS, card.transactions.size)
        assertEquals((29 downTo 10).map { start.plusHours(it.toLong()) }, card.transactions.map { it.time })
        assertEquals((29 downTo 10).map { 100L + it }, card.transactions.map { it.amountMinor })
        assertTrue(card.gaps.isEmpty())
    }

    @Test fun `no second batch is asked for when the first one is empty or already has every record`() {
        val empty = cardOf(read(*recognized(purse(count = "1E")), history(0) to "9000"))
        assertTrue(empty.transactions.isEmpty())
        assertTrue(empty.gaps.isEmpty())
        assertEquals(3, sent.size)

        val full = cardOf(read(*recognized(purse(count = "01")), history(0) to ride + topUp + "9000"))
        assertEquals(2, full.transactions.size)
        assertEquals(3, sent.size)
    }

    @Test fun `records without a time go after the dated ones`() {
        val undated = record(amount = -50, time = null)
        val card = cardOf(read(*recognized(purse(count = "03")), history(0) to undated + ride + topUp + "9000"))
        assertEquals(listOf(LocalDateTime.of(2024, 3, 2, 19, 5), LocalDateTime.of(2024, 3, 1, 8, 30), null), card.transactions.map { it.time })
    }

    @Test fun `blank record slots are skipped`() {
        val card = cardOf(read(*recognized(purse(count = "04")), history(0) to "00".repeat(16) + ride + "FF".repeat(16) + topUp + "9000"))
        assertEquals(2, card.transactions.size)
        assertTrue(card.gaps.isEmpty())
    }

    // ── 钱包 ──

    @Test fun `the balance is a signed number and an implausible one is left out`() {
        assertEquals(-150L, cardOf(read(*recognized(purse(balance = "FFFF6A")), history(0) to "9000")).balanceMinor)

        val wild = cardOf(read(*recognized(purse(balance = "7FFFFF", count = "02")), history(0) to ride + topUp + "9000"))
        assertNull(wild.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE)), wild.gaps)
        // 记录照常读
        assertEquals(2, wild.transactions.size)
        assertEquals("1009876543210123", wild.cardNumber)
    }

    @Test fun `the plausible balance range runs from minus 100 to 1000 dollars`() {
        fun balance(raw: String) = parseCepasPurse(purse(balance = raw).hexToByteArray()).balanceMinor
        assertEquals(-10_000L, balance("FFD8F0"))
        assertNull(balance("FFD8EF"))
        assertEquals(100_000L, balance("0186A0"))
        assertNull(balance("0186A1"))
        assertEquals(0L, balance("000000"))
    }

    @Test fun `the scheme follows the start of the card number`() {
        fun parse(number: String) = parseCepasPurse(purse(number = number).hexToByteArray())
        assertEquals(TransitScheme.EZ_LINK, parse("1009876543210123").scheme)
        assertEquals(TransitScheme.NETS_FLASHPAY, parse("1119876543210123").scheme)
        // 开头归属有两种说法的，只说是新加坡的 CEPAS 卡
        assertEquals(TransitScheme.CEPAS_OTHER, parse("8009876543210123").scheme)
        assertEquals("8009876543210123", parse("8009876543210123").cardNumber)
        assertTrue(parse("8009876543210123").gaps.isEmpty())
    }

    @Test fun `a card number that is not sixteen digits is left out`() {
        for (number in listOf("10098765432A0123", "0000000000000000")) {
            val card = cardOf(read(*recognized(purse(number = number)), history(0) to "9000"))
            assertNull(number, card.cardNumber)
            assertEquals(TransitScheme.CEPAS_OTHER, card.scheme)
            assertEquals(listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED)), card.gaps)
            // 余额、到期日照常
            assertEquals(838L, card.balanceMinor)
            assertEquals(LocalDate.of(2019, 12, 8), card.validUntil)
        }
    }

    @Test fun `an expiry of zero days means no expiry`() {
        val card = cardOf(read(*recognized(purse(days = "0000")), history(0) to "9000"))
        assertNull(card.validUntil)
        assertNull(card.validFrom)
        assertTrue(card.gaps.isEmpty())
    }

    @Test fun `the expiry counts days from 1 January 1995`() {
        assertEquals(LocalDate.of(1995, 1, 2), parseCepasPurse(purse(days = "0001").hexToByteArray()).validUntil)
        assertEquals(LocalDate.of(2024, 3, 1), parseCepasPurse(purse(days = "299C").hexToByteArray()).validUntil)
    }

    // ── 认卡 ──

    @Test fun `a purse that only takes the six-byte form is read that way`() {
        val card = cardOf(read(select to "9000", readPurse to "6700", readPurseLong to purse() + "9000", history(0) to "9000"))
        assertEquals(838L, card.balanceMinor)
        assertEquals(listOf(select, readPurse, readPurseLong, history(0)), sent)
    }

    @Test fun `a purse file that only takes the select without a length byte is selected that way`() {
        val card = cardOf(read(select to "6700", selectShort to "9000", readPurse to purse() + "9000", history(0) to "9000"))
        assertEquals(TransitScheme.EZ_LINK, card.scheme)
        assertEquals(listOf(select, selectShort, readPurse, history(0)), sent)
    }

    @Test fun `a short purse or a refused read means this is not a CEPAS card`() {
        for (reply in listOf("00".repeat(40) + "9000", "6D00", "00".repeat(62) + "9000", "6A82")) {
            assertEquals(reply, WalletRead.Absent, read(select to "9000", readPurse to reply))
        }
        // 两种写法都被拒
        assertEquals(WalletRead.Absent, read(select to "9000", readPurse to "6700", readPurseLong to "6700"))
        assertEquals(0, opened)
    }

    @Test fun `sixty-three bytes of purse are enough`() {
        val card = cardOf(read(select to "9000", readPurse to purse().take(126) + "9000", history(0) to "9000"))
        assertEquals(838L, card.balanceMinor)
    }

    @Test fun `a card without the purse file is not a CEPAS card`() {
        for (reply in listOf("6A82", "6D00", "6E00", "6982")) {
            assertEquals(reply, WalletRead.Absent, read(select to reply))
        }
        assertEquals(WalletRead.Absent, read(select to "6700", selectShort to "6A82"))
        assertEquals(0, opened)
    }

    @Test fun `silence before the card is recognised is left to the caller`() {
        for (exchanges in listOf(arrayOf(select to "断开"), arrayOf(select to "9000", readPurse to "断开"))) {
            try {
                read(*exchanges)
                fail("认出之前断开应当抛给调用方")
            } catch (_: ApduLostException) {
                // 期望的结果
            }
        }
        assertEquals(0, opened)
    }

    // ── 记录没读成 ──

    @Test fun `a refused history falls back to the latest record kept in the purse`() {
        val card = cardOf(
            read(*recognized(purse(latest = ride)), history(0) to "6700", historyShort(0) to "6700"),
        )
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x6700)), card.gaps)
        assertEquals(
            listOf(TransitTransaction(LocalDateTime.of(2024, 3, 1, 8, 30), 187, TransitTransaction.Kind.PURCHASE, null, note = "AAA-BBB")),
            card.transactions,
        )
        assertEquals(838L, card.balanceMinor)
    }

    @Test fun `without a latest record in the purse a refused history leaves no records`() {
        val card = cardOf(read(*recognized(purse()), history(0) to "6982"))
        assertTrue(card.transactions.isEmpty())
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x6982)), card.gaps)
    }

    @Test fun `a history read only without the length byte tries the length byte again for the second batch`() {
        val start = LocalDateTime.of(2024, 3, 1, 6, 0)
        val records = List(4) { i -> record(amount = -100, time = start.plusHours(i.toLong())) }
        val card = cardOf(
            read(
                *recognized(purse(count = "04", latest = ride)),
                history(0) to "6700",
                historyShort(0) to records.take(2).joinToString("") + "9000",
                history(2) to "6700",
                historyShort(2) to records.drop(2).joinToString("") + "9000",
            ),
        )
        // 记录读到了就不用钱包里的那一条
        assertEquals((3 downTo 0).map { start.plusHours(it.toLong()) }, card.transactions.map { it.time })
        assertTrue(card.gaps.isEmpty())

        // 第二批两种写法都被拒：第一批留着
        val refused = cardOf(
            read(
                *recognized(purse(count = "04")),
                history(0) to "6700",
                historyShort(0) to records.take(2).joinToString("") + "9000",
                history(2) to "6700",
                historyShort(2) to "6700",
            ),
        )
        assertEquals(2, refused.transactions.size)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x6700, read = 2)), refused.gaps)
    }

    @Test fun `a second batch answered with a length to use still starts after the first batch`() {
        // 第一批只认不带长度字节的写法；第二批卡回 6C20，重发时只能换掉末尾的长度字节，起始号 02 不能动
        val start = LocalDateTime.of(2024, 3, 1, 6, 0)
        val records = List(4) { i -> record(amount = -100, time = start.plusHours(i.toLong())) }
        val card = cardOf(
            read(
                *recognized(purse(count = "04")),
                history(0) to "6700",
                historyShort(0) to records.take(2).joinToString("") + "9000",
                history(2) to "6C20",
                "90320300010220" to records.drop(2).joinToString("") + "9000",
            ),
        )
        assertEquals((3 downTo 0).map { start.plusHours(it.toLong()) }, card.transactions.map { it.time })
        assertTrue(card.gaps.isEmpty())
        assertEquals(listOf(select, readPurse, history(0), historyShort(0), history(2), "90320300010220"), sent)
    }

    @Test fun `a history that is not whole records keeps the whole ones`() {
        val card = cardOf(read(*recognized(purse(count = "1E")), history(0) to ride + topUp + "00".repeat(8) + "9000"))
        assertEquals(2, card.transactions.size)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.MALFORMED, read = 2)), card.gaps)
        // 格式不对就不再取第二批
        assertEquals(3, sent.size)
    }

    @Test fun `a failed second batch keeps the first one`() {
        val first = ride + topUp
        val refused = cardOf(read(*recognized(purse(count = "1E")), history(0) to first + "9000", history(2) to "6A83"))
        assertEquals(2, refused.transactions.size)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x6A83, read = 2)), refused.gaps)

        val lost = cardOf(read(*recognized(purse(count = "1E")), history(0) to first + "9000", history(2) to "断开"))
        assertEquals(2, lost.transactions.size)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, read = 2)), lost.gaps)

        val ragged = cardOf(read(*recognized(purse(count = "1E")), history(0) to first + "9000", history(2) to ride + "0000" + "9000"))
        assertEquals(3, ragged.transactions.size)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.MALFORMED, read = 3)), ragged.gaps)
    }

    @Test fun `a card lifted while the history is read keeps the purse`() {
        val card = cardOf(read(*recognized(purse(latest = topUp)), history(0) to "断开"))
        assertEquals(838L, card.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST)), card.gaps)
        // 钱包里的最近一笔是断开之前就到手的
        assertEquals(listOf(2000L), card.transactions.map { it.amountMinor })
    }

    @Test fun `a card with nothing to show lifted while the history is read is lost`() {
        fun junk(latest: String = "00".repeat(16)) = purse(balance = "7FFFFF", number = "FFFFFFFFFFFFFFFF", days = "0000", latest = latest)
        assertEquals(TransitResult.Lost(TransitScheme.CEPAS_OTHER), resultOf(read(*recognized(junk()), history(0) to "断开")))
        // 被拒绝不算拿开：把读到的怪数和原因说出来
        val refused = cardOf(read(*recognized(junk()), history(0) to "6982"))
        assertNull(refused.balanceMinor)
        assertEquals(
            listOf(TransitPart.BALANCE, TransitPart.CARD_INFO, TransitPart.TRANSACTIONS),
            refused.gaps.map { it.part },
        )
        // 钱包里有最近一笔，就照样显示
        val withLatest = cardOf(read(*recognized(junk(latest = ride)), history(0) to "断开"))
        assertEquals(1, withLatest.transactions.size)
    }

    @Test fun `the history is not read once the total budget is spent`() {
        val card = cardOf(read(*recognized(purse(latest = ride)), outOfTime = { true }))
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME)), card.gaps)
        assertEquals(1, card.transactions.size)
        assertEquals(listOf(select, readPurse), sent)
    }

    @Test fun `the second batch is not asked for once the total budget is spent`() {
        var batches = 0
        val card = cardOf(
            read(*recognized(purse(count = "1E")), history(0) to ride + topUp + "9000", outOfTime = { batches++ > 0 }),
        )
        assertEquals(2, card.transactions.size)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME, read = 2)), card.gaps)
        assertEquals(3, sent.size)
    }

    // ── 一条记录 ──

    @Test fun `the direction of a record follows the sign of its amount`() {
        fun parse(type: Int, amount: Long) = parseCepasRecord(record(type, amount, LocalDateTime.of(2024, 3, 1, 8, 30)).hexToByteArray())
        assertEquals(TransitTransaction.Kind.PURCHASE, parse(0x75, -200).kind)
        assertEquals(200L, parse(0x75, -200).amountMinor)
        assertEquals(TransitTransaction.Kind.RECHARGE, parse(0x30, 200).kind)
        assertEquals(200L, parse(0x30, 200).amountMinor)
        // 金额是 0 时才看类型码
        for (type in listOf(0x75, 0x03)) assertEquals(TransitTransaction.Kind.RECHARGE, parse(type, 0).kind)
        for (type in listOf(0x30, 0x31, 0x01, 0x04)) assertEquals(TransitTransaction.Kind.PURCHASE, parse(type, 0).kind)
        for (type in listOf(0xF0, 0x05, 0x76, 0x10)) assertEquals(TransitTransaction.Kind.OTHER, parse(type, 0).kind)
        assertEquals(0L, parse(0xF0, 0).amountMinor)
        // 24 位补码的两头
        assertEquals(8_388_608L, parse(0x30, -8_388_608).amountMinor)
        assertEquals(8_388_607L, parse(0x30, 8_388_607).amountMinor)
    }

    @Test fun `the time of a record is Singapore wall clock time counted from 1995`() {
        fun time(seconds: String) = parseCepasRecord(("30FFFF45" + seconds + "2020202020202020").hexToByteArray()).time
        assertNull(time("00000000"))
        // 直接加秒数，不换时区：第一秒就是 1995-01-01 00:00:01，不差 8 小时
        assertEquals(LocalDateTime.of(1995, 1, 1, 0, 0, 1), time("00000001"))
        assertEquals(LocalDateTime.of(2024, 3, 1, 8, 30), time("36DBA188"))
        assertEquals(LocalDateTime.of(2131, 2, 7, 6, 28, 15), time("FFFFFFFF"))
    }

    @Test fun `the eight characters of a record are kept only when they are printable`() {
        fun note(text: String) = parseCepasRecord(("30FFFF4536DBA188" + text).hexToByteArray()).note
        assertEquals("AAA-BBB", note("4141412D42424220"))
        assertEquals("BUS 174", note("4255532031373420"))
        assertEquals("SVC", note("2053564320202020"))
        // 全是空格、带控制字符或不是 ASCII 的都不给
        assertNull(note("2020202020202020"))
        assertNull(note("4141410042424220"))
        assertNull(note("414141" + "7F" + "42424220"))
        assertNull(note("414141" + "80" + "42424220"))
        assertEquals("~", note("7E20202020202020"))
    }

    @Test fun `CEPAS cards are only tried on type B tags`() {
        assertEquals(setOf(TransitTech.ISO_DEP_B), CEPAS_TECHS)
    }
}
