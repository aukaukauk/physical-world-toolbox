package dev.toolbox.core.nfc.transit

import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 各种地方钱包的选应用和卡信息。余额、记录的共用读法在 [WalletReaderTest] 里测。 */
class WalletVariantsTest {
    private val balance = "805C000204"
    private val firstRecord = "00B201C400"
    private val secondRecord = "00B202C400"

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

    private fun read(variant: WalletVariant, vararg exchanges: Pair<String, String>): WalletRead {
        val replay = Replay(exchanges)
        val result = WalletReader.read(replay, variant)
        replay.assertDone()
        return result
    }

    private fun cardOf(read: WalletRead): TransitCard =
        ((read as WalletRead.Recognized).result as TransitResult.Success).cards.single()

    // ── 深圳通 ──

    private val shenzhenSelect = "00A40400075041592E535A5400"
    private val shenzhenInfo = "00B0950000"

    /** 深圳通的卡信息文件：前 16 字节不用，卡号 4 字节小端，启用日、有效期各 4 字节 BCD，末尾 4 字节预留。 */
    private fun shenzhenInfo(number: String, from: String = "20200101", until: String = "20301231", tail: String = "00000000") =
        "00".repeat(16) + number + from + until + tail + "9000"

    @Test fun `reads a Shenzhen card with a little-endian card number`() {
        // 公开资料里的一段真实读卡数据（https://github.com/HaoTian22/TU-Reader/blob/main/TECHNICAL.md），
        // 卡号换成了别的数字：余额最高位置 1，卡号低字节在前
        val card = cardOf(
            read(
                ShenzhenWallet,
                shenzhenSelect to "9000",
                balance to "800006E09000",
                shenzhenInfo to shenzhenInfo("D2FADC2B"),
                firstRecord to "6A83",
            ),
        )
        assertEquals(TransitScheme.SHENZHEN, card.scheme)
        assertEquals(1760L, card.balanceMinor)
        // 按高字节在前读会是 3539655723
        assertEquals("735902418", card.cardNumber)
        assertEquals(LocalDate.of(2020, 1, 1), card.validFrom)
        assertEquals(LocalDate.of(2030, 12, 31), card.validUntil)
        assertTrue(card.transactions.isEmpty())
        assertTrue(card.gaps.isEmpty())
    }

    @Test fun `writes the Shenzhen card number without leading zeros`() {
        val card = cardOf(
            read(
                ShenzhenWallet,
                shenzhenSelect to "9000",
                balance to "000003E89000",
                shenzhenInfo to shenzhenInfo("39300000"),
                firstRecord to "6A83",
            ),
        )
        assertEquals("12345", card.cardNumber)
    }

