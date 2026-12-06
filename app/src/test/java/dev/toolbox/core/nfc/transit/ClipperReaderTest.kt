package dev.toolbox.core.nfc.transit

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 没有公开的原始读卡数据可以对照：下面的数据都是照布局自己造的。 */
class ClipperReaderTest {
    /** 假卡对一条命令的反应。 */
    private sealed interface Answer

    /** 回这个状态码和数据。 */
    private class Reply(val status: Int, val data: ByteArray = ByteArray(0)) : Answer

    /** 通信断了。 */
    private data object Gone : Answer

    /** 回的不是 91 xx。 */
    private class Foreign(val sw: Int) : Answer

    private fun ok(data: ByteArray) = Reply(DESFIRE_OK, data)

    private fun refused(status: Int) = Reply(status)

    /**
     * 假卡：按「命令码 + 文件号」（「BD02」读文件 2、「F504」取文件 4 的设置、「BB04」读记录文件 4）回答，
     * 没准备的命令算失败。记下调用顺序。
     */
    private class FakeClipper(private val answers: Map<String, Answer>) : DesfireTransport {
        val calls = mutableListOf<String>()

        override fun command(code: Int, params: ByteArray): DesfireReply {
            val key = "%02X%02X".format(code, params[0])
            calls += key
            // 读文件从偏移 0 读到末尾；取设置只带文件号
            if (code == 0xF5) assertEquals(1, params.size) else assertArrayEquals(ByteArray(6), params.copyOfRange(1, params.size))
            return when (val answer = answers[key] ?: throw AssertionError("没准备的命令：$key")) {
                is Reply -> DesfireReply(answer.status, answer.data)
                Gone -> throw CardLostException(null)
                is Foreign -> throw NotDesfireException(answer.sw)
            }
        }
    }

    // ── 照布局造的文件 ──

    /** 余额文件：最后更新 2025-06-01 17:30 UTC、终端号 1234、交易号 42、余额 −2.50 美元，补到 32 字节。 */
    private val purse = padded("00 00 00 01 EB E7 0C 98 12 34 00 00 00 00 00 00 00 2A FF 06".replace(" ", ""), 32)

    private fun purseWith(balance: String) = purse.copyOf().also { balance.hexToByteArray().copyInto(it, 18) }

    /** 卡号文件：卡号 12345678，补到 32 字节。 */
    private val cardNumberFile = padded("0100BC614E", 32)

    /** 卡片信息文件：16 字节，偏移 8 是有效期的天数（B97A 是 2030-01-01）。 */
    private fun cardInfo(days: String = "B97A") = ByteArray(16).also { days.hexToByteArray().copyInto(it, 8) }

    /** 取文件 4 的设置：类型在第 0 字节。 */
    private fun settings(type: Int) = ok("%02X00 00E0 0002 00".format(type).replace(" ", "").hexToByteArray())

    /** 取文件 4 的设置，记录文件的完整应答：记录长度 32、最多 16 条、现在 [count] 条，各 3 字节、低字节在前。 */
    private fun recordSettings(type: Int, count: Int) = ok(
        ("%02X00 00E0 200000 100000".format(type) + "%02X%02X%02X".format(count and 0xFF, (count ushr 8) and 0xFF, count ushr 16))
            .replace(" ", "")
            .hexToByteArray(),
    )

    private fun padded(hex: String, size: Int) = hex.hexToByteArray().copyOf(size)

    /** 一条行程记录，32 字节，多字节高字节在前。默认值就是下面「完整流程」里的那一条。 */
    private fun trip(
        agency: Int = 0x0004,
        fare: Int = 300,
        entry: Long = 0xEBE70C98,
        exit: Long = 0xEBE71AA8,
        from: Int = 0x0008,
        to: Int = 0x000E,
    ): ByteArray = ByteArray(CLIPPER_RECORD_SIZE).also {
        it[0] = 0x10
        it.put16(2, agency)
        it.put16(6, fare)
        it.put32(12, entry)
        it.put32(16, exit)
        it.put16(20, from)
        it.put16(22, to)
        it.put16(30, 0x6F)
    }

