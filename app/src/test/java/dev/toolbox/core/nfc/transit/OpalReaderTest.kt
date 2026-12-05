package dev.toolbox.core.nfc.transit

import java.math.BigInteger
import java.time.LocalDateTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpalReaderTest {
    /** 假卡：只认「读数据文件 7」，回 [reply]；[reply] 为 null 时通信断了。记下收到的命令。 */
    private class FakeDesfire(private val reply: () -> DesfireReply?) : DesfireTransport {
        val commands = mutableListOf<String>()

        override fun command(code: Int, params: ByteArray): DesfireReply {
            commands += "%02X".format(code) + params.toHexString().uppercase()
            return reply() ?: throw CardLostException(null)
        }
    }

    private fun read(file: ByteArray): Pair<TransitResult, FakeDesfire> {
        val card = FakeDesfire { DesfireReply(DESFIRE_OK, file) }
        return OpalReader.read(card) to card
    }

    private fun cardOf(file: ByteArray) = (read(file).first as TransitResult.Success).cards.single()

    private fun factsOf(card: TransitCard) = card.facts.associate { it.key to it.value }

    /**
     * 照布局造文件 7：每个字段按「最低位、位数」放进一个 128 位的数，再按第 0 个字节是最低字节写成 16 字节。
     * [balance] 是澳分，按 21 位补码放进去。
     */
    private fun opalFile(
        serial: Long = 12_345_678,
        checkDigit: Int = 3,
        blocked: Int = 0,
        sequence: Int = 1234,
        balance: Long = -150,
        days: Int = 17_136,
        minutes: Int = 510,
        mode: Int = 2,
        action: Int = 1,
        autoTopUp: Int = 1,
        trips: Int = 5,
        checksum: Int = 0xABCD,
    ): ByteArray {
        var bits = BigInteger.ZERO
        fun put(value: Long, lowest: Int, width: Int) {
            require(value in 0L until (1L shl width)) { "字段放不下：$value" }
            bits = bits.or(BigInteger.valueOf(value).shiftLeft(lowest))
        }
        put(serial, 0, 32)
        put(checkDigit.toLong(), 32, 4)
        put(blocked.toLong(), 36, 1)
        put(sequence.toLong(), 37, 16)
        put(balance and 0x1FFFFFL, 53, 21)
        put(days.toLong(), 74, 15)
        put(minutes.toLong(), 89, 11)
        put(mode.toLong(), 100, 3)
        put(action.toLong(), 103, 4)
        put(autoTopUp.toLong(), 107, 1)
        put(trips.toLong(), 108, 4)
        put(checksum.toLong(), 112, 16)
        return ByteArray(OPAL_FILE_SIZE) { i -> bits.shiftRight(8 * i).toInt().toByte() }
    }

    @Test fun `a published card dump is read with its balance, last tap and flags`() {
        // 公开资料里的一段真实读卡数据：https://github.com/flipperdevices/flipperzero-firmware/pull/2683
        // 卡号的数字（前四个字节和第五个字节的低 4 位）换成了别的，校验位按 Luhn 重算；其余字节原样。
        // 发布者说明自动充值那一位被他改过。
        val (result, card) = read("5E20880BA70240E9FFFFCAA0882B6431".hexToByteArray())
        val opal = (result as TransitResult.Success).cards.single()
        assertEquals(TransitScheme.OPAL, opal.scheme)
        assertEquals("3085221934705587", opal.cardNumber)
        assertEquals(-182L, opal.balanceMinor)
        assertEquals(
            listOf(
                TransitFact(TransitFactKey.LAST_TAP, TransitFactValue.Moment(LocalDateTime.of(2015, 7, 27, 18, 24))),
                TransitFact(TransitFactKey.LAST_MODE, TransitFactValue.Choice(0)),
                TransitFact(TransitFactKey.WEEKLY_TRIPS, TransitFactValue.Count(2)),
                TransitFact(TransitFactKey.AUTO_TOP_UP, TransitFactValue.Flag(true)),
                TransitFact(TransitFactKey.BLOCKED, TransitFactValue.Flag(false)),
            ),
            opal.facts,
        )
        assertEquals(listOf(TransitNotice.OPAL_NO_HISTORY), opal.notices)
        assertTrue(opal.transactions.isEmpty())
        assertTrue(opal.gaps.isEmpty())
        assertNull(opal.validFrom)
        assertNull(opal.validUntil)
        // 只发了一条命令：读文件 7，从头读到尾
        assertEquals(listOf("BD07000000000000"), card.commands)
    }

    @Test fun `a file built from the layout reads back field by field`() {
        val bytes = "4E61BC00439A40EDFFC30BFDA358CDAB".hexToByteArray()
        // 测试里的造法本身对不对：照布局造出来的正是这 16 字节
        assertArrayEquals(bytes, opalFile())
        val opal = cardOf(bytes)
        assertEquals("3085220123456783", opal.cardNumber)
        assertEquals(-150L, opal.balanceMinor)
        val facts = factsOf(opal)
        assertEquals(TransitFactValue.Moment(LocalDateTime.of(2026, 12, 1, 8, 30)), facts[TransitFactKey.LAST_TAP])
        assertEquals(TransitFactValue.Choice(2), facts[TransitFactKey.LAST_MODE])
        assertEquals(TransitFactValue.Count(5), facts[TransitFactKey.WEEKLY_TRIPS])
        assertEquals(TransitFactValue.Flag(true), facts[TransitFactKey.AUTO_TOP_UP])
        assertEquals(TransitFactValue.Flag(false), facts[TransitFactKey.BLOCKED])
        assertTrue(opal.gaps.isEmpty())
    }

    @Test fun `the balance is a 21-bit two's complement number checked against a plausible range`() {
        for (raw in listOf(0x0FFFFFL, -0x100000L)) {
            val opal = cardOf(opalFile(balance = raw))
            assertNull(opal.balanceMinor)
            assertEquals(listOf(TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE)), opal.gaps)
            // 卡号不受影响
            assertEquals("3085220123456783", opal.cardNumber)
        }
        // 全是 1 是 −1 澳分
        assertEquals(-1L, cardOf(opalFile(balance = 0x1FFFFF)).balanceMinor)
        assertEquals(0L, cardOf(opalFile(balance = 0)).balanceMinor)
        // 合理范围的两端：−100 到 1000 澳元
        assertEquals(-10_000L, cardOf(opalFile(balance = -10_000)).balanceMinor)
        assertEquals(100_000L, cardOf(opalFile(balance = 100_000)).balanceMinor)
        assertNull(cardOf(opalFile(balance = -10_001)).balanceMinor)
        assertNull(cardOf(opalFile(balance = 100_001)).balanceMinor)
    }

    @Test fun `a card number is shown only with a single check digit and a nine-digit serial`() {
        val badCheck = cardOf(opalFile(checkDigit = 12))
        assertNull(badCheck.cardNumber)
        assertEquals(listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.IMPLAUSIBLE)), badCheck.gaps)
        assertEquals(-150L, badCheck.balanceMinor)

        // 序列号补零到 9 位
        assertEquals("3085220000000013", cardOf(opalFile(serial = 1)).cardNumber)
        assertEquals("3085229999999999", cardOf(opalFile(serial = 999_999_999, checkDigit = 9)).cardNumber)
        // 超过 9 位时怎么写没有资料：不显示
        val longSerial = cardOf(opalFile(serial = 1_000_000_000))
        assertNull(longSerial.cardNumber)
        assertEquals(listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.IMPLAUSIBLE)), longSerial.gaps)
        // 余额和卡号都不合常理：两条缺口，余额在前
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE),
                TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.IMPLAUSIBLE),
            ),
            cardOf(opalFile(checkDigit = 10, balance = 0x0FFFFF)).gaps,
        )
    }

    @Test fun `the last tap and mode are shown only for a used card with sensible values`() {
        // 卡还没用过：两行都没有，其余照常
        val unused = factsOf(cardOf(opalFile(action = 0)))
        assertNull(unused[TransitFactKey.LAST_TAP])
        assertNull(unused[TransitFactKey.LAST_MODE])
        assertEquals(TransitFactValue.Count(5), unused[TransitFactKey.WEEKLY_TRIPS])

        // 一天只有 1440 分钟
        assertNull(factsOf(cardOf(opalFile(minutes = 1500)))[TransitFactKey.LAST_TAP])
        assertNull(factsOf(cardOf(opalFile(minutes = 1440)))[TransitFactKey.LAST_TAP])
        assertEquals(
            TransitFactValue.Moment(LocalDateTime.of(2026, 12, 1, 23, 59)),
            factsOf(cardOf(opalFile(minutes = 1439)))[TransitFactKey.LAST_TAP],
        )
        // 1980 年：早于 Opal 启用，是读错了
        val early = factsOf(cardOf(opalFile(days = 100)))
        assertNull(early[TransitFactKey.LAST_TAP])
        assertEquals(TransitFactValue.Choice(2), early[TransitFactKey.LAST_MODE])
        // 2012-01-01 是第 11688 天，算；前一天不算
        assertEquals(
            TransitFactValue.Moment(LocalDateTime.of(2012, 1, 1, 8, 30)),
            factsOf(cardOf(opalFile(days = 11_688)))[TransitFactKey.LAST_TAP],
        )
        assertNull(factsOf(cardOf(opalFile(days = 11_687)))[TransitFactKey.LAST_TAP])

        // 保留的交通方式：没有「上次乘坐」，「上次刷卡」还在
        val reserved = factsOf(cardOf(opalFile(mode = 5)))
        assertNull(reserved[TransitFactKey.LAST_MODE])
        assertEquals(TransitFactValue.Moment(LocalDateTime.of(2026, 12, 1, 8, 30)), reserved[TransitFactKey.LAST_TAP])
        for (mode in 0..2) {
            assertEquals(TransitFactValue.Choice(mode), factsOf(cardOf(opalFile(mode = mode)))[TransitFactKey.LAST_MODE])
        }
        // 动作只看是不是 0
        assertEquals(TransitFactValue.Choice(2), factsOf(cardOf(opalFile(action = 15)))[TransitFactKey.LAST_MODE])
    }

    @Test fun `weekly trips, auto top-up and the blocked flag are read as they are`() {
        val capped = factsOf(cardOf(opalFile(trips = 15)))
        assertEquals(TransitFactValue.Count(15), capped[TransitFactKey.WEEKLY_TRIPS])
        assertEquals(TransitFactValue.Count(0), factsOf(cardOf(opalFile(trips = 0)))[TransitFactKey.WEEKLY_TRIPS])
        assertEquals(TransitFactValue.Flag(true), factsOf(cardOf(opalFile(blocked = 1)))[TransitFactKey.BLOCKED])
        assertEquals(TransitFactValue.Flag(false), factsOf(cardOf(opalFile(autoTopUp = 0)))[TransitFactKey.AUTO_TOP_UP])
        // 行的顺序固定：上次刷卡、上次乘坐、本周行程、自动充值、卡状态
        assertEquals(
            listOf(
                TransitFactKey.LAST_TAP,
                TransitFactKey.LAST_MODE,
                TransitFactKey.WEEKLY_TRIPS,
                TransitFactKey.AUTO_TOP_UP,
                TransitFactKey.BLOCKED,
            ),
            cardOf(opalFile()).facts.map { it.key },
        )
    }

    @Test fun `neighbouring fields do not leak into each other`() {
        // 不用的交易序号、校验值全是 1：夹在它们两边的字段读出来不变
        val full = cardOf(opalFile(sequence = 0xFFFF, checksum = 0xFFFF))
        assertEquals("3085220123456783", full.cardNumber)
        assertEquals(-150L, full.balanceMinor)
        assertEquals(TransitFactValue.Flag(false), factsOf(full)[TransitFactKey.BLOCKED])
        assertEquals(TransitFactValue.Count(5), factsOf(full)[TransitFactKey.WEEKLY_TRIPS])
        // 一位的标志夹在多位的字段中间：只翻它自己
        val flags = cardOf(opalFile(serial = 0, checkDigit = 0, blocked = 1, sequence = 0, balance = 0, autoTopUp = 0, trips = 15))
        assertEquals("3085220000000000", flags.cardNumber)
        assertEquals(0L, flags.balanceMinor)
        assertEquals(TransitFactValue.Flag(true), factsOf(flags)[TransitFactKey.BLOCKED])
        assertEquals(TransitFactValue.Flag(false), factsOf(flags)[TransitFactKey.AUTO_TOP_UP])
        assertEquals(TransitFactValue.Count(15), factsOf(flags)[TransitFactKey.WEEKLY_TRIPS])
    }

    @Test fun `a refused or malformed file is a failure on the balance and the card number`() {
        fun failed(cause: TransitGap.Cause, sw: Int?) = TransitResult.Failed(
            TransitScheme.OPAL,
            TransitGap(TransitPart.BALANCE, cause, sw),
            otherGaps = listOf(TransitGap(TransitPart.CARD_INFO, cause, sw)),
        )
        assertEquals(
            failed(TransitGap.Cause.REFUSED, 0x91AE),
            OpalReader.read(FakeDesfire { DesfireReply(0xAE, ByteArray(0)) }),
        )
        assertEquals(
            failed(TransitGap.Cause.REFUSED, 0x919D),
            OpalReader.read(FakeDesfire { DesfireReply(0x9D, ByteArray(0)) }),
        )
        for (size in listOf(0, 15, 17)) {
            assertEquals(failed(TransitGap.Cause.MALFORMED, null), read(ByteArray(size)).first)
        }
        // 选中以后又回了不是 91 xx 的状态字：照实记下这两个字节
        assertEquals(
            failed(TransitGap.Cause.REFUSED, 0x6A82),
            OpalReader.read(FakeDesfire { throw NotDesfireException(0x6A82) }),
        )
    }

    @Test fun `a card lifted while the file is read is lost as Opal`() {
        assertEquals(TransitResult.Lost(TransitScheme.OPAL), OpalReader.read(FakeDesfire { null }))
    }

    @Test fun `the only file is read even when time is up`() {
        // 认出卡以后第一部分就是它，不看预算
        val card = FakeDesfire { DesfireReply(DESFIRE_OK, opalFile()) }
        val result = OpalReader.read(card) { true }
        assertEquals(-150L, (result as TransitResult.Success).cards.single().balanceMinor)
        assertEquals(1, card.commands.size)
    }
}
