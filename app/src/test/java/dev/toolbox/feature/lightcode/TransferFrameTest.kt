package dev.toolbox.feature.lightcode

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferFrameTest {

    private fun frame(sessionId: Int = 0xABCD, k: Int = 3, streamLen: Int = 40, seq: Long = 7, blockSize: Int = 16) =
        TransferFrame(sessionId, k, streamLen, seq, ByteArray(blockSize) { (it * 3).toByte() })

    @Test
    fun `frame round trips through bytes`() {
        val original = frame(seq = 0xFFFFFFFEL)
        val bytes = original.toBytes()
        assertEquals(TransferFrame.HEADER_BYTES + 16, bytes.size)
        assertEquals(0xF1, bytes[0].toInt() and 0xFF)
        val parsed = TransferFrame.parse(bytes)!!
        assertEquals(original.header, parsed.header)
        assertEquals(0xFFFFFFFEL, parsed.seq)
        assertArrayEquals(original.payload, parsed.payload)
    }

    @Test
    fun `parse rejects frames that are not ours or do not add up`() {
        val good = frame().toBytes()
        assertNotNull(TransferFrame.parse(good))
        assertNull(TransferFrame.parse(good.copyOf().also { it[0] = 0x00 }))
        assertNull(TransferFrame.parse(good.copyOf(TransferFrame.HEADER_BYTES + 15)))
        // k 和长度对不上
        assertNull(TransferFrame.parse(frame(k = 4).toBytes()))
        assertNull(TransferFrame.parse(frame(k = 2).toBytes()))
        // 长度超出上限、小于容器的固定开销
        assertNull(TransferFrame.parse(frame(k = TransferFrame.blockCount(TransferFrame.MAX_STREAM + 1, 64), streamLen = TransferFrame.MAX_STREAM + 1, blockSize = 64).toBytes()))
        assertNull(TransferFrame.parse(frame(k = 1, streamLen = 5).toBytes()))
        assertNull(TransferFrame.parse(frame(k = 0, streamLen = 0).toBytes()))
    }

    @Test
    fun `largest transfer fits the frame limits`() {
        val k = TransferFrame.blockCount(TransferFrame.MAX_STREAM, LightCodeFormat.blockSize)
        assertTrue(k <= TransferFrame.MAX_K)
        assertNotNull(TransferFrame.parse(TransferFrame(1, k, TransferFrame.MAX_STREAM, 0, ByteArray(LightCodeFormat.blockSize)).toBytes()))
    }

    @Test
    fun `crc32 matches the standard check value`() {
        assertEquals(0xCBF43926L, TransferContainer.crcOf("123456789".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun `text container round trips`() {
        val packed = TransferContainer.pack(TransferContent.Text("你好，world"))!!
        assertEquals(TransferContent.Text("你好，world"), TransferContainer.unpack(packed))
    }

    @Test
    fun `file container keeps a chinese name and the bytes`() {
        val data = ByteArray(1000) { it.toByte() }
        val packed = TransferContainer.pack(TransferContent.File("报告 v2.pdf", data))!!
        val out = TransferContainer.unpack(packed) as TransferContent.File
        assertEquals("报告 v2.pdf", out.name)
        assertArrayEquals(data, out.data)
    }

    @Test
    fun `empty file round trips`() {
        val out = TransferContainer.unpack(TransferContainer.pack(TransferContent.File("a.txt", ByteArray(0)))!!) as TransferContent.File
        assertEquals("a.txt", out.name)
        assertEquals(0, out.data.size)
    }

    @Test
    fun `one changed byte fails the check`() {
        val packed = TransferContainer.pack(TransferContent.File("a.bin", ByteArray(50) { 1 }))!!
        for (i in packed.indices) {
            val bad = packed.copyOf()
            bad[i] = (bad[i].toInt() xor 0x10).toByte()
            assertNull("byte $i", TransferContainer.unpack(bad))
        }
    }

    @Test
    fun `too much data is not packed`() {
        assertNull(TransferContainer.pack(TransferContent.File("big", ByteArray(TransferContainer.MAX_DATA_BYTES + 1))))
        assertNotNull(TransferContainer.pack(TransferContent.File("big", ByteArray(TransferContainer.MAX_DATA_BYTES))))
        // 文字的上限小一些
        val text = "a".repeat(TransferContainer.MAX_TEXT_BYTES)
        assertNotNull(TransferContainer.pack(TransferContent.Text(text)))
        assertNull(TransferContainer.pack(TransferContent.Text(text + "a")))
    }

    @Test
    fun `file names are made safe`() {
        assertEquals("_a_b_c.txt", safeFileName("../a/b:c.txt"))
        assertEquals("received.bin", safeFileName("..."))
        assertEquals("received.bin", safeFileName(""))
        assertEquals("a_b_.txt", safeFileName("a\nb?.txt"))
        val long = safeFileName("名".repeat(40))
        assertEquals(32, long.length)
        assertEquals("🔭".repeat(24), safeFileName("🔭".repeat(25)))
        assertEquals("a".repeat(94), safeFileName("a".repeat(94) + "🔭.bin"))
        assertEquals("a".repeat(93) + "字", safeFileName("a".repeat(93) + "字."))
        assertEquals(" ", safeFileName(" "))
        assertTrue(long.toByteArray(Charsets.UTF_8).size <= TransferContainer.MAX_NAME_BYTES)
    }

    @Test
    fun `a sender name is cleaned before packing`() {
        val out = TransferContainer.unpack(TransferContainer.pack(TransferContent.File(".hidden/x", byteArrayOf(1)))!!) as TransferContent.File
        assertEquals("hidden_x", out.name)
    }
}
