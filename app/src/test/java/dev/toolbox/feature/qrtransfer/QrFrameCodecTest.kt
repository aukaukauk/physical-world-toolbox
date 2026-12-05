package dev.toolbox.feature.qrtransfer

import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class QrFrameCodecTest {

    private fun randomFrame(density: Density, seed: Int): ByteArray {
        val random = Random(seed)
        val payload = random.nextBytes(density.blockSize)
        val k = 10
        return TransferFrame(random.nextInt(65536), k, k * density.blockSize - 5, random.nextLong(0, 0xFFFFFFFFL), payload).toBytes()
    }

    @Test
    fun `each density gives the planned qr version`() {
        val sides = mapOf(Density.SMALL to 57, Density.MEDIUM to 77, Density.LARGE to 97)
        for ((density, side) in sides) {
            for (seed in 0 until 5) {
                val frame = randomFrame(density, seed)
                assertEquals(density.frameBytes, frame.size)
                val grid = QrFrameCodec.toGrid(frame)!!
                assertEquals("$density", side, grid.width)
                assertEquals(side, grid.height)
            }
        }
    }

    @Test
    fun `a rendered frame reads back as the same text and frame`() {
        val reader = QRCodeReader()
        for (density in Density.entries) {
            val frame = randomFrame(density, seed = 11)
            val (pixels, side) = QrTestImages.render(QrFrameCodec.toGrid(frame)!!, scale = 5)
            val text = QrFrameCodec.read(reader, pixels, side, side)
            assertEquals(Base45.encode(frame), text)
            val parsed = QrFrameCodec.parse(text!!)!!
            assertArrayEquals(frame, parsed.toBytes())
        }
    }

    @Test
    fun `a blank image reads as nothing without throwing`() {
        val reader = QRCodeReader()
        val side = 200
        assertNull(QrFrameCodec.read(reader, ByteArray(side * side) { 0x80.toByte() }, side, side))
        // 读码器复位过，接着还能读
        val frame = randomFrame(Density.SMALL, seed = 3)
        val (pixels, size) = QrTestImages.render(QrFrameCodec.toGrid(frame)!!, scale = 4)
        assertEquals(Base45.encode(frame), QrFrameCodec.read(reader, pixels, size, size))
    }

    @Test
    fun `text that is not a transfer frame does not parse`() {
        assertNull(QrFrameCodec.parse("HELLO WORLD"))
        assertNull(QrFrameCodec.parse("https://example.com"))
        assertNull(QrFrameCodec.parse(Base45.encode(ByteArray(40))))
    }
}