    @Test fun `a zero Shenzhen card number is missing but the balance stays`() {
        val card = cardOf(
            read(
                ShenzhenWallet,
                shenzhenSelect to "9000",
                balance to "000003E89000",
                shenzhenInfo to shenzhenInfo("00000000"),
                firstRecord to "6A83",
            ),
        )
        assertNull(card.cardNumber)
        assertEquals(1000L, card.balanceMinor)
        assertEquals(LocalDate.of(2030, 12, 31), card.validUntil)
        assertEquals(listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED)), card.gaps)
    }

    @Test fun `a short or refused Shenzhen info file only costs the card info`() {
        // 28 字节刚好装下有效期，够用
        val shortest = cardOf(
            read(
                ShenzhenWallet,
                shenzhenSelect to "9000",
                balance to "000003E89000",
                shenzhenInfo to "00".repeat(16) + "D2FADC2B" + "20200101" + "20301231" + "9000",
                firstRecord to "6A83",
            ),
        )
        assertEquals("735902418", shortest.cardNumber)
        assertTrue(shortest.gaps.isEmpty())

        val tooShort = cardOf(
            read(
                ShenzhenWallet,
                shenzhenSelect to "9000",
                balance to "000003E89000",
                shenzhenInfo to "00".repeat(16) + "D2FADC2B" + "202001012030" + "9000",
                firstRecord to record("20241205084200"),
                secondRecord to "6A83",
            ),
        )
        assertNull(tooShort.cardNumber)
        assertNull(tooShort.validFrom)
        assertEquals(1000L, tooShort.balanceMinor)
        assertEquals(1, tooShort.transactions.size)
        assertEquals(listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED)), tooShort.gaps)

        val refused = cardOf(
            read(
                ShenzhenWallet,
                shenzhenSelect to "9000",
                balance to "000003E89000",
                shenzhenInfo to "6A82",
                firstRecord to "6A83",
            ),
        )
        assertEquals(1000L, refused.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.REFUSED, 0x6A82)), refused.gaps)
    }

    @Test fun `a zero Shenzhen balance is not followed by an overdraft query`() {
        val card = cardOf(
            read(
                ShenzhenWallet,
                shenzhenSelect to "9000",
                balance to "000000009000",
                shenzhenInfo to shenzhenInfo("D2FADC2B"),
                firstRecord to "6A83",
            ),
        )
        assertEquals(0L, card.balanceMinor)
    }

    @Test fun `reads Shenzhen records with the standard layout`() {
        val card = cardOf(
            read(
                ShenzhenWallet,
                shenzhenSelect to "9000",
                balance to "000003E89000",
                shenzhenInfo to shenzhenInfo("D2FADC2B"),
                firstRecord to record("20241205084200", amount = 400, type = "09"),
                secondRecord to record("20241201190500", amount = 5000, type = "02"),
                "00B203C400" to "6A83",
            ),
        )
        assertEquals(
            listOf(
                TransitTransaction(LocalDateTime.of(2024, 12, 5, 8, 42), 400, TransitTransaction.Kind.PURCHASE, "000060123401"),
                TransitTransaction(LocalDateTime.of(2024, 12, 1, 19, 5), 5000, TransitTransaction.Kind.RECHARGE, "000060123401"),
            ),
            card.transactions,
        )
    }

    @Test fun `Shenzhen selection has three outcomes`() {
        // 没有这个应用、有但选不中：都不再发任何读命令
        assertEquals(WalletRead.Absent, read(ShenzhenWallet, shenzhenSelect to "6A82"))
        assertEquals(WalletRead.Refused(0x6985), read(ShenzhenWallet, shenzhenSelect to "6985"))
        assertTrue(read(ShenzhenWallet, shenzhenSelect to "9000", balance to "断开") is WalletRead.Recognized)
    }

    @Test fun `Shenzhen is tried on both card types`() {
        assertEquals(setOf(TransitTech.ISO_DEP_A, TransitTech.ISO_DEP_B), ShenzhenWallet.techs)
        assertEquals(listOf(0x18), ShenzhenWallet.recordFiles)
    }

    // ── 住建部城市一卡通互联互通卡 ──

    private val cityUnionSelect = "00A4040009A0000000038698070100"
    private val cityUnionInfo = "00B0950000"

    /** 四个记录文件的第一条：0x18、0x10、0x1A、0x06。 */
    private val localRecord = "00B201C400"
    private val remoteRecord = "00B2018400"
    private val rechargeRecord = "00B201D400"
    private val otherRecord = "00B2013400"

    /** 0x18 之后的三个记录文件都没有。 */
    private val noLaterFiles = arrayOf(remoteRecord to "6A82", rechargeRecord to "6A82", otherRecord to "6A82")

    /**
     * 住建部卡的卡信息文件：发卡方代码 2、城市代码 2、6 字节杂项、互联互通标识 2、应用序列号 8、启用日 4、有效期 4、预留 2。
     */
    private fun cityUnionInfo(
        city: String = "7100",
        serial: String = "7100000100123456",
        from: String = "20210301",
        until: String = "20310228",
    ) = "0000" + city + "000000000200" + "0000" + serial + from + until + "0000" + "9000"

    private fun cityUnionFacts(city: String, serial: String? = null) = listOfNotNull(
        TransitFact(TransitFactKey.CITY_CODE, TransitFactValue.Code(city)),
        serial?.let { TransitFact(TransitFactKey.SERIAL_RAW, TransitFactValue.Code(it)) },
    )

    @Test fun `reads a City Union card from Luoyang`() {
        // 公开资料里的一段真实读卡数据（https://github.com/chuheridangwu/lean/blob/master/ios/api/nfc.md），
        // 应用序列号（第 12 到 19 字节）换成了别的数字，其余字节原样
        val card = cardOf(
            read(
                CityUnionWallet,
                cityUnionSelect to "9000",
                balance to "000005789000",
                cityUnionInfo to "000047100000000002000000" + "5826139273916504" + "20211110209912300000" + "9000",
                localRecord to "000E0000000000006402101020203040202111162025229000",
                "00B202C400" to "6A83",
                *noLaterFiles,
            ),
        )
        assertEquals(TransitScheme.CITY_UNION, card.scheme)
        assertEquals(1400L, card.balanceMinor)
        // 序列号怎么换算成卡面号码没有定论：不当卡号用
        assertNull(card.cardNumber)
        assertEquals(cityUnionFacts("4710", "5826139273916504"), card.facts)
        assertEquals(LocalDate.of(2021, 11, 10), card.validFrom)
        assertEquals(LocalDate.of(2099, 12, 30), card.validUntil)
        assertEquals(
            listOf(TransitTransaction(LocalDateTime.of(2021, 11, 16, 20, 25, 22), 100, TransitTransaction.Kind.RECHARGE, "101020203040")),
            card.transactions,
        )
        assertEquals(listOf(TransitNotice.CITY_UNION_SERIAL), card.notices)
        assertTrue(card.gaps.isEmpty())
    }

    @Test fun `merges the City Union record files newest first without duplicates`() {
        val card = cardOf(
            read(
                CityUnionWallet,
                cityUnionSelect to "9000",
                balance to "000003E89000",
                cityUnionInfo to cityUnionInfo(),
                localRecord to record("20241203100000", amount = 100),
                "00B202C400" to record("20241201100000", amount = 300),
                "00B203C400" to "6A83",
                remoteRecord to "6A82",
                rechargeRecord to record("20241202100000", amount = 5000, type = "02"),
                // 和 0x18 第 2 条只差交易序号：同一笔
                "00B202D400" to record("20241201100000", amount = 300, serial = "0099"),
                "00B203D400" to "6A83",
                otherRecord to "6A82",
            ),
        )
        assertEquals(
            listOf(LocalDateTime.of(2024, 12, 3, 10, 0), LocalDateTime.of(2024, 12, 2, 10, 0), LocalDateTime.of(2024, 12, 1, 10, 0)),
            card.transactions.map { it.time },
        )
        assertEquals(listOf(100L, 5000L, 300L), card.transactions.map { it.amountMinor })
        assertEquals(TransitTransaction.Kind.RECHARGE, card.transactions[1].kind)
        assertTrue(card.gaps.isEmpty())
    }

    @Test fun `later City Union record files are optional until the card is removed`() {
        // 0x10 被拒绝不算缺口，后面两个文件照常试读
        val refused = cardOf(
            read(
                CityUnionWallet,
                cityUnionSelect to "9000",
                balance to "000003E89000",
                cityUnionInfo to cityUnionInfo(),
                localRecord to record("20241203100000"),
                "00B202C400" to "6A83",
                remoteRecord to "6982",
                rechargeRecord to record("20241202100000", type = "02"),
                "00B202D400" to "6A83",
                otherRecord to "6A82",
            ),
        )
        assertEquals(2, refused.transactions.size)
        assertTrue(refused.gaps.isEmpty())

        // 读 0x1A 第 2 条时断开：已读的记录在，0x06 不再读（回放里没有它，多发会失败）
        val removed = cardOf(
            read(
                CityUnionWallet,
                cityUnionSelect to "9000",
                balance to "000003E89000",
                cityUnionInfo to cityUnionInfo(),
                localRecord to record("20241203100000"),
                "00B202C400" to record("20241201100000"),
                "00B203C400" to "6A83",
                remoteRecord to "6A82",
                rechargeRecord to record("20241202100000", type = "02"),
                "00B202D400" to "断开",
            ),
        )
        assertEquals(
            listOf(LocalDateTime.of(2024, 12, 3, 10, 0), LocalDateTime.of(2024, 12, 2, 10, 0), LocalDateTime.of(2024, 12, 1, 10, 0)),
            removed.transactions.map { it.time },
        )
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, read = 3)), removed.gaps)
        assertEquals(1000L, removed.balanceMinor)
        assertEquals(cityUnionFacts("7100", "7100000100123456"), removed.facts)
    }

    @Test fun `a Chongqing card shows only its city code next to the balance`() {
        val card = cardOf(
            read(
                CityUnionWallet,
                cityUnionSelect to "9000",
                balance to "000003E89000",
                cityUnionInfo to cityUnionInfo(city = "4000", serial = "4000000100123456"),
                localRecord to record("20241203100000"),
                "00B202C400" to "6A83",
                *noLaterFiles,
            ),
        )
        assertEquals(cityUnionFacts("4000"), card.facts)
        assertNull(card.validFrom)
        assertNull(card.validUntil)
        // 没有序列号就不用说明序列号
        assertTrue(card.notices.isEmpty())
        assertTrue(card.gaps.isEmpty())
        assertEquals(1000L, card.balanceMinor)
        assertEquals(1, card.transactions.size)
    }

    @Test fun `a short or refused City Union info file only costs the card info`() {
        val short = cardOf(
            read(
                CityUnionWallet,
                cityUnionSelect to "9000",
                balance to "000003E89000",
                cityUnionInfo to "0000710000000000020000007100000100123456" + "9000",
                localRecord to record("20241203100000"),
                "00B202C400" to "6A83",
                *noLaterFiles,
            ),
        )
        assertEquals(1000L, short.balanceMinor)
        assertTrue(short.facts.isEmpty())
        assertTrue(short.notices.isEmpty())
        assertEquals(1, short.transactions.size)
        assertEquals(listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.MALFORMED)), short.gaps)

        val refused = cardOf(
            read(
                CityUnionWallet,
                cityUnionSelect to "9000",
                balance to "000003E89000",
                cityUnionInfo to "6982",
                localRecord to "6A83",
                *noLaterFiles,
            ),
        )
        assertEquals(1000L, refused.balanceMinor)
        assertTrue(refused.facts.isEmpty())
        assertEquals(listOf(TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.REFUSED, 0x6982)), refused.gaps)
    }

    @Test fun `City Union dates are shown only as a plausible pair`() {
        fun datesOf(from: String, until: String): Pair<LocalDate?, LocalDate?> {
            val info = parseCityUnionInfo(cityUnionInfo(from = from, until = until).dropLast(4).hexToByteArray())
            assertNull(info.gap)
            // 日期不用时，序列号照常给
            assertEquals(cityUnionFacts("7100", "7100000100123456"), info.facts)
            return info.validFrom to info.validUntil
        }
        assertEquals(LocalDate.of(2021, 3, 1) to LocalDate.of(2031, 2, 28), datesOf("20210301", "20310228"))
        assertEquals(LocalDate.of(2021, 3, 1) to LocalDate.of(2021, 3, 1), datesOf("20210301", "20210301"))
        // 启用日晚于有效期
        assertEquals(null to null, datesOf("20310228", "20210301"))
        // 有一个解析不出来，另一个也不用
        assertEquals(null to null, datesOf("20211301", "20310228"))
        assertEquals(null to null, datesOf("20210301", "FFFFFFFF"))
        assertEquals(null to null, datesOf("00000000", "00000000"))
    }

    @Test fun `an unwritten City Union serial is left out`() {
        for (serial in listOf("0000000000000000", "FFFFFFFFFFFFFFFF")) {
            val info = parseCityUnionInfo(cityUnionInfo(serial = serial).dropLast(4).hexToByteArray())
            assertEquals(cityUnionFacts("7100"), info.facts)
            assertTrue(info.notices.isEmpty())
            assertNull(info.gap)
            assertEquals(LocalDate.of(2031, 2, 28), info.validUntil)
        }
    }

    @Test fun `a City Union card with an unwritten serial is read in full`() {
        // 城市代码、有效期都显示着，不能再说卡信息没读到
        val card = cardOf(
            read(
                CityUnionWallet,
                cityUnionSelect to "9000",
                balance to "000003E89000",
                cityUnionInfo to cityUnionInfo(serial = "0000000000000000"),
                localRecord to record("20241203100000"),
                "00B202C400" to "6A83",
                *noLaterFiles,
            ),
        )
        assertEquals(cityUnionFacts("7100"), card.facts)
        assertEquals(LocalDate.of(2021, 3, 1), card.validFrom)
        assertEquals(LocalDate.of(2031, 2, 28), card.validUntil)
        assertTrue(card.notices.isEmpty())
        assertTrue(card.gaps.isEmpty())
    }

    @Test fun `City Union codes are upper-case hex`() {
        val info = parseCityUnionInfo(cityUnionInfo(city = "21a3", serial = "21a30a01bc0d2e4f").dropLast(4).hexToByteArray())
        assertEquals(cityUnionFacts("21A3", "21A30A01BC0D2E4F"), info.facts)
        assertEquals(listOf(TransitNotice.CITY_UNION_SERIAL), info.notices)
    }

    @Test fun `a zero City Union balance is not followed by an overdraft query`() {
        val card = cardOf(
            read(
                CityUnionWallet,
                cityUnionSelect to "9000",
                balance to "000000009000",
                cityUnionInfo to cityUnionInfo(),
                localRecord to "6A83",
                *noLaterFiles,
            ),
        )
        assertEquals(0L, card.balanceMinor)
    }

    @Test fun `City Union selection has three outcomes`() {
        assertEquals(WalletRead.Absent, read(CityUnionWallet, cityUnionSelect to "6A82"))
        assertEquals(WalletRead.Refused(0x6985), read(CityUnionWallet, cityUnionSelect to "6985"))
        assertTrue(read(CityUnionWallet, cityUnionSelect to "9000", balance to "断开") is WalletRead.Recognized)
    }

    @Test fun `City Union is tried on type A cards only and reads four record files`() {
        // B 型的校园卡也应这个应用号
        assertEquals(setOf(TransitTech.ISO_DEP_A), CityUnionWallet.techs)
        assertEquals(listOf(0x18, 0x10, 0x1A, 0x06), CityUnionWallet.recordFiles)
    }

    /** 23 字节的通用记录加 9000。[time] 是 14 位 BCD，[serial] 是交易序号。 */
    private fun record(time: String, amount: Int = 100, type: String = "06", serial: String = "0001") =
        serial + "000000" + amount.toString(16).padStart(8, '0') + type + "000060123401" + time + "9000"
}