    /** 一条充值记录，32 字节。默认值就是下面「完整流程」里的那一条。 */
    private fun topUp(agency: Int = 0x01BC, time: Long = 0xEBD72580, amount: Int = 2000): ByteArray =
        ByteArray(CLIPPER_RECORD_SIZE).also {
            it.put16(2, agency)
            it.put32(4, time)
            it.put16(14, amount)
        }

    private fun ByteArray.put16(offset: Int, value: Int) {
        this[offset] = (value ushr 8).toByte()
        this[offset + 1] = value.toByte()
    }

    private fun ByteArray.put32(offset: Int, value: Long) {
        for (i in 0 until 4) this[offset + i] = (value ushr (24 - 8 * i)).toByte()
    }

    /** 几条记录首尾相接，后面补 0 到 [size] 字节。 */
    private fun file(vararg records: ByteArray, size: Int = 512): ByteArray =
        records.fold(ByteArray(0)) { acc, r -> acc + r }.copyOf(maxOf(size, records.size * CLIPPER_RECORD_SIZE))

    /** 一张五个文件都读得到的卡；[overrides] 换掉其中几条命令的回答。 */
    private fun card(vararg overrides: Pair<String, Answer>) = FakeClipper(
        mapOf(
            "BD02" to ok(purse),
            "BD08" to ok(cardNumberFile),
            "BD01" to ok(cardInfo()),
            "BD0E" to ok(file(trip())),
            "F504" to settings(0x00),
            "BD04" to ok(file(topUp(), size = 64)),
        ) + overrides,
    )

    private fun read(fake: FakeClipper, outOfTime: () -> Boolean = { false }) = ClipperReader.read(fake, outOfTime)

    private fun cardOf(fake: FakeClipper, outOfTime: () -> Boolean = { false }) =
        (read(fake, outOfTime) as TransitResult.Success).cards.single()

    private val tripTx = TransitTransaction(
        time = LocalDateTime.of(2025, 6, 1, 10, 30),
        amountMinor = 300,
        kind = TransitTransaction.Kind.PURCHASE,
        terminal = null,
        codes = listOf(
            TransitCode(TransitCode.Kind.AGENCY, "0004"),
            TransitCode(TransitCode.Kind.FROM, "0008"),
            TransitCode(TransitCode.Kind.TO, "000E"),
        ),
    )

    private val topUpTx = TransitTransaction(
        time = LocalDateTime.of(2025, 5, 20, 9, 0),
        amountMinor = 2000,
        kind = TransitTransaction.Kind.RECHARGE,
        terminal = null,
        codes = listOf(TransitCode(TransitCode.Kind.AGENCY, "01BC")),
    )

    private fun gap(part: TransitPart, cause: TransitGap.Cause, sw: Int? = null, read: Int = 0) = TransitGap(part, cause, sw, read)

    @Test fun `the records built in this test are the ones the layout describes`() {
        assertArrayEquals(
            "10 00 00 04 00 00 01 2C 00 00 00 00 EB E7 0C 98 EB E7 1A A8 00 08 00 0E 00 00 00 00 00 00 00 6F".replace(" ", "").hexToByteArray(),
            trip(),
        )
        val topUpRecord = ByteArray(32).also {
            "01BC".hexToByteArray().copyInto(it, 2)
            "EBD72580".hexToByteArray().copyInto(it, 4)
            "07D0".hexToByteArray().copyInto(it, 14)
        }
        assertArrayEquals(topUpRecord, topUp())
        // 余额文件：交易号 42 在偏移 16，余额 FF06 在偏移 18，后面补 0 到 32 字节
        assertEquals(32, purse.size)
        assertArrayEquals("002AFF06".hexToByteArray(), purse.copyOfRange(16, 20))
        assertTrue(purse.copyOfRange(20, 32).all { it.toInt() == 0 })
        assertArrayEquals("00 00 00 E0 00 02 00".replace(" ", "").hexToByteArray(), settings(0x00).data)
    }

