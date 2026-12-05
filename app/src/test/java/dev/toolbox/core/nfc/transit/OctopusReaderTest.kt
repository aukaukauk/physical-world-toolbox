package dev.toolbox.core.nfc.transit

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OctopusReaderTest {
    private val idmHex = "0102030405060708"
    private val idm = idmHex.hexToByteArray()

    /** 读余额服务 0117 第 0 块，一帧。 */
    private val readBalance = "1006" + idmHex + "01" + "1701" + "01" + "8000"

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
        val result = OctopusReader.read(replay, idm, outOfTime)
        replay.assertDone()
        return result to replay
    }

    /** 成功读到一块的应答：`1D 07 IDm 00 00 01` 加 16 字节。 */
    private fun oneBlock(block: String, replyIdm: String = idmHex) = "1D07" + replyIdm + "000001" + block

    /** 余额块：前 4 字节是卡里存的数（高字节在前），其余字节是 0。 */
    private fun stored(first4: String) = first4 + "00".repeat(12)

    private fun cardOf(result: TransitResult) = (result as TransitResult.Success).cards.single()

    private fun balanceOf(first4: String) = cardOf(read(readBalance to oneBlock(stored(first4))).first).balanceMinor

    @Test fun `the balance is the stored value less 50 dollars in tenths`() {
        val (result, replay) = read(readBalance to oneBlock(stored("00001388")))
        val card = cardOf(result)
        assertEquals(TransitScheme.OCTOPUS, card.scheme)
        // 存的数 5000，减 500 → 4500，即 450.0 港元
        assertEquals(4500L, card.balanceMinor)
        assertEquals(listOf(TransitNotice.OCTOPUS_OFFSET), card.notices)
        assertTrue(card.transactions.isEmpty())
        assertTrue(card.gaps.isEmpty())
        assertNull(card.cardNumber)
        assertNull(card.validFrom)
        assertNull(card.validUntil)
        assertTrue(card.facts.isEmpty())
        // 只发了一帧，正好是读 0117 第 0 块
        assertEquals(listOf("10060102030405060708011701018000"), replay.sent)
    }

    @Test fun `the balance can be zero or owing down to minus 50 dollars`() {
        assertEquals(0L, balanceOf("000001F4"))
        assertEquals(-500L, balanceOf("00000000"))
        assertEquals(-150L, balanceOf("0000015E"))
    }

    @Test fun `the stored value is read unsigned so a set top bit is implausible rather than a debt`() {
        val (result, _) = read(readBalance to oneBlock(stored("80000000")))
        val card = cardOf(result)
        assertNull(card.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.BALANCE, TransitGap.Cause.IMPLAUSIBLE)), card.gaps)
        // 提示条照样带上
        assertEquals(listOf(TransitNotice.OCTOPUS_OFFSET), card.notices)
        assertNull(octopusBalance(stored("FFFFFFFF").hexToByteArray()))
    }

    @Test fun `balances above ten thousand dollars are implausible`() {
        // 存的数 100500 → 1 万港元整，还算合理；再多 0.1 港元就不算
        assertEquals(100_000L, balanceOf("00018894"))
        assertNull(balanceOf("00018895"))
    }

    @Test fun `only the first four bytes of the block count`() {
        val block = "00001388" + "FF".repeat(12)
        assertEquals(4500L, cardOf(read(readBalance to oneBlock(block)).first).balanceMinor)
    }

    @Test fun `a refused read fails on the balance with both status flags`() {
        val (result, _) = read(readBalance to "0C07" + idmHex + "01A8")
        assertEquals(
            TransitResult.Failed(
                TransitScheme.OCTOPUS,
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x01A8),
                otherGaps = emptyList(),
            ),
            result,
        )
    }

    @Test fun `a reply for another IDm is malformed`() {
        val (result, _) = read(readBalance to oneBlock(stored("00001388"), replyIdm = "0102030405060709"))
        assertEquals(
            TransitResult.Failed(TransitScheme.OCTOPUS, TransitGap(TransitPart.BALANCE, TransitGap.Cause.MALFORMED), otherGaps = emptyList()),
            result,
        )
    }

    @Test fun `a reply with more blocks than asked for is malformed`() {
        val twoBlocks = "2D07" + idmHex + "000002" + stored("00001388") + stored("00001388")
        val (result, _) = read(readBalance to twoBlocks)
        assertEquals(
            TransitResult.Failed(TransitScheme.OCTOPUS, TransitGap(TransitPart.BALANCE, TransitGap.Cause.MALFORMED), otherGaps = emptyList()),
            result,
        )
    }

    @Test fun `a card lost on the only frame is lost`() {
        val (result, replay) = read(readBalance to "断开")
        assertEquals(TransitResult.Lost(TransitScheme.OCTOPUS), result)
        assertEquals(1, replay.sent.size)
    }

    @Test fun `the balance is read even when the time is up`() {
        // 只有余额这一帧，它就是认出卡以后的第一部分
        val (result, _) = read(readBalance to oneBlock(stored("00001388")), outOfTime = { true })
        assertEquals(4500L, cardOf(result).balanceMinor)
    }

    @Test fun `the IDm is not part of the result`() {
        val (result, _) = read(readBalance to oneBlock(stored("00001388")))
        assertFalse(result.toString().contains(idmHex, ignoreCase = true))
    }
}
