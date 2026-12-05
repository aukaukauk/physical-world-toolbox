package dev.toolbox.core.nfc.transit

import dev.toolbox.core.nfc.apdu.ApduLostException
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class Ksx6924ReaderTest {
    private val tmoneySelect = "00A4040007D410000003000100"
    private val cashbeeSelect = "00A4040007D410000014000100"
    private val balance = "904C000004"

    private fun record(n: Int) = "00B2%02X2400".format(n)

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

    private fun read(
        card: Ksx6924Card,
        vararg exchanges: Pair<String, String>,
        outOfTime: () -> Boolean = { false },
    ): WalletRead {
        val replay = Replay(exchanges)
        val result = Ksx6924Reader.read(replay, card, outOfTime) { opened++ }
        replay.assertDone()
        return result
    }

    private fun resultOf(read: WalletRead): TransitResult = (read as WalletRead.Recognized).result

    private fun cardOf(read: WalletRead): TransitCard = (resultOf(read) as TransitResult.Success).cards.single()

    /**
     * 自造的钱包信息（47 字节）：卡类型、加密算法、密钥版本、发卡方、卡号 8 字节、认证 ID 5 字节、启用日、有效期、
     * 用户类别和其余字段。
     */
    private fun purse(
        type: String = "00",
        issuer: String = "08",
        number: String = "1234567890123456",
        from: String = "20240418",
        until: String = "20290417",
    ) = type + "1001" + issuer + number + "1357924680" + from + until + "0100" + "0007A120" + "0000" + "00".repeat(14)

    /** 选应用的应答：FCI 模板里只有钱包信息一项。 */
    private fun fci(purse: String): String {
        val len = purse.length / 2
        return "6F%02XB0%02X".format(len + 2, len) + purse + "9000"
    }

    /** 46 字节的一条记录：类型、交易后余额、金额、时间，其余填 0。 */
    private fun txRecord(type: String, balanceAfter: String, amount: String, time: String, counter: String = "0000002A") =
        type + "00" + balanceAfter + counter + amount + "00".repeat(12) + time + "00".repeat(13)

    @Test fun `the made-up purse info has the full length`() {
        assertEquals(47, purse().length / 2)
        assertEquals(KSX6924_RECORD_SIZE, txRecord("01", "00000636", "000004E2", "20261201083015").length / 2)
    }

    // ── 对照 ──

    @Test fun `reads a T-money card from public real-world bytes`() {
        // 公开资料里的一段真实读卡数据
        // （https://community.st.com/t5/st25-nfc-rfid-tags-and-readers/cr95hf-reader-gt-tmoney-card-info/m-p/120192），
        // 卡号和紧跟其后的认证 ID 换成了别的数字（两处都没有已知的校验规则），其余字节原样。
        // 原帖是按文件 ID 选的同一个目录，应答和按应用号选时格式一样
        val card = cardOf(
            read(
                Ksx6924Card.TMONEY,
                tmoneySelect to "6F31B02F0010010858394627158362477315280913201404182019041701000007A12050000000000000000000000000000000" + "9000",
                balance to "000006369000",
                record(1) to "6A83",
            ),
        )
        assertEquals(TransitScheme.TMONEY, card.scheme)
        assertEquals("5839462715836247", card.cardNumber)
        assertEquals(LocalDate.of(2014, 4, 18), card.validFrom)
        assertEquals(LocalDate.of(2019, 4, 17), card.validUntil)
        // 高字节在前的无符号数，单位韩元
        assertEquals(1590L, card.balanceMinor)
        assertTrue(card.transactions.isEmpty())
        assertTrue(card.gaps.isEmpty())
        assertTrue(card.notices.isEmpty())
        assertEquals(1, opened)
    }

    // ── 记录 ──

    @Test fun `reads records in card order with the balance after each one`() {
        val card = cardOf(
            read(
                Ksx6924Card.TMONEY,
                tmoneySelect to fci(purse()),
                balance to "000006369000",
                record(1) to txRecord("01", "00000636", "000004E2", "20261201083015") + "9000",
                record(2) to txRecord("02", "00000B18", "00002710", "20261130191500", counter = "00000029") + "9000",
                record(3) to "6A83",
            ),
        )
        assertEquals(
            listOf(
                TransitTransaction(
                    LocalDateTime.of(2026, 12, 1, 8, 30, 15), 1250, TransitTransaction.Kind.PURCHASE, null, balanceAfterMinor = 1590,
                ),
                TransitTransaction(
                    LocalDateTime.of(2026, 11, 30, 19, 15, 0), 10000, TransitTransaction.Kind.RECHARGE, null, balanceAfterMinor = 2840,
                ),
            ),
            card.transactions,
        )
        assertTrue(card.gaps.isEmpty())
    }

    @Test fun `a record time that is not a real date is left out`() {
        val bad = parseKsx6924Record(txRecord("01", "00000636", "000004E2", "20261301083015").hexToByteArray())
        assertNull(bad.time)
        assertNull(bad.date)
        assertEquals(1250L, bad.amountMinor)
        assertEquals(1590L, bad.balanceAfterMinor)
        assertEquals(TransitTransaction.Kind.PURCHASE, bad.kind)
        // 时分秒越界、不是 BCD 也一样
        assertNull(parseKsx6924Record(txRecord("01", "00000636", "000004E2", "20261201246000").hexToByteArray()).time)
        assertNull(parseKsx6924Record(txRecord("01", "00000636", "000004E2", "2026120108301A").hexToByteArray()).time)
    }

    @Test fun `other record types are neither purchases nor recharges and there is no terminal`() {
        val tx = parseKsx6924Record(txRecord("03", "00000636", "000004E2", "20261201083015").hexToByteArray())
        assertEquals(TransitTransaction.Kind.OTHER, tx.kind)
        assertNull(tx.terminal)
        assertTrue(tx.codes.isEmpty())
        // 金额、余额都按无符号读
        val big = parseKsx6924Record(txRecord("02", "FFFFFFFF", "80000000", "20261201083015").hexToByteArray())
        assertEquals(4294967295L, big.balanceAfterMinor)
        assertEquals(2147483648L, big.amountMinor)
    }

    @Test fun `an empty slot between records is skipped`() {
        val card = cardOf(
            read(
                Ksx6924Card.TMONEY,
                tmoneySelect to fci(purse()),
                balance to "000006369000",
                record(1) to txRecord("01", "00000636", "000004E2", "20261201083015") + "9000",
                record(2) to txRecord("00", "00000000", "00000000", "FF".repeat(7)) + "9000",
                record(3) to txRecord("02", "00000B18", "00002710", "20261130191500") + "9000",
                record(4) to "6A83",
            ),
        )
        assertEquals(listOf(1250L, 10000L), card.transactions.map { it.amountMinor })
        assertTrue(card.gaps.isEmpty())
    }

    @Test fun `only a zero amount with an unset time is an empty slot`() {
        assertTrue(isEmptyKsx6924Record(txRecord("01", "00000636", "00000000", "FF".repeat(7)).hexToByteArray()))
        assertFalse(isEmptyKsx6924Record(txRecord("01", "00000636", "00000001", "FF".repeat(7)).hexToByteArray()))
        assertFalse(isEmptyKsx6924Record(txRecord("01", "00000636", "00000000", "20261201083015").hexToByteArray()))
    }

    @Test fun `an all-zero or all-FF record ends the file`() {
        for (blank in listOf("00", "FF")) {
            val card = cardOf(
                read(
                    Ksx6924Card.TMONEY,
                    tmoneySelect to fci(purse()),
                    balance to "000006369000",
                    record(1) to txRecord("01", "00000636", "000004E2", "20261201083015") + "9000",
                    record(2) to blank.repeat(KSX6924_RECORD_SIZE) + "9000",
                ),
            )
            assertEquals(1, card.transactions.size)
            assertTrue(card.gaps.isEmpty())
        }
    }

    @Test fun `at most ten records are read`() {
        val full = (1..KSX6924_RECORDS).map { record(it) to txRecord("01", "00000636", "00000064", "20261201083015") + "9000" }
        val card = cardOf(
            read(Ksx6924Card.TMONEY, tmoneySelect to fci(purse()), balance to "000006369000", *full.toTypedArray()),
        )
        assertEquals(10, card.transactions.size)
        assertTrue(card.gaps.isEmpty())
    }

    @Test fun `records cut short keep what was read`() {
        val first = record(1) to txRecord("01", "00000636", "000004E2", "20261201083015") + "9000"
        val second = record(2) to txRecord("02", "00000B18", "00002710", "20261130191500") + "9000"

        val lost = cardOf(
            read(Ksx6924Card.TMONEY, tmoneySelect to fci(purse()), balance to "000006369000", first, second, record(3) to "断开"),
        )
        assertEquals(2, lost.transactions.size)
        assertEquals(1590L, lost.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, read = 2)), lost.gaps)

        val malformed = cardOf(
            read(
                Ksx6924Card.TMONEY,
                tmoneySelect to fci(purse()),
                balance to "000006369000",
                first,
                record(2) to "00".repeat(23) + "9000",
            ),
        )
        assertEquals(1, malformed.transactions.size)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.MALFORMED, read = 1)), malformed.gaps)

        val refused = cardOf(
            read(Ksx6924Card.TMONEY, tmoneySelect to fci(purse()), balance to "000006369000", first, record(2) to "6982"),
        )
        assertEquals(1, refused.transactions.size)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6982, read = 1)), refused.gaps)
    }

    @Test fun `records are not started once time is up`() {
        val card = cardOf(
            read(
                Ksx6924Card.TMONEY,
                tmoneySelect to fci(purse()),
                balance to "000006369000",
                outOfTime = { true },
            ),
        )
        assertEquals(1590L, card.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME)), card.gaps)
    }

    // ── 认卡 ──

    @Test fun `Cashbee is read with the same layout once T-money is absent`() {
        assertEquals(WalletRead.Absent, read(Ksx6924Card.TMONEY, tmoneySelect to "6A82"))
        val card = cardOf(
            read(
                Ksx6924Card.CASHBEE,
                cashbeeSelect to fci(purse(issuer = "0B")),
                balance to "000006369000",
                record(1) to "6A83",
            ),
        )
        assertEquals(TransitScheme.CASHBEE, card.scheme)
        assertEquals("1234567890123456", card.cardNumber)
        assertEquals(LocalDate.of(2024, 4, 18), card.validFrom)
        assertEquals(LocalDate.of(2029, 4, 17), card.validUntil)
        assertEquals(1590L, card.balanceMinor)
        assertTrue(card.gaps.isEmpty())
        assertEquals(1, opened)
    }

    @Test fun `a Snapper card on the T-money application is treated as absent`() {
        // 发卡方 02：不读余额，当作没有这个应用；接着选 Cashbee
        val replay = Replay(arrayOf(tmoneySelect to fci(purse(issuer = "02")), cashbeeSelect to "6A82"))
        assertEquals(WalletRead.Absent, Ksx6924Reader.read(replay, Ksx6924Card.TMONEY) { opened++ })
        assertEquals(WalletRead.Absent, Ksx6924Reader.read(replay, Ksx6924Card.CASHBEE) { opened++ })
        replay.assertDone()
        assertFalse(replay.sent.contains(balance))
        assertEquals(0, opened)
    }

    @Test fun `the Snapper issuer code only matters on the shared application`() {
        val card = cardOf(
            read(Ksx6924Card.CASHBEE, cashbeeSelect to fci(purse(issuer = "02")), balance to "000006369000", record(1) to "6A83"),
        )
        assertEquals(TransitScheme.CASHBEE, card.scheme)
        assertEquals(1590L, card.balanceMinor)
    }

    @Test fun `a T-money selection without purse info cannot rule out Snapper`() {
        for (reply in listOf("9000", "6F04B0020000" + "9000", "6F1BB019" + "00".repeat(25) + "9000", "B02F" + "9000")) {
            val result = resultOf(read(Ksx6924Card.TMONEY, tmoneySelect to reply))
            val expected = TransitResult.Failed(TransitScheme.TMONEY, TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.MALFORMED))
            assertEquals(reply, expected, result)
        }
        // 没有发余额命令，也没放宽超时
        assertEquals(0, opened)
    }

    @Test fun `a Cashbee selection without purse info still reads the balance`() {
        val card = cardOf(read(Ksx6924Card.CASHBEE, cashbeeSelect to "9000", balance to "000006369000", record(1) to "6A83"))
        assertEquals(TransitScheme.CASHBEE, card.scheme)
        assertEquals(1590L, card.balanceMinor)
        assertNull(card.cardNumber)
        assertNull(card.validFrom)
        assertNull(card.validUntil)
        assertEquals(listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED)), card.gaps)
        assertTrue(card.notices.isEmpty())
    }

    @Test fun `purse info is found inside the FCI next to other tags`() {
        val inner = "8407D4100000030001" + "B02F" + purse()
        val card = cardOf(
            read(
                Ksx6924Card.TMONEY,
                tmoneySelect to "6F%02X".format(inner.length / 2) + inner + "9000",
                balance to "000006369000",
                record(1) to "6A83",
            ),
        )
        assertEquals("1234567890123456", card.cardNumber)
    }

    @Test fun `twenty-six bytes of purse info are enough`() {
        val short = purse().take(2 * KSX6924_PURSE_MIN_SIZE)
        val card = cardOf(read(Ksx6924Card.TMONEY, tmoneySelect to fci(short), balance to "000006369000", record(1) to "6A83"))
        assertEquals("1234567890123456", card.cardNumber)
        assertEquals(LocalDate.of(2029, 4, 17), card.validUntil)
        // 少一个字节就取不出来
        val shorter = purse().take(2 * KSX6924_PURSE_MIN_SIZE - 2)
        assertEquals(
            TransitResult.Failed(TransitScheme.TMONEY, TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.MALFORMED)),
            resultOf(read(Ksx6924Card.TMONEY, tmoneySelect to fci(shorter))),
        )
    }

    @Test fun `select answers other than success are absent or refused`() {
        assertEquals(WalletRead.Absent, read(Ksx6924Card.CASHBEE, cashbeeSelect to "6A82"))
        assertEquals(WalletRead.Refused(0x6985), read(Ksx6924Card.TMONEY, tmoneySelect to "6985"))
        assertEquals(WalletRead.Refused(0x6D00), read(Ksx6924Card.CASHBEE, cashbeeSelect to "6D00"))
        assertEquals(0, opened)
    }

    @Test fun `a select that goes unanswered is left to the caller`() {
        try {
            read(Ksx6924Card.TMONEY, tmoneySelect to "断开")
            fail("选应用时断开应当抛出")
        } catch (_: ApduLostException) {
            // 期望的结果：分不清卡不理还是卡拿开了，由探测器重连判断
        }
    }

    // ── 钱包信息 ──

    @Test fun `a card number with hex letters is not shown`() {
        val card = cardOf(
            read(
                Ksx6924Card.TMONEY,
                tmoneySelect to fci(purse(number = "12AB567890123456")),
                balance to "000006369000",
                record(1) to "6A83",
            ),
        )
        assertNull(card.cardNumber)
        assertEquals(LocalDate.of(2024, 4, 18), card.validFrom)
        assertEquals(LocalDate.of(2029, 4, 17), card.validUntil)
        assertEquals(1590L, card.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED)), card.gaps)
    }

    @Test fun `an all-zero card number was never written`() {
        val info = parseKsx6924Purse(purse(number = "0000000000000000").hexToByteArray())
        assertNull(info.cardNumber)
        assertEquals(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED), info.gap)
        assertEquals(LocalDate.of(2029, 4, 17), info.validUntil)
        // 前面有 0 的卡号照常显示
        assertEquals("0000000000000001", parseKsx6924Purse(purse(number = "0000000000000001").hexToByteArray()).cardNumber)
    }

    @Test fun `unset dates are missing without a gap`() {
        val card = cardOf(
            read(
                Ksx6924Card.TMONEY,
                tmoneySelect to fci(purse(from = "FFFFFFFF", until = "FFFFFFFF")),
                balance to "000006369000",
                record(1) to "6A83",
            ),
        )
        assertNull(card.validFrom)
        assertNull(card.validUntil)
        assertEquals("1234567890123456", card.cardNumber)
        assertTrue(card.gaps.isEmpty())
    }

    @Test fun `dates that are not real dates are left out on their own`() {
        val info = parseKsx6924Purse(purse(from = "20241318", until = "20290417").hexToByteArray())
        assertNull(info.validFrom)
        assertEquals(LocalDate.of(2029, 4, 17), info.validUntil)
        assertNull(info.gap)
    }

    @Test fun `a card that is not a plain prepaid card carries a notice`() {
        val card = cardOf(
            read(Ksx6924Card.TMONEY, tmoneySelect to fci(purse(type = "10")), balance to "000006369000", record(1) to "6A83"),
        )
        assertEquals(listOf(TransitNotice.KSX_NOT_PREPAID), card.notices)
        assertEquals(1590L, card.balanceMinor)
        for (type in listOf("15", "20", "B0")) {
            assertEquals(listOf(TransitNotice.KSX_NOT_PREPAID), parseKsx6924Purse(purse(type = type).hexToByteArray()).notices)
        }
        assertTrue(parseKsx6924Purse(purse(type = "00").hexToByteArray()).notices.isEmpty())
    }

    // ── 余额 ──

    @Test fun `a balance that cannot be read stops before the records`() {
        val short = cardOf(read(Ksx6924Card.TMONEY, tmoneySelect to fci(purse()), balance to "0006369000"))
        assertNull(short.balanceMinor)
        assertEquals("1234567890123456", short.cardNumber)
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.MALFORMED),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.MALFORMED, skipped = true),
            ),
            short.gaps,
        )

        val refused = cardOf(read(Ksx6924Card.TMONEY, tmoneySelect to fci(purse(type = "10")), balance to "6985"))
        assertNull(refused.balanceMinor)
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6985),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x6985, skipped = true),
            ),
            refused.gaps,
        )
        // 卡类型的提示照样带着
        assertEquals(listOf(TransitNotice.KSX_NOT_PREPAID), refused.notices)
    }

    @Test fun `a Cashbee card with neither purse info nor a balance has failed`() {
        assertEquals(
            TransitResult.Failed(TransitScheme.CASHBEE, TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x6985)),
            resultOf(read(Ksx6924Card.CASHBEE, cashbeeSelect to "9000", balance to "6985")),
        )
        assertEquals(
            TransitResult.Lost(TransitScheme.CASHBEE),
            resultOf(read(Ksx6924Card.CASHBEE, cashbeeSelect to "9000", balance to "断开")),
        )
    }

    @Test fun `a card lifted while its balance is read keeps the purse info`() {
        val card = cardOf(read(Ksx6924Card.TMONEY, tmoneySelect to fci(purse()), balance to "断开"))
        assertEquals("1234567890123456", card.cardNumber)
        assertNull(card.balanceMinor)
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, skipped = true),
            ),
            card.gaps,
        )
    }

    @Test fun `a balance outside the plausible range is not shown but the records are read`() {
        val card = cardOf(
            read(
                Ksx6924Card.TMONEY,
                tmoneySelect to fci(purse()),
                balance to "3B9ACA009000",
                record(1) to txRecord("01", "00000636", "000004E2", "20261201083015") + "9000",
                record(2) to "6A83",
            ),
        )
        assertNull(card.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE)), card.gaps)
        assertEquals(1, card.transactions.size)
        assertEquals("1234567890123456", card.cardNumber)
    }

    @Test fun `the balance is unsigned and bounded`() {
        fun balanceOf(hex: String) =
            cardOf(read(Ksx6924Card.TMONEY, tmoneySelect to fci(purse()), balance to hex + "9000", record(1) to "6A83")).balanceMinor
        assertEquals(0L, balanceOf("00000000"))
        assertEquals(5_000_000L, balanceOf("004C4B40"))
        assertNull(balanceOf("004C4B41"))
        // 最高位是 1 时是很大的正数，不会变成负的余额
        assertNull(balanceOf("80000000"))
        assertNull(balanceOf("FFFFFF9C"))
    }

    @Test fun `an implausible balance with nothing else to show is reported as it was read`() {
        // 钱包信息取不出来、余额不合常理、卡里没有记录：仍然说出读到了一个怪数
        val odd = cardOf(read(Ksx6924Card.CASHBEE, cashbeeSelect to "9000", balance to "3B9ACA009000", record(1) to "6A83"))
        assertNull(odd.balanceMinor)
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE),
                TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED),
            ),
            odd.gaps,
        )
        // 同样的卡读第一条记录时断开：一项能显示的都没有，按卡被拿开处理
        assertEquals(
            TransitResult.Lost(TransitScheme.CASHBEE),
            resultOf(read(Ksx6924Card.CASHBEE, cashbeeSelect to "9000", balance to "3B9ACA009000", record(1) to "断开")),
        )
    }
}
