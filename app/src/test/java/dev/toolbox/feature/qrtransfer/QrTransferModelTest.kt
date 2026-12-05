package dev.toolbox.feature.qrtransfer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class QrTransferModelTest {

    @Test
    fun `density table leaves room for the header`() {
        assertEquals(listOf(256, 496, 824), Density.entries.map { it.frameBytes })
        assertEquals(listOf(243, 483, 811), Density.entries.map { it.blockSize })
        assertEquals(Density.MEDIUM, SendUiState().density)
        assertEquals(8, SendUiState().fps)
        assertTrue(TransferSpeed.DEFAULT in TransferSpeed.options)
    }

    @Test
    fun `a round is one frame per block`() {
        assertEquals(23.0, QrTransferFormat.roundSeconds(184, 8), 1e-9)
        assertEquals(23, QrTransferFormat.wholeSeconds(23.0))
        assertEquals(24, QrTransferFormat.wholeSeconds(23.01))
        assertEquals(1, QrTransferFormat.wholeSeconds(0.1))
    }

    @Test
    fun `sizes and rates are formatted with a dot`() {
        assertEquals("86.4 KB", QrTransferFormat.bytes(86_400))
        assertEquals("512 B", QrTransferFormat.bytes(512))
        assertEquals("256 KB", QrTransferFormat.bytes(TransferContainer.MAX_DATA_BYTES))
        assertEquals("3.9", QrTransferFormat.kbPerSecond(QrTransferFormat.maxBytesPerSecond(Density.MEDIUM, 8)))
        assertEquals("1.9", QrTransferFormat.kbPerSecond(QrTransferFormat.maxBytesPerSecond(Density.SMALL, 8)))
        assertEquals("6.5", QrTransferFormat.kbPerSecond(QrTransferFormat.maxBytesPerSecond(Density.LARGE, 8)))
    }

    @Test
    fun `empty, blank and oversized content cannot be sent`() {
        assertEquals(SendStatus.EMPTY, SendUiState().status)
        assertEquals(SendStatus.EMPTY, SendUiState(text = " \n", textBytes = 2).status)
        assertEquals(SendStatus.EMPTY, SendUiState(kind = PayloadKind.FILE).status)
        assertEquals(SendStatus.TOO_LARGE, SendUiState(text = "x", textBytes = TransferContainer.MAX_DATA_BYTES + 1).status)
        assertEquals(
            SendStatus.TOO_LARGE,
            SendUiState(kind = PayloadKind.FILE, file = PickedFile("big", 0), fileIssue = FileIssue.TOO_LARGE).status,
        )
        assertNull(SendUiState().blocks)
        assertFalse(SendUiState(text = "hi", textBytes = 2, loading = true).ready)
    }

    @Test
    fun `block count includes the container overhead and the file name`() {
        val text = SendUiState(text = "hi", textBytes = 2)
        assertEquals(SendStatus.READY, text.status)
        assertEquals(1, text.blocks)
        assertEquals(0.125, text.roundSeconds!!, 1e-9)
        // 483 − 6 − 5（"a.bin"）= 472 字节正好一块，多一个字节就两块
        val oneBlock = SendUiState(kind = PayloadKind.FILE, file = PickedFile("a.bin", 472))
        assertEquals(1, oneBlock.blocks)
        assertEquals(2, oneBlock.copy(file = PickedFile("a.bin", 473)).blocks)
        assertEquals(2, oneBlock.copy(density = Density.SMALL).blocks)
    }

    @Test
    fun `long received text is cut for display only`() {
        val text = "字".repeat(2500)
        assertEquals(2000, QrTransferFormat.previewText(text).length)
        assertEquals("短", QrTransferFormat.previewText("短"))
        // 不切开代理对
        val emoji = "a".repeat(1999) + "😀" + "b"
        assertEquals(1999, QrTransferFormat.previewText(emoji).length)
    }

    @Test
    fun `reading stops one byte past the limit`() {
        assertArrayEquals(byteArrayOf(1, 2, 3), readAtMost(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3))
        assertNull(readAtMost(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)), 3))
        assertArrayEquals(ByteArray(0), readAtMost(ByteArrayInputStream(ByteArray(0)), 3))
    }
}
