package dev.toolbox.core.nfc.transit

import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JapanIcReaderTest {
    private val idmHex = "0102030405060708"
    private val idm = idmHex.hexToByteArray()

    private fun hex(bytes: ByteArray) = bytes.toHexString().uppercase()

    private val readBalance = hex(felicaReadFrame(idm, 0x008B, listOf(0)))
    private val readFirstTwelve = hex(felicaReadFrame(idm, 0x090F, (0..11).toList()))
    private val readLastEight = hex(felicaReadFrame(idm, 0x090F, (12..19).toList()))

    private fun readSingle(n: Int) = hex(felicaReadFrame(idm, 0x090F, listOf(n)))

    /** 假卡：按顺序回放「请求帧 → 应答」，帧不符或多发都算失败；应答写「断开」时抛通信异常。 */
    private class Replay(exchanges: Array<out Pair<String, String>>) : FelicaTransport {
        private val remaining = exchanges.iterator()
        val sent = mutableListOf<String>()

        override fun transceive(frame: ByteArray): ByteArray {
            val hex = frame.toHexString().uppercase()
            sent += hex
            if (!remaining.hasNext()) throw AssertionError("多余的帧：$hex")
            val (expected, response) = remaining.next()
            assertEquals(expected, hex)
            if (response == "断开") throw IOException("Tag was lost.")
            return response.hexToByteArray()
        }

        fun assertDone() = assertTrue("卡片回放尚有未发出的帧", !remaining.hasNext())
    }

    private fun read(vararg exchanges: Pair<String, String>, outOfTime: () -> Boolean = { false }): Pair<TransitResult, Replay> {
        val replay = Replay(exchanges)
        val result = JapanIcReader.read(replay, idm, outOfTime)
        replay.assertDone()
        return result to replay
    }

    private fun cardOf(result: TransitResult) = (result as TransitResult.Success).cards.single()

    /** 成功读到这几块的应答。 */
    private fun blocks(vararg data: String) =
        "%02X".format(13 + 16 * data.size) + "07" + idmHex + "0000" + "%02X".format(data.size) + data.joinToString("")

    private fun refusal(flag1: Int, flag2: Int) = "0C07" + idmHex + "%02X%02X".format(flag1, flag2)

    private val empty = "00".repeat(16)

    /** 余额块：余额在第 11、12 字节，低字节在前，别的字节都是 0。 */
    private fun balanceBlock(yen: Int) = "00".repeat(11) + "%02X%02X".format(yen and 0xFF, yen ushr 8) + "00".repeat(3)

    /**
     * 按履历的布局造一块：终端类型、处理类型、日期（16 位）、第 6 到 9 字节、交易后余额（低字节在前），其余字节是 0。
     */
    private fun block(
        terminal: Int,
        process: Int,
        date: Int,
        b6: Int = 0,
        b7: Int = 0,
        b8: Int = 0,
        b9: Int = 0,
        balance: Int,
    ): String {
        val bytes = ByteArray(16)
        bytes[0] = terminal.toByte()
        bytes[1] = process.toByte()
        bytes[4] = (date ushr 8).toByte()
        bytes[5] = date.toByte()
        bytes[6] = b6.toByte()
        bytes[7] = b7.toByte()
        bytes[8] = b8.toByte()
        bytes[9] = b9.toByte()
        bytes[10] = balance.toByte()
        bytes[11] = (balance ushr 8).toByte()
        return hex(bytes)
    }

    /** 日期字段：年（减 2000）占高 7 位，月 4 位，日 5 位。 */
    private fun date(year: Int, month: Int, day: Int) = ((year - 2000) shl 9) or (month shl 5) or day

    private val dec5 = date(2026, 12, 5)

    /** 一条闸机记录（2026-12-05，进 E510 出 E520）。 */
    private fun rail(balance: Int, process: Int = 0x01) = block(0x16, process, dec5, 0xE5, 0x10, 0xE5, 0x20, balance = balance)

    private fun parse(block: String) = checkNotNull(parseJapanIcRecord(block.hexToByteArray()))

    // ── 对照：公开资料里的真实读卡数据 ──

    @Test fun `reads an ICOCA card from a published dump`() {
        // 公开资料里的一段真实读卡数据（https://qiita.com/koji4104/items/4386a82e3fb92bb1580a）
        val history = listOf(
            "16010017" + "2D648F43" + "D952B229" + "002EB1A0",
            "16010002" + "2D64FAB3" + "FABED42A" + "002EAFA0",
            "1A06000E" + "2D64D952" + "D952EC2B" + "002EADA0",
            "C8460000" + "2D635C84" + "0135EC2B" + "002EAB00",
            "C8460000" + "2D62A904" + "0135F42D" + "002EAA00",
        )
        val (result, replay) = read(
            readBalance to blocks("0000000000000000" + "320000B229002EB1"),
            readFirstTwelve to blocks(*(history + List(7) { empty }).toTypedArray()),
        )
        val card = cardOf(result)
        assertEquals(TransitScheme.JAPAN_IC, card.scheme)
        assertEquals(10674L, card.balanceMinor)
        assertNull(card.cardNumber)
        assertTrue(card.gaps.isEmpty())
        assertEquals(listOf(TransitNotice.JAPAN_IC), card.notices)
        // 第 5 块是空记录：第二帧没有发
        assertEquals(listOf(readBalance, readFirstTwelve), replay.sent)

        val tx = card.transactions
        assertEquals(5, tx.size)
        val nov4 = LocalDate.of(2022, 11, 4)
        assertEquals(listOf(nov4, nov4, nov4, LocalDate.of(2022, 11, 3), LocalDate.of(2022, 11, 2)), tx.map { it.date })
        assertEquals(
            listOf(null, null, null, LocalDateTime.of(2022, 11, 3, 11, 36, 8), LocalDateTime.of(2022, 11, 2, 21, 8, 8)),
            tx.map { it.time },
        )
        assertEquals(
            listOf(
                listOf(TransitCode(TransitCode.Kind.FROM, "8F43"), TransitCode(TransitCode.Kind.TO, "D952")),
                listOf(TransitCode(TransitCode.Kind.FROM, "FAB3"), TransitCode(TransitCode.Kind.TO, "FABE")),
                listOf(TransitCode(TransitCode.Kind.FROM, "D952"), TransitCode(TransitCode.Kind.TO, "D952")),
                emptyList(),
                emptyList(),
            ),
            tx.map { it.codes },
        )
        assertEquals(listOf(10674L, 10964L, 11244L, 11244L, 11764L), tx.map { it.balanceAfterMinor })
        assertEquals(listOf(290L, 280L, 0L, 520L, null), tx.map { it.amountMinor })
        assertEquals(
            listOf(
                TransitTransaction.Kind.PURCHASE,
                TransitTransaction.Kind.PURCHASE,
                TransitTransaction.Kind.OTHER,
                TransitTransaction.Kind.PURCHASE,
                // 最旧一条按处理类型 46（物品购买）归类
                TransitTransaction.Kind.PURCHASE,
            ),
            tx.map { it.kind },
        )
        assertTrue(tx.all { it.terminal == null })
    }

    @Test fun `parses single records of an older Suica from a published page`() {
        // 公开资料里的一段真实读卡数据（http://jennychan.web.fc2.com/format/suica.html）
        val ride = parse("16010002" + "09333F05" + "3F089803" + "0000A300")
        assertEquals(LocalDate.of(2004, 9, 19), ride.date)
        assertNull(ride.time)
        assertEquals(listOf(TransitCode(TransitCode.Kind.FROM, "3F05"), TransitCode(TransitCode.Kind.TO, "3F08")), ride.codes)
        assertEquals(920L, ride.balanceAfter)

        val shop = parse("C7460000" + "08CE4940" + "056D710D" + "00004100")
        assertEquals(LocalDate.of(2004, 6, 14), shop.date)
        assertEquals(LocalDateTime.of(2004, 6, 14, 9, 10, 0), shop.time)
        // 第 8、9 字节是终端号，不显示
        assertTrue(shop.codes.isEmpty())
        assertEquals(3441L, shop.balanceAfter)

        val acrossRegions = parse("16010002" + "0E720273" + "8B07E621" + "0000DC30")
        assertEquals(LocalDate.of(2007, 3, 18), acrossRegions.date)
        assertEquals(
            listOf(TransitCode(TransitCode.Kind.FROM, "0273"), TransitCode(TransitCode.Kind.TO, "8B07")),
            acrossRegions.codes,
        )
        assertEquals(8678L, acrossRegions.balanceAfter)
    }

    // ── 自造的记录 ──

    @Test fun `amounts come from the balance difference and the oldest one is unknown`() {
        val history = parseJapanIcHistory(
            listOf(rail(3000, process = 0x02), rail(1000), rail(1200, process = 0x01)).map { it.hexToByteArray() },
        )
        assertEquals(listOf(2000L, 200L, null), history.map { it.amountMinor })
        assertEquals(
            listOf(TransitTransaction.Kind.RECHARGE, TransitTransaction.Kind.PURCHASE, TransitTransaction.Kind.PURCHASE),
            history.map { it.kind },
        )
    }

    @Test fun `the sign follows the balance even when the process type says otherwise`() {
        // 处理类型写的是充值（02），余额却少了：按余额差算消费
        val history = parseJapanIcHistory(listOf(rail(900, process = 0x02), rail(1000)).map { it.hexToByteArray() })
        assertEquals(TransitTransaction.Kind.PURCHASE, history[0].kind)
        assertEquals(100L, history[0].amountMinor)
    }

    @Test fun `the oldest record is classed by its process type`() {
        fun oldest(process: Int) = parseJapanIcHistory(listOf(rail(500, process).hexToByteArray())).single()
        for (process in listOf(0x02, 0x14, 0x15, 0x1F, 0x48, 0x49)) {
            assertEquals("%02X".format(process), TransitTransaction.Kind.RECHARGE, oldest(process).kind)
        }
        for (process in listOf(0x01, 0x03, 0x04, 0x05, 0x06, 0x08, 0x0D, 0x0F, 0x13, 0x23, 0x46, 0x4B)) {
            assertEquals("%02X".format(process), TransitTransaction.Kind.PURCHASE, oldest(process).kind)
        }
        // 新发卡、取消购物、没见过的都算其他；最高位（并用现金）不影响归类
        assertEquals(TransitTransaction.Kind.OTHER, oldest(0x07).kind)
        assertEquals(TransitTransaction.Kind.OTHER, oldest(0x4A).kind)
        assertEquals(TransitTransaction.Kind.OTHER, oldest(0x7F).kind)
        assertEquals(TransitTransaction.Kind.PURCHASE, oldest(0xC6).kind)
        assertNull(oldest(0x46).amountMinor)
    }

    @Test fun `a bus record shows only its line`() {
        val bus = parse(block(0x05, 0x0D, dec5, 0x12, 0x34, 0x00, 0x56, balance = 800))
        assertEquals(listOf(TransitCode(TransitCode.Kind.LINE, "1234")), bus.codes)
        assertNull(bus.time)
        // 线路是 0 时什么代码都不显示
        assertTrue(parse(block(0x05, 0x0D, dec5, balance = 800)).codes.isEmpty())
    }

    @Test fun `ticket machines and top-ups show only the station they have`() {
        val topUp = parse(block(0x08, 0x02, dec5, 0x03, 0x0D, balance = 3000))
        assertEquals(listOf(TransitCode(TransitCode.Kind.FROM, "030D")), topUp.codes)
        // 只有出站代码的也照样显示
        assertEquals(listOf(TransitCode(TransitCode.Kind.TO, "E520")), parse(block(0x16, 0x01, dec5, 0, 0, 0xE5, 0x20, balance = 1)).codes)
    }

    @Test fun `only retail and vending terminals carry a time`() {
        // 自动售货机：14:16:02
        val vending = parse(block(0xC8, 0x46, dec5, 0x72, 0x01, 0x01, 0x35, balance = 700))
        assertEquals(LocalDateTime.of(2026, 12, 5, 14, 16, 2), vending.time)
        assertEquals(LocalDate.of(2026, 12, 5), vending.date)
        assertTrue(vending.codes.isEmpty())
        // 处理类型是购物、终端却是 VIEW ALTTE（46）：第 6、7 字节是车站，不是时间
        val atm = parse(block(0x46, 0x48, dec5, 0x03, 0x0D, balance = 700))
        assertNull(atm.time)
        assertEquals(listOf(TransitCode(TransitCode.Kind.FROM, "030D")), atm.codes)
    }

    @Test fun `a shopping time out of range keeps only the date`() {
        // C7 00：时是 24
        val shop = parse(block(0xC7, 0x46, dec5, 0xC7, 0x00, balance = 700))
        assertNull(shop.time)
        assertEquals(LocalDate.of(2026, 12, 5), shop.date)
        // 分是 60、秒是 62 也不行
        assertNull(parse(block(0xC7, 0x46, dec5, 0x07, 0x80, balance = 700)).time)
        assertNull(parse(block(0xC7, 0x46, dec5, 0x00, 0x1F, balance = 700)).time)
    }

    @Test fun `an impossible date is dropped but the record stays`() {
        val thirteenth = date(2022, 13, 4)
        val history = parseJapanIcHistory(
            listOf(block(0x16, 0x01, thirteenth, 0xE5, 0x10, 0xE5, 0x20, balance = 900), rail(1000)).map { it.hexToByteArray() },
        )
        assertEquals(2, history.size)
        assertNull(history[0].date)
        assertNull(history[0].time)
        assertEquals(900L, history[0].balanceAfterMinor)
        assertEquals(100L, history[0].amountMinor)
        // 2 月 30 日也组不成日期
        assertNull(parse(block(0x16, 0x01, date(2024, 2, 30), balance = 1)).date)
    }

    @Test fun `a zero date ends the history`() {
        // 日期是 0 的那一块，别的字节有内容也不算记录；它后面的也不要
        val stray = block(0x16, 0x01, 0, 0xE5, 0x10, 0xE5, 0x20, balance = 500)
        val history = parseJapanIcHistory(listOf(rail(1000), stray, rail(1500)).map { it.hexToByteArray() })
        assertEquals(1, history.size)
        assertNull(history.single().amountMinor)
        assertTrue(isEmptyJapanIcRecord(stray.hexToByteArray()))
        assertNull(parseJapanIcRecord(stray.hexToByteArray()))
    }

    // ── 读卡流程 ──

    @Test fun `a refused balance block falls back to the newest record`() {
        val (result, _) = read(
            readBalance to refusal(0x01, 0xA6),
            readFirstTwelve to blocks(rail(1234), rail(1500), *Array(10) { empty }),
        )
        val card = cardOf(result)
        assertEquals(1234L, card.balanceMinor)
        assertTrue(card.gaps.isEmpty())
        assertEquals(2, card.transactions.size)
    }

    @Test fun `the balance block wins over the newest record`() {
        val (result, _) = read(
            readBalance to blocks(balanceBlock(2000)),
            readFirstTwelve to blocks(rail(1234), *Array(11) { empty }),
        )
        val card = cardOf(result)
        assertEquals(2000L, card.balanceMinor)
        assertEquals(1234L, card.transactions.single().balanceAfterMinor)
    }

    @Test fun `an implausible balance is not shown but the records are`() {
        val (result, _) = read(
            readBalance to blocks(balanceBlock(60000)),
            readFirstTwelve to blocks(rail(1234), *Array(11) { empty }),
        )
        val card = cardOf(result)
        assertNull(card.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE)), card.gaps)
        assertEquals(1, card.transactions.size)
        // 余额块的数不合常理时不改用记录里的
        assertEquals(1234L, card.transactions.single().balanceAfterMinor)
    }

    @Test fun `an implausible balance with no records is still shown as a card`() {
        val (result, _) = read(readBalance to blocks(balanceBlock(50001)), readFirstTwelve to blocks(*Array(12) { empty }))
        val card = cardOf(result)
        assertNull(card.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE)), card.gaps)
        assertTrue(card.transactions.isEmpty())
        // 上限本身还算合理
        val (atLimit, _) = read(readBalance to blocks(balanceBlock(50000)), readFirstTwelve to blocks(*Array(12) { empty }))
        assertEquals(50000L, cardOf(atLimit).balanceMinor)
    }

    @Test fun `a new card with no records shows only the balance`() {
        val (result, replay) = read(readBalance to blocks(balanceBlock(500)), readFirstTwelve to blocks(*Array(12) { empty }))
        val card = cardOf(result)
        assertEquals(500L, card.balanceMinor)
        assertTrue(card.transactions.isEmpty())
        assertTrue(card.gaps.isEmpty())
        assertEquals(2, replay.sent.size)
    }

    @Test fun `twenty records are read in two frames`() {
        val newest = 2000
        val all = List(20) { rail(newest + 10 * it) }
        val (result, replay) = read(
            readBalance to blocks(balanceBlock(newest)),
            readFirstTwelve to blocks(*all.take(12).toTypedArray()),
            readLastEight to blocks(*all.drop(12).toTypedArray()),
        )
        val tx = cardOf(result).transactions
        assertEquals(MAX_TRANSACTIONS, tx.size)
        assertEquals(List(19) { 10L } + listOf(null), tx.map { it.amountMinor })
        assertEquals(3, replay.sent.size)
    }

    @Test fun `a history lost in its second frame keeps the first twelve records`() {
        val (result, _) = read(
            readBalance to blocks(balanceBlock(2000)),
            readFirstTwelve to blocks(*Array(12) { rail(2000 + 10 * it) }),
            readLastEight to "断开",
        )
        val card = cardOf(result)
        assertEquals(2000L, card.balanceMinor)
        assertEquals(12, card.transactions.size)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, read = 12)), card.gaps)
        // 读到的最后一条后面还有记录，只是没读到：它的金额算不出
        assertNull(card.transactions.last().amountMinor)
    }

    @Test fun `a history read block by block stops where the card says the service ends`() {
        val (result, replay) = read(
            readBalance to blocks(balanceBlock(2000)),
            readFirstTwelve to refusal(0xFF, 0xA2),
            readSingle(0) to blocks(rail(2000)),
            readSingle(1) to blocks(rail(2100)),
            readSingle(2) to refusal(0x01, 0xA8),
        )
        val card = cardOf(result)
        assertEquals(listOf(100L, null), card.transactions.map { it.amountMinor })
        assertTrue(card.gaps.isEmpty())
        assertEquals(5, replay.sent.size)
    }

    @Test fun `a refused history is a gap with the status flags`() {
        val (result, _) = read(
            readBalance to blocks(balanceBlock(2000)),
            readFirstTwelve to refusal(0xFF, 0xA2),
            readSingle(0) to refusal(0x01, 0xA5),
        )
        val card = cardOf(result)
        assertEquals(2000L, card.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x01A5)), card.gaps)
    }

    @Test fun `both services refused is a failure on the balance`() {
        val (result, _) = read(
            readBalance to refusal(0x01, 0xA6),
            readFirstTwelve to refusal(0xFF, 0xA2),
            readSingle(0) to refusal(0x01, 0xA6),
        )
        assertEquals(
            TransitResult.Failed(
                TransitScheme.JAPAN_IC,
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x01A6),
                // 记录也被拒绝：照实带上，和别的系统一起列出时用
                otherGaps = listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x01A6)),
            ),
            result,
        )
    }

    @Test fun `a refused balance on a card without records is a failure`() {
        val (result, _) = read(readBalance to refusal(0x01, 0xA6), readFirstTwelve to blocks(*Array(12) { empty }))
        assertEquals(
            // 记录读过了，卡里本来就没有：没有记录的缺口
            TransitResult.Failed(
                TransitScheme.JAPAN_IC,
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x01A6),
                otherGaps = emptyList(),
            ),
            result,
        )
    }

    @Test fun `a malformed balance reply is reported as malformed`() {
        val (result, _) = read(readBalance to "0C07", readFirstTwelve to blocks(*Array(12) { empty }))
        assertEquals(
            TransitResult.Failed(TransitScheme.JAPAN_IC, TransitGap(TransitPart.BALANCE, TransitGap.Cause.MALFORMED), otherGaps = emptyList()),
            result,
        )
    }

    @Test fun `a refused balance with the history skipped for time carries both gaps`() {
        // 读完余额块就到点：记录那一帧不发
        val (result, replay) = read(readBalance to refusal(0x01, 0xA6), outOfTime = { true })
        assertEquals(
            TransitResult.Failed(
                TransitScheme.JAPAN_IC,
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x01A6),
                otherGaps = listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME)),
            ),
            result,
        )
        assertEquals(listOf(readBalance), replay.sent)
    }

    @Test fun `a card lost on the first frame is lost`() {
        val (result, replay) = read(readBalance to "断开")
        assertEquals(TransitResult.Lost(TransitScheme.JAPAN_IC), result)
        assertEquals(1, replay.sent.size)
    }

    @Test fun `a card lost on the history after a refused balance is lost`() {
        val (result, _) = read(readBalance to refusal(0x01, 0xA6), readFirstTwelve to "断开")
        assertEquals(TransitResult.Lost(TransitScheme.JAPAN_IC), result)
    }

    @Test fun `the history is skipped once time is up`() {
        val (result, replay) = read(readBalance to blocks(balanceBlock(2000)), outOfTime = { true })
        val card = cardOf(result)
        assertEquals(2000L, card.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME)), card.gaps)
        assertEquals(listOf(readBalance), replay.sent)
    }

    @Test fun `the IDm is not part of the result`() {
        // IDm 不是卡面上的号，交通卡这一页不显示它，结果里也不带
        val (result, _) = read(readBalance to blocks(balanceBlock(2000)), readFirstTwelve to "断开")
        assertEquals(TransitGap.Cause.LOST, cardOf(result).gaps.single().cause)
        assertFalse(result.toString().contains(idmHex, ignoreCase = true))
    }
}
