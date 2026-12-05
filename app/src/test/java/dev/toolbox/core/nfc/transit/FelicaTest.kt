package dev.toolbox.core.nfc.transit

import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FelicaTest {
    private val idm = "0102030405060708".hexToByteArray()

    private fun hex(bytes: ByteArray) = bytes.toHexString().uppercase()

    // ── 造帧 ──

    @Test fun `poll frames carry the system code high byte first`() {
        assertEquals("060000030100", hex(felicaPollFrame(0x0003)))
        assertEquals("060080080100", hex(felicaPollFrame(0x8008)))
    }

    @Test fun `read frames put the service code low byte first and list each block`() {
        assertEquals("10060102030405060708018B00018000", hex(felicaReadFrame(idm, 0x008B, listOf(0))))
        assertEquals(
            "26060102030405060708010F090C" + "8000800180028003800480058006800780088009800A800B",
            hex(felicaReadFrame(idm, 0x090F, (0..11).toList())),
        )
        assertEquals(
            "1E060102030405060708010F0908" + "800C800D800E800F8010801180128013",
            hex(felicaReadFrame(idm, 0x090F, (12..19).toList())),
        )
        assertEquals("10060102030405060708010F09018003", hex(felicaReadFrame(idm, 0x090F, listOf(3))))
        assertEquals("10060102030405060708011701018000", hex(felicaReadFrame(idm, 0x0117, listOf(0))))
    }

    @Test fun `the system code request carries the IDm`() {
        assertEquals("0A0C0102030405060708", hex(felicaRequestSystemCodeFrame(idm)))
    }

    // ── 轮询的应答 ──

    private val pmm = "100B4B428485D0FF"

    @Test fun `a poll response gives the IDm and the system code`() {
        val polled = parseFelicaPoll(("1401" + "1102030405060708" + pmm + "0003").hexToByteArray())
        assertArrayEquals("1102030405060708".hexToByteArray(), polled?.idm)
        assertEquals(0x0003, polled?.systemCode)
    }

    @Test fun `a poll response with the wrong length or response code is rejected`() {
        // 长度字节和实际长度不符
        assertNull(parseFelicaPoll(("1501" + "1102030405060708" + pmm + "0003").hexToByteArray()))
        // 应答码不是 01
        assertNull(parseFelicaPoll(("1403" + "1102030405060708" + pmm + "0003").hexToByteArray()))
        // 没有附带系统码的 18 字节应答
        assertNull(parseFelicaPoll(("1201" + "1102030405060708" + pmm).hexToByteArray()))
        assertNull(parseFelicaPoll(ByteArray(0)))
    }

    // ── 读的应答 ──

    private fun block(n: Int) = "%02X".format(n).repeat(16)

    /** 成功读到这几块的应答。 */
    private fun readReply(blocks: List<Int>, id: String = "0102030405060708") =
        "%02X".format(13 + 16 * blocks.size) + "07" + id + "0000" + "%02X".format(blocks.size) + blocks.joinToString("") { block(it) }

    private fun refusal(flag1: Int, flag2: Int) = "0C07" + "0102030405060708" + "%02X%02X".format(flag1, flag2)

    @Test fun `a successful read gives the blocks in order`() {
        val reply = parseFelicaRead(readReply(listOf(7)).hexToByteArray(), idm)
        assertTrue(reply is FelicaRead.Blocks)
        assertEquals(listOf(block(7)), (reply as FelicaRead.Blocks).data.map(::hex))
        assertTrue(readReply(listOf(7)).startsWith("1D07"))
    }

    @Test fun `an error response is a refusal with both status flags`() {
        val reply = parseFelicaRead(refusal(0x01, 0xA8).hexToByteArray(), idm)
        assertEquals(FelicaRead.Refused(1, 0xA8), reply)
        assertEquals(0x01A8, (reply as FelicaRead.Refused).flags)
    }

    @Test fun `a read response that does not match the request is malformed`() {
        // IDm 差一个字节
        assertEquals(FelicaRead.Malformed, parseFelicaRead(readReply(listOf(1), id = "0102030405060709").hexToByteArray(), idm))
        // 长度字节不符
        assertEquals(FelicaRead.Malformed, parseFelicaRead(("1E" + readReply(listOf(1)).drop(2)).hexToByteArray(), idm))
        // 应答码是 09
        assertEquals(FelicaRead.Malformed, parseFelicaRead(readReply(listOf(1)).replaceRange(2, 4, "09").hexToByteArray(), idm))
        // 块数写 2，数据只有 16 字节
        val short = "1D07" + "0102030405060708" + "000002" + block(1)
        assertEquals(FelicaRead.Malformed, parseFelicaRead(short.hexToByteArray(), idm))
        // 块数是 0
        assertEquals(FelicaRead.Malformed, parseFelicaRead("0D070102030405060708000000".hexToByteArray(), idm))
        // 标志 1 不是 0 却带着数据
        assertEquals(FelicaRead.Malformed, parseFelicaRead(("1D07" + "0102030405060708" + "01A801" + block(1)).hexToByteArray(), idm))
        assertEquals(FelicaRead.Malformed, parseFelicaRead(ByteArray(0), idm))
    }

    // ── 分批读 ──

    /** 假卡：一张「请求帧 → 应答」的表，应答写「断开」时抛通信异常；记下发过的帧。表里没有的帧算失败。 */
    private class FrameTable(private val table: Map<String, String>) : FelicaTransport {
        val sent = mutableListOf<String>()

        override fun transceive(frame: ByteArray): ByteArray {
            val key = frame.toHexString().uppercase()
            sent += key
            val response = table[key] ?: throw AssertionError("表里没有这一帧：$key")
            if (response == "断开") throw IOException("Transceive failed")
            return response.hexToByteArray()
        }
    }

    private fun frame(blocks: List<Int>) = hex(felicaReadFrame(idm, 0x090F, blocks))

    private fun single(n: Int) = frame(listOf(n))

    private fun FelicaBlocks.numbers() = blocks.map { it[0].toInt() }

    @Test fun `twenty blocks go in a frame of twelve and a frame of eight`() {
        val card = FrameTable(
            mapOf(
                frame((0..11).toList()) to readReply((0..11).toList()),
                frame((12..19).toList()) to readReply((12..19).toList()),
            ),
        )
        val read = card.readBlocks(idm, 0x090F, 0, 20, batch = 12)
        assertEquals((0..19).toList(), read.numbers())
        assertNull(read.gap)
        assertNull(read.flags)
        assertEquals(listOf(frame((0..11).toList()), frame((12..19).toList())), card.sent)
    }

    @Test fun `a refused batch is read block by block from the same start until the service ends`() {
        val table = mutableMapOf(frame((0..11).toList()) to refusal(0xFF, 0xA2))
        for (n in 0..4) table[single(n)] = readReply(listOf(n))
        table[single(5)] = refusal(0x01, 0xA8)
        val card = FrameTable(table)
        val read = card.readBlocks(idm, 0x090F, 0, 20, batch = 12)
        assertEquals((0..4).toList(), read.numbers())
        // 读过几块以后的「块号超出范围」是服务到头了，不是缺口
        assertNull(read.gap)
        assertEquals(listOf(frame((0..11).toList())) + (0..5).map(::single), card.sent)
    }

    @Test fun `a batch refused after an earlier batch was read goes on block by block from the first unread block`() {
        val card = FrameTable(
            mapOf(
                frame((0..11).toList()) to readReply((0..11).toList()),
                frame((12..19).toList()) to refusal(0xFF, 0xA2),
                single(12) to readReply(listOf(12)),
                single(13) to readReply(listOf(13)),
                single(14) to refusal(0x01, 0xA8),
            ),
        )
        val read = card.readBlocks(idm, 0x090F, 0, 20, batch = 12)
        // 前一帧的 12 块不重读，也不跳过块
        assertEquals((0..13).toList(), read.numbers())
        assertNull(read.gap)
        assertNull(read.flags)
        assertEquals(
            listOf(frame((0..11).toList()), frame((12..19).toList()), single(12), single(13), single(14)),
            card.sent,
        )
    }

    @Test fun `a refusal before any block is read is a gap with the status flags`() {
        val card = FrameTable(mapOf(frame((0..11).toList()) to refusal(0xFF, 0xA2), single(0) to refusal(0x01, 0xA8)))
        val read = card.readBlocks(idm, 0x090F, 0, 20, batch = 12)
        assertTrue(read.blocks.isEmpty())
        assertEquals(TransitGap.Cause.REFUSED, read.gap)
        assertEquals(0x01A8, read.flags)
    }

    @Test fun `a refusal other than the end of the service is a gap even after some blocks`() {
        val card = FrameTable(
            mapOf(
                frame((0..11).toList()) to refusal(0xFF, 0xA2),
                single(0) to readReply(listOf(0)),
                single(1) to refusal(0x01, 0xA5),
            ),
        )
        val read = card.readBlocks(idm, 0x090F, 0, 20, batch = 12)
        assertEquals(listOf(0), read.numbers())
        assertEquals(TransitGap.Cause.REFUSED, read.gap)
        assertEquals(0x01A5, read.flags)
    }

    @Test fun `a lost second frame keeps the first twelve blocks`() {
        val card = FrameTable(
            mapOf(frame((0..11).toList()) to readReply((0..11).toList()), frame((12..19).toList()) to "断开"),
        )
        val read = card.readBlocks(idm, 0x090F, 0, 20, batch = 12)
        assertEquals((0..11).toList(), read.numbers())
        assertEquals(TransitGap.Cause.LOST, read.gap)
        assertNull(read.flags)
    }

    @Test fun `keepGoing can stop the read after a frame`() {
        val card = FrameTable(mapOf(frame((0..11).toList()) to readReply((0..11).toList())))
        val seen = mutableListOf<Int>()
        val read = card.readBlocks(idm, 0x090F, 0, 20, batch = 12) { blocks ->
            seen += blocks.size
            false
        }
        assertEquals(12, read.blocks.size)
        assertNull(read.gap)
        assertEquals(listOf(12), seen)
        assertEquals(1, card.sent.size)
    }

    @Test fun `a malformed reply or a wrong block count ends the read with what was read`() {
        val malformed = FrameTable(
            mapOf(frame((0..11).toList()) to readReply((0..11).toList()), frame((12..19).toList()) to "0C07"),
        )
        val first = malformed.readBlocks(idm, 0x090F, 0, 20, batch = 12)
        assertEquals((0..11).toList(), first.numbers())
        assertEquals(TransitGap.Cause.MALFORMED, first.gap)

        // 要 12 块只回了 11 块
        val short = FrameTable(mapOf(frame((0..11).toList()) to readReply((0..10).toList())))
        val second = short.readBlocks(idm, 0x090F, 0, 20, batch = 12)
        assertTrue(second.blocks.isEmpty())
        assertEquals(TransitGap.Cause.MALFORMED, second.gap)
    }

    @Test fun `a batch larger than a frame allows is capped at twelve`() {
        val card = FrameTable(mapOf(frame((0..11).toList()) to readReply((0..11).toList()), frame(listOf(12)) to readReply(listOf(12))))
        assertEquals((0..12).toList(), card.readBlocks(idm, 0x090F, 0, 13, batch = 40).numbers())
    }

    @Test fun `a single block service is read in one frame`() {
        val balance = hex(felicaReadFrame(idm, 0x008B, listOf(0)))
        val card = FrameTable(mapOf(balance to readReply(listOf(9))))
        val read = card.readBlocks(idm, 0x008B, 0, 1, batch = 1)
        assertEquals(listOf(9), read.numbers())
        assertEquals(listOf(balance), card.sent)
    }

    // ── 通信异常 ──

    @Test fun `card bytes never reach the exception`() {
        val leaky = FelicaTransport { throw IOException("Transceive failed: 10060102030405060708018B00018000") }
        try {
            leaky.exchange(felicaPollFrame(0x0003))
            fail("应当抛出通信异常")
        } catch (lost: CardLostException) {
            assertEquals("IOException", lost.message)
            assertNull(lost.cause)
        }
    }

    @Test fun `cancellation is not turned into a lost card`() {
        val cancelled = FelicaTransport { throw CancellationException("cancelled") }
        try {
            cancelled.exchange(felicaPollFrame(0x0003))
            fail("取消应当原样抛出")
        } catch (_: CancellationException) {
            // 期望的结果
        }
    }
}
