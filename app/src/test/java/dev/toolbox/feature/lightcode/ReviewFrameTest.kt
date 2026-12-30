package dev.toolbox.feature.lightcode

import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReviewFrameTest {
    @Test fun firstBlockMatchesFullEncodingIncludingTailAndName() {
        val random = Random(55)
        val size = LightCodeFormat.blockSize
        fun check(content: TransferContent) {
            val stream = checkNotNull(TransferContainer.pack(content))
            val full = FountainEncoder(stream, size, 65535).frame(0)
            val first = checkNotNull(TransferContainer.firstFrame(content, 65535, size))
            assertEquals(full.header, first.header)
            assertArrayEquals(full.toBytes(), first.toBytes())
            assertArrayEquals(DotCodeCodec.encode(full.toBytes()), DotCodeCodec.encode(first.toBytes()))
            val restored = TransferContainer.unpack(stream)
            if (content is TransferContent.File) {
                assertArrayEquals(content.data, (restored as TransferContent.File).data)
            } else {
                assertEquals(content, restored)
            }
        }
        check(TransferContent.Text("传一段文字"))
        for (n in listOf(0, 1, size - 8, size - 7, size - 6, size, 5_000_000)) {
            check(TransferContent.File("a", random.nextBytes(n)))
        }
        check(TransferContent.File("很长的文件名".repeat(30), random.nextBytes(size * 2)))
        assertNull(TransferContainer.firstFrame(TransferContent.File("x", ByteArray(5_000_001)), 7, size))
        assertNull(TransferContainer.firstFrame(TransferContent.Text("a".repeat(256_001)), 7, size))
    }
}
