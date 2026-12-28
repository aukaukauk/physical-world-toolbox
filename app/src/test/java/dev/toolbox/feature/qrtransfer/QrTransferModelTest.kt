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
        assertEquals(8, SendUiState(code = CodeKind.QR).fps)
        assertEquals(CodeKind.DOTS, SendUiState().code)
        assertEquals(12, SendUiState().fps)
        assertEquals(1413, SendUiState().blockSize)
        assertTrue(CodeKind.entries.all { it.defaultFps in TransferSpeed.options })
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
        assertEquals("86.4\u00A0KB", QrTransferFormat.bytes(86_400))
        assertEquals("512\u00A0B", QrTransferFormat.bytes(512))
        assertEquals("1.0\u00A0MB", QrTransferFormat.bytes(TransferContainer.MAX_DATA_BYTES))
        assertEquals("256\u00A0KB", QrTransferFormat.bytes(TransferContainer.MAX_TEXT_BYTES))
        assertEquals("3.9", QrTransferFormat.kbPerSecond(QrTransferFormat.maxBytesPerSecond(Density.MEDIUM.blockSize, 8)))
        assertEquals("1.9", QrTransferFormat.kbPerSecond(QrTransferFormat.maxBytesPerSecond(Density.SMALL.blockSize, 8)))
        assertEquals("6.5", QrTransferFormat.kbPerSecond(QrTransferFormat.maxBytesPerSecond(Density.LARGE.blockSize, 8)))
        assertEquals("17.0", QrTransferFormat.kbPerSecond(QrTransferFormat.maxBytesPerSecond(SendUiState().blockSize, 12)))
    }

    @Test
    fun `blank text sends the sample, a missing file or oversized content cannot be sent`() {
        val sampleBytes = SendUiState.SAMPLE_TEXT.toByteArray(Charsets.UTF_8).size
        assertEquals(SendStatus.READY, SendUiState().status)
        assertEquals(sampleBytes, SendUiState().dataBytes)
        assertEquals(SendUiState.SAMPLE_TEXT, SendUiState(text = " \n", textBytes = 2).sendText)
        assertEquals("hi", SendUiState(text = "hi", textBytes = 2).sendText)
        assertEquals(SendStatus.EMPTY, SendUiState(kind = PayloadKind.FILE).status)
        assertEquals(SendStatus.READY, SendUiState(text = "x", textBytes = TransferContainer.MAX_TEXT_BYTES).status)
        assertEquals(SendStatus.TOO_LARGE, SendUiState(text = "x", textBytes = TransferContainer.MAX_TEXT_BYTES + 1).status)
        assertEquals(SendStatus.READY, SendUiState(kind = PayloadKind.FILE, file = PickedFile("a", TransferContainer.MAX_DATA_BYTES)).status)
        assertEquals(
            SendStatus.TOO_LARGE,
            SendUiState(kind = PayloadKind.FILE, file = PickedFile("big", 0), fileIssue = FileIssue.TOO_LARGE).status,
        )
        assertNull(SendUiState(kind = PayloadKind.FILE).blocks)
        // 正在读的文件只挡住发文件，不挡文字
        assertFalse(SendUiState(kind = PayloadKind.FILE, file = PickedFile("a.bin", 10), loading = true).ready)
        assertTrue(SendUiState(text = "hi", textBytes = 2, loading = true).ready)
    }

    @Test
    fun `the content note agrees with the send status`() {
        // 没写文字时发默认内容，照样有大小
        assertEquals(ContentNote.TEXT_SIZE, contentNote(SendUiState()))
        assertEquals(ContentNote.TEXT_SIZE, contentNote(SendUiState(text = " \n ", textBytes = 3)))
        assertEquals(ContentNote.TEXT_SIZE, contentNote(SendUiState(text = "abc", textBytes = 3)))
        assertEquals(
            ContentNote.TEXT_TOO_LARGE,
            contentNote(SendUiState(text = "x", textBytes = TransferContainer.MAX_TEXT_BYTES + 1)),
        )
        val file = SendUiState(kind = PayloadKind.FILE, file = PickedFile("a.bin", 10))
        assertEquals(ContentNote.FILE_SIZE, contentNote(file))
        assertEquals(ContentNote.FILE_LOADING, contentNote(file.copy(loading = true)))
        assertEquals(ContentNote.NO_PICKER, contentNote(file.copy(noPicker = true)))
        assertTrue(file.copy(noPicker = true).ready)
        assertEquals(ContentNote.FILE_UNREADABLE, contentNote(SendUiState(kind = PayloadKind.FILE, fileIssue = FileIssue.UNREADABLE)))
        assertEquals(
            ContentNote.FILE_TOO_LARGE,
            contentNote(SendUiState(kind = PayloadKind.FILE, file = PickedFile("big", 0), fileIssue = FileIssue.TOO_LARGE)),
        )
        assertTrue(ContentNote.NO_PICKER.alert)
        assertFalse(ContentNote.TEXT_SIZE.alert)
    }

    private fun receiving(phase: ReceivePhase, canReceive: Boolean = true) = QrTransferUiState(
        canReceive = canReceive,
        mode = TransferMode.RECEIVE,
        receive = ReceiveUiState(progress = ReceiveProgress(phase = phase)),
    )

    @Test
    fun `the camera opens only while receiving is possible and unfinished`() {
        assertFalse(cameraWanted(QrTransferUiState(), permissionReady = true))
        assertFalse(cameraWanted(receiving(ReceivePhase.WAITING, canReceive = false), permissionReady = true))
        for (phase in ReceivePhase.entries) {
            assertFalse(cameraWanted(receiving(phase), permissionReady = false))
        }
        assertTrue(cameraWanted(receiving(ReceivePhase.WAITING), permissionReady = true))
        assertTrue(cameraWanted(receiving(ReceivePhase.RECEIVING), permissionReady = true))
        assertTrue(cameraWanted(receiving(ReceivePhase.SOLVING), permissionReady = true))
        assertFalse(cameraWanted(receiving(ReceivePhase.DONE), permissionReady = true))
        assertFalse(cameraWanted(receiving(ReceivePhase.FAILED), permissionReady = true))
    }

    @Test
    fun `the slot follows the mode and the back camera`() {
        assertEquals(TransferSlot.SEND, transferSlot(QrTransferUiState()))
        assertEquals(TransferSlot.SEND, transferSlot(QrTransferUiState(canReceive = false)))
        assertEquals(TransferSlot.RECEIVE, transferSlot(receiving(ReceivePhase.WAITING)))
        assertEquals(TransferSlot.UNSUPPORTED, transferSlot(receiving(ReceivePhase.WAITING, canReceive = false)))
    }

    @Test
    fun `receive buttons follow the phase and the content`() {
        val waiting = receiveButtons(ReceiveUiState())
        assertEquals(ReceiveButtons(ReceivePrimary.RESTART, enabled = false, copied = false, again = false), waiting)
        val seen = receiveButtons(
            ReceiveUiState(progress = ReceiveProgress(phase = ReceivePhase.WAITING, foreign = 1)),
        )
        assertEquals(ReceivePrimary.RESTART, seen.primary)
        assertTrue(seen.enabled)
        val receivingNow = receiveButtons(
            ReceiveUiState(progress = ReceiveProgress(phase = ReceivePhase.RECEIVING, rank = 3, k = 10, useful = 3)),
        )
        assertEquals(ReceiveButtons(ReceivePrimary.RESTART, enabled = true, copied = false, again = false), receivingNow)
        val failed = receiveButtons(ReceiveUiState(progress = ReceiveProgress(phase = ReceivePhase.FAILED)))
        assertEquals(ReceiveButtons(ReceivePrimary.RESTART, enabled = true, copied = false, again = false), failed)

        val fileDone = ReceiveUiState(
            progress = ReceiveProgress(phase = ReceivePhase.DONE, content = TransferContent.File("a.bin", ByteArray(3))),
        )
        assertEquals(ReceiveButtons(ReceivePrimary.SAVE, enabled = false, copied = false, again = true), receiveButtons(fileDone))
        assertEquals(
            ReceiveButtons(ReceivePrimary.SAVE, enabled = true, copied = false, again = true),
            receiveButtons(fileDone.copy(savedFile = java.io.File("a.bin"))),
        )

        val textDone = ReceiveUiState(progress = ReceiveProgress(phase = ReceivePhase.DONE, content = TransferContent.Text("hi")))
        assertEquals(ReceiveButtons(ReceivePrimary.COPY, enabled = true, copied = false, again = true), receiveButtons(textDone))
        assertEquals(
            ReceiveButtons(ReceivePrimary.COPY, enabled = true, copied = true, again = true),
            receiveButtons(textDone.copy(outcome = ReceiveOutcome.COPIED)),
        )
    }

    @Test
    fun `block count includes the container overhead and the file name`() {
        val text = SendUiState(text = "hi", textBytes = 2, code = CodeKind.QR)
        assertEquals(SendStatus.READY, text.status)
        assertEquals(1, text.blocks)
        assertEquals(0.125, text.roundSeconds!!, 1e-9)
        // 483 − 6 − 5（"a.bin"）= 472 字节正好一块，多一个字节就两块
        val oneBlock = SendUiState(kind = PayloadKind.FILE, file = PickedFile("a.bin", 472), code = CodeKind.QR)
        assertEquals(1, oneBlock.blocks)
        assertEquals(2, oneBlock.copy(file = PickedFile("a.bin", 473)).blocks)
        assertEquals(2, oneBlock.copy(density = Density.SMALL).blocks)
        assertEquals(1, oneBlock.copy(file = PickedFile("a.bin", 1402), code = CodeKind.DOTS).blocks)
        assertEquals(2, oneBlock.copy(file = PickedFile("a.bin", 1403), code = CodeKind.DOTS).blocks)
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