    @Test fun `a whole card is read file by file`() {
        val fake = card()
        val result = read(fake) as TransitResult.Success
        val clipper = result.cards.single()
        assertEquals(TransitScheme.CLIPPER, clipper.scheme)
        assertEquals(-250L, clipper.balanceMinor)
        assertEquals("12345678", clipper.cardNumber)
        assertNull(clipper.validFrom)
        assertEquals(LocalDate.of(2030, 1, 1), clipper.validUntil)
        // 行程（2025-06-01 10:30，旧金山夏令时）比充值（2025-05-20 09:00）新，排在前面
        assertEquals(listOf(tripTx, topUpTx), clipper.transactions)
        assertEquals(listOf(TransitNotice.CLIPPER_MAY_BE_STALE), clipper.notices)
        assertTrue(clipper.gaps.isEmpty())
        assertTrue(clipper.facts.isEmpty())
        // 先读小的、要紧的；充值文件先取设置，类型 00 用读数据文件
        assertEquals(listOf("BD02", "BD08", "BD01", "BD0E", "F504", "BD04"), fake.calls)
    }

    @Test fun `times are San Francisco local time in summer and in winter`() {
        // 2025-06-01 17:30 UTC 是夏令时 10:30；2025-01-15 16:00 UTC 是冬令时 08:00
        assertEquals(LocalDateTime.of(2025, 6, 1, 10, 30), clipperTime(0xEBE70C98))
        assertEquals(LocalDateTime.of(2025, 1, 15, 8, 0), clipperTime(0xEB325A00))
        assertNull(clipperTime(0))
        // 无符号 32 位的最大值也换得出来
        assertEquals(2036, clipperTime(0xFFFFFFFF)!!.year)
        val winter = clipperTrips(file(trip(entry = 0xEB325A00, exit = 0))).single()
        assertEquals(LocalDateTime.of(2025, 1, 15, 8, 0), winter.transaction.time)
        // 原始时间戳留着，排序用它
        assertEquals(0xEB325A00, winter.timestamp)
    }

    @Test fun `a trip that left two records is shown once`() {
        val entry = 0xEBE70C98
        // 先只有进站、后来进出都有：留后面那条
        val tapOnThenBoth = clipperTrips(file(trip(fare = 100, exit = 0), trip(fare = 300)))
        assertEquals(listOf(300L), tapOnThenBoth.map { it.transaction.amountMinor })
        // 都没有出站：留前面那条
        val neither = clipperTrips(file(trip(fare = 100, exit = 0), trip(fare = 200, exit = 0)))
        assertEquals(listOf(100L), neither.map { it.transaction.amountMinor })
        // 都有出站：留后面那条
        val both = clipperTrips(file(trip(fare = 100), trip(fare = 200, exit = 0xEBE71AA9)))
        assertEquals(listOf(200L), both.map { it.transaction.amountMinor })
        // 先进出都有、后来只有进站：留有出站的前面那条
        val bothThenTapOn = clipperTrips(file(trip(fare = 100), trip(fare = 200, exit = 0)))
        assertEquals(listOf(100L), bothThenTapOn.map { it.transaction.amountMinor })
        // 进站时间不同的不合并；进站时间都是 0 的也不合并
        assertEquals(2, clipperTrips(file(trip(entry = entry), trip(entry = entry + 60))).size)
        assertEquals(2, clipperTrips(file(trip(entry = 0, exit = 0), trip(entry = 0, exit = 0))).size)
        // 三条进站时间相同：有出站的那条留下
        val three = clipperTrips(file(trip(fare = 100, exit = 0), trip(fare = 200), trip(fare = 300, exit = 0)))
        assertEquals(listOf(200L), three.map { it.transaction.amountMinor })
    }

    @Test fun `empty trips, unsigned fares, missing stations and missing times`() {
        val fake = card(
            "BD0E" to ok(
                file(
                    trip(agency = 0, entry = 0xEBE70000),
                    trip(fare = 0xFFFF, entry = 0xEBE70100),
                    trip(to = 0xFFFF, entry = 0xEBE70200),
                    trip(from = 0, to = 0, entry = 0xEBE70300),
                    trip(entry = 0, exit = 0),
                    trip(fare = 0x7FFF, entry = 0xEBE70400),
                ),
            ),
            "BD04" to ok(ByteArray(64)),
        )
        val txs = cardOf(fake).transactions
        // 运营方代码是 0 的空记录跳过；没有时间的排最后
        assertEquals(5, txs.size)
        assertNull(txs.last().time)
        val byTime = txs.dropLast(1)
        assertEquals(byTime.sortedByDescending { it.time }, byTime)
        // 最高位是 1 的票价不显示金额；0x7FFF 照常
        assertNull(txs.single { it.time == clipperTime(0xEBE70100) }.amountMinor)
        assertEquals(0x7FFFL, txs.single { it.time == clipperTime(0xEBE70400) }.amountMinor)
        // 出站站码 FFFF：没有「出」
        assertEquals(
            listOf(TransitCode(TransitCode.Kind.AGENCY, "0004"), TransitCode(TransitCode.Kind.FROM, "0008")),
            txs.single { it.time == clipperTime(0xEBE70200) }.codes,
        )
        // 进出站都是 0：只有机构
        assertEquals(listOf(TransitCode(TransitCode.Kind.AGENCY, "0004")), txs.single { it.time == clipperTime(0xEBE70300) }.codes)
        assertTrue(txs.all { it.kind == TransitTransaction.Kind.PURCHASE && it.terminal == null })
    }

