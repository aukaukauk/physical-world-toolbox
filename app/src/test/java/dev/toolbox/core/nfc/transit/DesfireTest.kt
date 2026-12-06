package dev.toolbox.core.nfc.transit

import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DesfireTest {
    /** 假卡：按顺序回放「APDU → 应答」，命令不符或多发都算失败；应答写「断开」时抛通信异常。 */
    private class Replay(exchanges: List<Pair<String, String>>) : ApduTransport {
        private val remaining = exchanges.iterator()
        val sent = mutableListOf<String>()

        override fun transceive(command: ByteArray): ByteArray {
            val hex = command.toHexString().uppercase()
            sent += hex
            if (!remaining.hasNext()) throw AssertionError("多余的 APDU：$hex")
            val (expected, response) = remaining.next()
            assertEquals(expected, hex)
            // 系统异常的消息里可能带着命令的字节
            if (response == "断开") throw IOException("Transceive failed: $hex")
            return response.hexToByteArray()
        }

        fun assertDone() = assertTrue("卡片回放尚有未发出的命令", !remaining.hasNext())
    }

    private fun replay(vararg exchanges: Pair<String, String>) = Replay(exchanges.toList())

    private val next = "90AF000000"

    @Test fun `a command without parameters is wrapped without Lc`() {
        val card = replay("906A000000" to "3145539100")
        val reply = WrappedDesfire(card).command(0x6A, ByteArray(0))
        card.assertDone()
        assertEquals(DESFIRE_OK, reply.status)
        assertArrayEquals("314553".hexToByteArray(), reply.data)
    }

    @Test fun `commands with parameters carry Lc and a trailing Le`() {
        val card = replay(
            "905A00000331455300" to "9100",
            "90BD0000070700000000000000" to "0102039100",
            "90F50000010400" to "0400EEEE1000009100",
            "90BB0000070400000000000000" to "AABB9100",
        )
        val desfire = WrappedDesfire(card)
        assertEquals(DESFIRE_OK, desfire.selectApplication("314553".hexToByteArray()))
        assertArrayEquals("010203".hexToByteArray(), desfire.readData(7).data)
        assertEquals(4, desfire.fileSettings(4)?.type)
        assertArrayEquals("AABB".hexToByteArray(), desfire.readRecords(4).data)
        card.assertDone()
    }

    @Test fun `further frames are fetched and joined in order`() {
        val first = ByteArray(59) { it.toByte() }
        val second = ByteArray(10) { (100 + it).toByte() }
        val card = replay(
            "90BD0000070E00000000000000" to first.toHexString() + "91AF",
            next to second.toHexString() + "9100",
        )
        val reply = WrappedDesfire(card).readData(0x0E)
        card.assertDone()
        assertEquals(DESFIRE_OK, reply.status)
        assertEquals(69, reply.data.size)
        assertArrayEquals(first + second, reply.data)
    }

    @Test fun `a missing application is a status, not an exception`() {
        val card = replay("905A0000039011F200" to "91A0")
        val reply = WrappedDesfire(card).command(0x5A, "9011F2".hexToByteArray())
        card.assertDone()
        assertEquals(DESFIRE_NO_SUCH_APPLICATION, reply.status)
        assertEquals(0, reply.data.size)
    }

    @Test fun `an error in a later frame ends the command without asking for more`() {
        val first = ByteArray(59) { 1 }
        val card = replay("90BD0000070E00000000000000" to first.toHexString() + "91AF", next to "91BE")
        val reply = WrappedDesfire(card).readData(0x0E)
        // 回放里只有这两条：多发一条「取下一帧」就会失败
        card.assertDone()
        assertEquals(0xBE, reply.status)
    }

    @Test fun `a reply that is not 91 xx means the card is not DESFire`() {
        for (sw in listOf(0x6E00, 0x6A82, 0x6D00, 0x9000)) {
            val card = replay("905A00000331455300" to "%04X".format(sw))
            try {
                WrappedDesfire(card).selectApplication("314553".hexToByteArray())
                fail("应当抛出 NotDesfireException：${"%04X".format(sw)}")
            } catch (notDesfire: NotDesfireException) {
                assertEquals(sw, notDesfire.sw)
            }
            card.assertDone()
        }
    }

    @Test fun `a transport failure is a lost card that carries no bytes`() {
        val card = replay("90BD0000070700000000000000" to "断开")
        try {
            WrappedDesfire(card).readData(7)
            fail("应当抛出 CardLostException")
        } catch (lost: CardLostException) {
            assertFalse(lost.toString().contains("90BD", ignoreCase = true))
            assertNull(lost.cause)
        }
    }

    @Test fun `a reply shorter than a status word is a lost card`() {
        val card = replay("905A00000331455300" to "91")
        try {
            WrappedDesfire(card).selectApplication("314553".hexToByteArray())
            fail("应当抛出 CardLostException")
        } catch (_: CardLostException) {
            // 期望的结果
        }
    }

    @Test fun `a card that keeps asking for more frames is treated as lost`() {
        // 第一帧加 32 次「取下一帧」都回 AF：不再发第 33 次
        val endless = listOf("90BD0000070E00000000000000" to "0191AF") + List(DESFIRE_MAX_CONTINUATIONS) { next to "0191AF" }
        val card = Replay(endless)
        try {
            WrappedDesfire(card).readData(0x0E)
            fail("应当抛出 CardLostException")
        } catch (_: CardLostException) {
            // 期望的结果
        }
        card.assertDone()
        assertEquals(33, card.sent.size)

        // 第 32 次「取下一帧」时读完：照常返回
        val long = listOf("90BD0000070E00000000000000" to "0191AF") +
            List(DESFIRE_MAX_CONTINUATIONS - 1) { next to "0191AF" } +
            (next to "029100")
        val finished = Replay(long)
        val reply = WrappedDesfire(finished).readData(0x0E)
        finished.assertDone()
        assertEquals(DESFIRE_OK, reply.status)
        assertEquals(33, reply.data.size)
        assertEquals(2.toByte(), reply.data.last())
    }

    @Test fun `file settings give the file type, the record count of a record file, or nothing`() {
        val card = replay(
            // 循环记录文件：类型、通信方式、权限 2 字节，再是记录长度、最多几条、现在几条，各 3 字节、低字节在前
            "90F50000010400" to "04000000200000100000050000" + "9100",
            "90F50000010300" to "030000E0200000100000000001" + "9100",
            "90F50000010500" to "0300EEEE2000001000000000" + "9100",
            "90F50000010600" to "0000E0E0400000050000050000" + "9100",
            "90F50000010100" to "91AE",
            "90F50000010200" to "9100",
        )
        val desfire = WrappedDesfire(card)
        val cyclic = desfire.fileSettings(4)
        assertEquals(4, cyclic?.type)
        assertEquals(5, cyclic?.recordCount)
        // 线性记录文件；记录数的三个字节低字节在前
        val linear = desfire.fileSettings(3)
        assertEquals(3, linear?.type)
        assertEquals(0x010000, linear?.recordCount)
        // 应答不够长：只有类型，没有记录数
        val short = desfire.fileSettings(5)
        assertEquals(3, short?.type)
        assertNull(short?.recordCount)
        // 不是记录文件：后面的字节不当记录数
        val standard = desfire.fileSettings(6)
        assertEquals(0, standard?.type)
        assertNull(standard?.recordCount)
        // 要认证：取不到
        assertNull(desfire.fileSettings(1))
        // 成功却没有数据：也当取不到
        assertNull(desfire.fileSettings(2))
        card.assertDone()
    }

    @Test fun `a DESFire status goes into a gap as the two status bytes`() {
        assertEquals(0x91AE, desfireSw(0xAE))
        assertEquals(0x919D, desfireSw(0x9D))
        assertEquals(0x9100, desfireSw(DESFIRE_OK))
    }
}
