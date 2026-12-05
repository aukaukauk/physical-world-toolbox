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

    /** 23 字节的通用记录加 9000。[time] 是 14 位 BCD。 */
    private fun record(time: String, amount: Int = 100, type: String = "06") =
        "0001" + "000000" + amount.toString(16).padStart(8, '0') + type + "000060123401" + time + "9000"
}