    @Test fun `only the newest twenty records are kept`() {
        // 25 条行程，进站时间每条晚一分钟，文件加长到 800 字节；充值文件是空的
        val trips = Array(25) { trip(fare = it, entry = 0xEBE70C98 + 60L * it, exit = 0) }
        val fake = card("BD0E" to ok(file(*trips, size = 800)), "BD04" to ok(ByteArray(64)))
        val txs = cardOf(fake).transactions
        assertEquals(MAX_TRANSACTIONS, txs.size)
        assertEquals((24 downTo 5).map { it.toLong() }, txs.map { it.amountMinor })
    }

    @Test fun `trips and top-ups are merged newest first`() {
        val fake = card(
            "BD0E" to ok(file(trip(fare = 1, entry = 0xEBE70C98, exit = 0), trip(fare = 2, entry = 0xEBE80000, exit = 0))),
            "BD04" to ok(file(topUp(amount = 10, time = 0xEBE7FFFF), topUp(amount = 20, time = 0xEBE00000), size = 64)),
        )
        assertEquals(listOf(2L, 10L, 1L, 20L), cardOf(fake).transactions.map { it.amountMinor })
    }

    @Test fun `records in the hour repeated when summer time ends keep their real order`() {
        // 2025-11-02 凌晨 1 点到 2 点过两遍：01:30、01:50 是夏令时（UTC 08:30、08:50），01:10 是冬令时（UTC 09:10），最晚
        val pdt0130 = 0xECB19508
        val pdt0150 = 0xECB199B8
        val pst0110 = 0xECB19E68
        val fake = card(
            "BD0E" to ok(file(trip(fare = 1, entry = pdt0130, exit = 0), trip(fare = 2, entry = pdt0150, exit = 0))),
            "BD04" to ok(file(topUp(amount = 3, time = pst0110), size = 64)),
        )
        val txs = cardOf(fake).transactions
        assertEquals(listOf(3L, 2L, 1L), txs.map { it.amountMinor })
        assertEquals(
            listOf(LocalDateTime.of(2025, 11, 2, 1, 10), LocalDateTime.of(2025, 11, 2, 1, 50), LocalDateTime.of(2025, 11, 2, 1, 30)),
            txs.map { it.time },
        )

        // 截前 20 条也按真实先后：夏令时 01:01 到 01:20 的 20 条行程之外，冬令时 01:00（UTC 09:00）的充值最新，
        // 要留下；被截掉的是夏令时 01:01 那条
        val pdt0101 = 0xECB18E3C
        val pst0100 = 0xECB19C10
        val trips = Array(20) { trip(fare = it, entry = pdt0101 + 60L * it, exit = 0) }
        val cut = card("BD0E" to ok(file(*trips, size = 640)), "BD04" to ok(file(topUp(amount = 999, time = pst0100), size = 32)))
        val kept = cardOf(cut).transactions
        assertEquals(listOf(999L) + (19 downTo 1).map { it.toLong() }, kept.map { it.amountMinor })
        assertEquals(LocalDateTime.of(2025, 11, 2, 1, 0), kept.first().time)
    }

    @Test fun `top-up records are cut at 32 bytes and skipped without a time`() {
        val records = clipperTopUps(file(topUp(), topUp(time = 0, amount = 500), topUp(agency = 0x02AB, amount = 0xFFFF), size = 100))
        assertEquals(2, records.size)
        assertEquals(topUpTx, records[0].transaction)
        assertEquals(0xEBD72580, records[0].timestamp)
        // 金额是无符号的
        assertEquals(65535L, records[1].transaction.amountMinor)
        assertEquals(listOf(TransitCode(TransitCode.Kind.AGENCY, "02AB")), records[1].transaction.codes)
        assertTrue(clipperTopUps(ByteArray(31)).isEmpty())
    }

    @Test fun `a refused balance still shows the card number and the notice`() {
        val clipper = cardOf(card("BD02" to refused(0xAE)))
        assertNull(clipper.balanceMinor)
        assertEquals("12345678", clipper.cardNumber)
        assertEquals(listOf(gap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, 0x91AE)), clipper.gaps)
        assertEquals(listOf(TransitNotice.CLIPPER_MAY_BE_STALE), clipper.notices)
        assertEquals(2, clipper.transactions.size)
    }

    @Test fun `the balance is a signed number checked against a lower bound`() {
        val lowest = cardOf(card("BD02" to ok(purseWith("8000"))))
        assertNull(lowest.balanceMinor)
        assertEquals(listOf(gap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE)), lowest.gaps)
        assertEquals("12345678", lowest.cardNumber)

        // −100 美元算，再少一分不算；上限由 16 位有符号数本身限住
        assertEquals(-10_000L, clipperBalance(purseWith("D8F0")))
        assertNull(clipperBalance(purseWith("D8EF")))
        assertEquals(32_767L, clipperBalance(purseWith("7FFF")))
        assertEquals(0L, clipperBalance(purseWith("0000")))
        // 20 字节就够；更短是格式不对
        assertEquals(-250L, clipperBalance(purse.copyOf(20)))
        val short = cardOf(card("BD02" to ok(purse.copyOf(19))))
        assertNull(short.balanceMinor)
        assertEquals(listOf(gap(TransitPart.BALANCE, TransitGap.Cause.MALFORMED)), short.gaps)
    }

    @Test fun `the card number is a plain decimal and zero means not read`() {
        assertEquals("4294967295", clipperCardNumber("01FFFFFFFF".hexToByteArray()))
        // 不补零
        assertEquals("1", clipperCardNumber("0100000001".hexToByteArray()))
        assertNull(clipperCardNumber("0100000000".hexToByteArray()))

        val zero = cardOf(card("BD08" to ok(padded("0100000000", 32))))
        assertNull(zero.cardNumber)
        assertEquals(listOf(gap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED)), zero.gaps)
        assertEquals(-250L, zero.balanceMinor)

        // 至少 5 字节
        val short = cardOf(card("BD08" to ok(padded("0100BC61", 4))))
        assertNull(short.cardNumber)
        assertEquals(listOf(gap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED)), short.gaps)
        assertEquals("12345678", cardOf(card("BD08" to ok(padded("0100BC614E", 5)))).cardNumber)

        val refusedNumber = cardOf(card("BD08" to refused(0x9D)))
        assertNull(refusedNumber.cardNumber)
        assertEquals(listOf(gap(TransitPart.CARD_INFO, TransitGap.Cause.REFUSED, 0x919D)), refusedNumber.gaps)
        // 有效期照常读
        assertEquals(LocalDate.of(2030, 1, 1), refusedNumber.validUntil)
    }

    @Test fun `a validity that cannot be read is left out without a gap`() {
        val missing = cardOf(card("BD01" to refused(0xF0)))
        assertNull(missing.validUntil)
        assertTrue(missing.gaps.isEmpty())
        // 1900-01-02：年份不合理
        val early = cardOf(card("BD01" to ok(cardInfo("0001"))))
        assertNull(early.validUntil)
        assertTrue(early.gaps.isEmpty())
        // 文件太短
        val short = cardOf(card("BD01" to ok(cardInfo().copyOf(9))))
        assertNull(short.validUntil)
        assertTrue(short.gaps.isEmpty())
        // 回的不是 91 xx：同样只是不显示
        assertNull(cardOf(card("BD01" to Foreign(0x6A82))).validUntil)

        // 2000-01-01 是第 36524 天，前一天不算；两个字节最大到 2079-06-06，到不了 2100 年
        assertEquals(LocalDate.of(2000, 1, 1), clipperValidUntil(cardInfo("8EAC")))
        assertNull(clipperValidUntil(cardInfo("8EAB")))
        assertEquals(LocalDate.of(2079, 6, 6), clipperValidUntil(cardInfo("FFFF")))
        assertEquals(LocalDate.of(2030, 1, 1), clipperValidUntil(cardInfo().copyOf(10)))
    }

    @Test fun `a card lifted while the trips are read keeps the balance and card number`() {
        val fake = card("BD0E" to Gone)
        val clipper = cardOf(fake)
        assertEquals(-250L, clipper.balanceMinor)
        assertEquals("12345678", clipper.cardNumber)
        assertEquals(LocalDate.of(2030, 1, 1), clipper.validUntil)
        assertTrue(clipper.transactions.isEmpty())
        assertEquals(listOf(gap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST)), clipper.gaps)
        // 充值文件没有读
        assertEquals(listOf("BD02", "BD08", "BD01", "BD0E"), fake.calls)
    }

    @Test fun `a card lifted during the card details marks them and the records lost`() {
        val atNumber = card("BD08" to Gone)
        val number = cardOf(atNumber)
        assertEquals(-250L, number.balanceMinor)
        assertEquals(
            listOf(gap(TransitPart.CARD_INFO, TransitGap.Cause.LOST), gap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST)),
            number.gaps,
        )
        assertEquals(listOf("BD02", "BD08"), atNumber.calls)

        // 卡号读到了，读有效期时断开：有效期那一行没读成也是因为卡拿开了
        val atValidity = card("BD01" to Gone)
        val validity = cardOf(atValidity)
        assertEquals("12345678", validity.cardNumber)
        assertNull(validity.validUntil)
        assertEquals(
            listOf(gap(TransitPart.CARD_INFO, TransitGap.Cause.LOST), gap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST)),
            validity.gaps,
        )
        assertEquals(listOf("BD02", "BD08", "BD01"), atValidity.calls)

        // 卡号已经被拒，再断开：卡信息只记先出现的那条
        val refusedThenGone = cardOf(card("BD08" to refused(0xAE), "BD01" to Gone))
        assertEquals(
            listOf(gap(TransitPart.CARD_INFO, TransitGap.Cause.REFUSED, 0x91AE), gap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST)),
            refusedThenGone.gaps,
        )
    }

    @Test fun `a trips file whose length is not a multiple of 32 keeps the whole records`() {
        val records = file(trip(entry = 0xEBE70C98), trip(entry = 0xEBE70D00), trip(entry = 0xEBE70E00))
        val hundred = records.copyOf(100).also { it.fill(0x5A, 96, 100) }
        val clipper = cardOf(card("BD0E" to ok(hundred), "BD04" to ok(ByteArray(0))))
        assertEquals(3, clipper.transactions.size)
        assertTrue(clipper.gaps.isEmpty())
    }

    @Test fun `no history command is sent once time is up`() {
        val fake = card()
        val clipper = cardOf(fake) { true }
        assertEquals(-250L, clipper.balanceMinor)
        assertEquals("12345678", clipper.cardNumber)
        assertTrue(clipper.transactions.isEmpty())
        assertEquals(listOf(gap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME)), clipper.gaps)
        assertEquals(listOf("BD02", "BD08", "BD01"), fake.calls)
    }

    @Test fun `time running out after the trips leaves the top-ups unread`() {
        var checks = 0
        val fake = card()
        val clipper = cardOf(fake) { ++checks > 1 }
        assertEquals(listOf(tripTx), clipper.transactions)
        assertEquals(listOf(gap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME, read = 1)), clipper.gaps)
        assertEquals(listOf("BD02", "BD08", "BD01", "BD0E"), fake.calls)
    }

    @Test fun `the top-up file is read the way its settings say`() {
        // 循环记录文件：读记录
        val cyclic = card("F504" to settings(0x04), "BB04" to ok(file(topUp(), size = 64)))
        assertEquals(listOf(tripTx, topUpTx), cardOf(cyclic).transactions)
        assertEquals(listOf("BD02", "BD08", "BD01", "BD0E", "F504", "BB04"), cyclic.calls)
        // 线性记录文件：读记录
        val linear = card("F504" to settings(0x03), "BB04" to ok(file(topUp(), size = 32)))
        assertEquals(2, cardOf(linear).transactions.size)
        assertFalse(linear.calls.contains("BD04"))
        // 备份文件：读数据
        val backup = card("F504" to settings(0x01))
        assertEquals(2, cardOf(backup).transactions.size)
        assertFalse(backup.calls.contains("BB04"))
    }

    @Test fun `an empty record file of top-ups is not read and is not a gap`() {
        // 循环、线性记录文件，设置说现在 0 条：读记录会回错误，不去读，也不算记录没读全
        for (type in listOf(0x04, 0x03)) {
            val empty = card("F504" to recordSettings(type, 0), "BB04" to refused(0xBE))
            val clipper = cardOf(empty)
            assertEquals(listOf(tripTx), clipper.transactions)
            assertTrue(clipper.gaps.isEmpty())
            assertEquals(-250L, clipper.balanceMinor)
            assertEquals(listOf("BD02", "BD08", "BD01", "BD0E", "F504"), empty.calls)
        }

        // 有记录：照旧读记录
        val some = card("F504" to recordSettings(0x04, 1), "BB04" to ok(file(topUp(), size = 32)))
        assertEquals(listOf(tripTx, topUpTx), cardOf(some).transactions)
        assertEquals(listOf("BD02", "BD08", "BD01", "BD0E", "F504", "BB04"), some.calls)
        // 记录数的三个字节低字节在前：只有最高的那个字节不是 0 也不是空的
        val many = card("F504" to recordSettings(0x04, 0x010000), "BB04" to ok(file(topUp(), size = 32)))
        assertEquals(2, cardOf(many).transactions.size)
        assertTrue(many.calls.contains("BB04"))

        // 有记录、读的时候卡仍然回错误：照实记成被拒绝
        val refusedRecords = cardOf(card("F504" to recordSettings(0x04, 2), "BB04" to refused(0xBE)))
        assertEquals(listOf(gap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x91BE, read = 1)), refusedRecords.gaps)
    }

    @Test fun `a top-up file without settings is tried as data, then as records`() {
        // 取不到设置、读数据文件被拒：接着读记录
        val records = card("F504" to refused(0xAE), "BD04" to refused(0x9E), "BB04" to ok(file(topUp(), size = 32)))
        val clipper = cardOf(records)
        assertEquals(listOf(tripTx, topUpTx), clipper.transactions)
        assertTrue(clipper.gaps.isEmpty())
        assertEquals(listOf("BD02", "BD08", "BD01", "BD0E", "F504", "BD04", "BB04"), records.calls)

        // 取不到设置、读数据文件就成了：不再读记录
        val data = card("F504" to refused(0xAE))
        assertEquals(2, cardOf(data).transactions.size)
        assertEquals(listOf("BD02", "BD08", "BD01", "BD0E", "F504", "BD04"), data.calls)

        // 设置说是别的类型（数值文件）：和取不到一样两样都试
        val value = card("F504" to settings(0x02), "BD04" to refused(0x9E), "BB04" to refused(0x9E))
        assertEquals(listOf(tripTx), cardOf(value).transactions)
        assertTrue(value.calls.containsAll(listOf("BD04", "BB04")))

        // 回的不是 91 xx 的设置也当取不到
        val foreign = card("F504" to Foreign(0x6A82))
        assertEquals(2, cardOf(foreign).transactions.size)
    }

    @Test fun `a top-up file that cannot be read leaves the trips on show`() {
        val fake = card("F504" to refused(0xAE), "BD04" to refused(0x9E), "BB04" to refused(0x9D))
        val clipper = cardOf(fake)
        assertEquals(listOf(tripTx), clipper.transactions)
        // 两条都不行：报后一条的状态；已经读到的一条行程算在 read 里
        assertEquals(listOf(gap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x919D, read = 1)), clipper.gaps)
        assertEquals(-250L, clipper.balanceMinor)
    }

    @Test fun `trips and top-ups share one gap that keeps the first cause`() {
        // 行程被拒、充值读到：一条缺口，带行程的状态
        val tripsRefused = cardOf(card("BD0E" to refused(0xAE)))
        assertEquals(listOf(topUpTx), tripsRefused.transactions)
        assertEquals(listOf(gap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x91AE)), tripsRefused.gaps)

        // 两个都被拒：仍然只有行程那一条
        val both = cardOf(card("BD0E" to refused(0xAE), "F504" to refused(0xAE), "BD04" to refused(0xAE), "BB04" to refused(0x9D)))
        assertEquals(listOf(gap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x91AE)), both.gaps)

        // 行程被拒、读充值时断开：缺口仍是先出现的被拒
        val thenGone = cardOf(card("BD0E" to refused(0xAE), "BD04" to Gone))
        assertEquals(listOf(gap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x91AE)), thenGone.gaps)
    }

    @Test fun `a card lifted while the top-ups are read keeps the trips`() {
        for (step in listOf("F504", "BD04")) {
            val clipper = cardOf(card(step to Gone))
            assertEquals(listOf(tripTx), clipper.transactions)
            assertEquals(listOf(gap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, read = 1)), clipper.gaps)
        }
    }

    @Test fun `a reply that is not 91 xx after selection is a refusal with those two bytes`() {
        val clipper = cardOf(card("BD02" to Foreign(0x6A82), "BD0E" to Foreign(0x6E00)))
        assertEquals(
            listOf(gap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, 0x6A82), gap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x6E00)),
            clipper.gaps,
        )
        assertEquals(listOf(topUpTx), clipper.transactions)
    }

    @Test fun `nothing read at all is a failure on the balance or a lost card`() {
        val allRefused = card(
            "BD02" to refused(0xAE),
            "BD08" to refused(0xAE),
            "BD01" to refused(0xAE),
            "BD0E" to refused(0xAE),
            "F504" to refused(0xAE),
            "BD04" to refused(0xAE),
            "BB04" to refused(0xAE),
        )
        assertEquals(
            TransitResult.Failed(TransitScheme.CLIPPER, gap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, 0x91AE)),
            read(allRefused),
        )
        // 五个文件都试过了
        assertEquals(listOf("BD02", "BD08", "BD01", "BD0E", "F504", "BD04", "BB04"), allRefused.calls)

        val goneAtOnce = card("BD02" to Gone)
        assertEquals(TransitResult.Lost(TransitScheme.CLIPPER), read(goneAtOnce))
        assertEquals(listOf("BD02"), goneAtOnce.calls)

        // 余额被拒、读卡号时断开：一项都没读到，也是读到一半被拿开
        assertEquals(TransitResult.Lost(TransitScheme.CLIPPER), read(card("BD02" to refused(0xAE), "BD08" to Gone)))

        // 只读到了有效期：不够，仍然报余额没读成
        val onlyValidity = card(
            "BD02" to refused(0xAE),
            "BD08" to refused(0xAE),
            "BD0E" to refused(0xAE),
            "F504" to refused(0xAE),
            "BD04" to refused(0xAE),
            "BB04" to refused(0xAE),
        )
        assertEquals(
            TransitResult.Failed(TransitScheme.CLIPPER, gap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, 0x91AE)),
            read(onlyValidity),
        )
    }

    @Test fun `an implausible balance alone is still shown as a card`() {
        val implausible = card(
            "BD02" to ok(purseWith("8000")),
            "BD08" to refused(0xAE),
            "BD0E" to ok(ByteArray(512)),
            "BD04" to ok(ByteArray(64)),
        )
        val clipper = cardOf(implausible)
        assertNull(clipper.balanceMinor)
        assertEquals(
            listOf(gap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE), gap(TransitPart.CARD_INFO, TransitGap.Cause.REFUSED, 0x91AE)),
            clipper.gaps,
        )
        assertEquals(listOf(TransitNotice.CLIPPER_MAY_BE_STALE), clipper.notices)

        // 读到的怪数之后卡就拿开了：报读到一半被拿开
        assertEquals(TransitResult.Lost(TransitScheme.CLIPPER), read(card("BD02" to ok(purseWith("8000")), "BD08" to Gone)))
    }

    @Test fun `the application number is the physical card's`() {
        assertArrayEquals("9011F2".hexToByteArray(), ClipperReader.application)
        assertEquals(TransitScheme.CLIPPER, ClipperReader.scheme)
        assertEquals(TransitCurrency.USD, TransitScheme.CLIPPER.currency)
        assertEquals(
            setOf(TransitField.CARD_NUMBER, TransitField.VALIDITY, TransitField.TRANSACTIONS),
            TransitScheme.CLIPPER.fields,
        )
    }
}
