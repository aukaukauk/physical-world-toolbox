package dev.toolbox.feature.lightcode

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class LightCodeModelTest {

    @Test
    fun `a frame leaves room for the header`() {
        assertEquals(1413, LightCodeFormat.blockSize)
    }

    @Test
    fun `every speed holds each frame for a whole number of display refreshes`() {
        assertTrue(SendUiState().fps in TransferSpeed.options)
        assertTrue(TransferSpeed.options.all { 60 % it == 0 })
    }

    @Test
    fun `a round is one frame per block`() {
        assertEquals(23.0, LightCodeFormat.roundSeconds(184, 8), 1e-9)
    }

    @Test
    fun `durations round up and switch to minutes from one minute on`() {
        assertEquals("23\u00A0s", LightCodeFormat.duration(23.0))
        assertEquals("24\u00A0s", LightCodeFormat.duration(23.01))
        assertEquals("1\u00A0s", LightCodeFormat.duration(0.1))
        assertEquals("1:00", LightCodeFormat.duration(59.2))
        assertEquals("2:58", LightCodeFormat.duration(177.4))
    }

    @Test
    fun `the largest file fits the block count of the frame header`() {
        val stream = TransferContainer.packedSize(TransferContainer.MAX_NAME_BYTES, TransferContainer.MAX_DATA_BYTES)
        assertTrue(TransferFrame.blockCount(stream, LightCodeFormat.blockSize) <= TransferFrame.MAX_K)
    }

    @Test
    fun `sizes and rates are formatted with a dot`() {
        assertEquals("86.4\u00A0KB", LightCodeFormat.bytes(86_400))
        assertEquals("512\u00A0B", LightCodeFormat.bytes(512))
        assertEquals("5.0\u00A0MB", LightCodeFormat.bytes(TransferContainer.MAX_DATA_BYTES))
        assertEquals("256\u00A0KB", LightCodeFormat.bytes(TransferContainer.MAX_TEXT_BYTES))
        assertEquals("28.3", LightCodeFormat.kbPerSecond(LightCodeFormat.maxBytesPerSecond(20)))
        assertEquals("42.4", LightCodeFormat.kbPerSecond(LightCodeFormat.maxBytesPerSecond(30)))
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

    private fun receiving(phase: ReceivePhase, canReceive: Boolean = true) = LightCodeUiState(
        canReceive = canReceive,
        mode = TransferMode.RECEIVE,
        receive = ReceiveUiState(progress = ReceiveProgress(phase = phase)),
    )

    @Test
    fun `the camera opens only while receiving is possible and unfinished`() {
        assertFalse(cameraWanted(LightCodeUiState(), permissionReady = true))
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
        assertEquals(TransferSlot.SEND, transferSlot(LightCodeUiState()))
        assertEquals(TransferSlot.SEND, transferSlot(LightCodeUiState(canReceive = false)))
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
    fun `the page is laid out again only when buttons, phase or content change`() {
        fun page(progress: ReceiveProgress) = LightCodeUiState(mode = TransferMode.RECEIVE, receive = ReceiveUiState(progress = progress))
        val receiving = ReceiveProgress(phase = ReceivePhase.RECEIVING, rank = 3, k = 9, useful = 3)
        val states = listOf(
            page(ReceiveProgress()),
            page(ReceiveProgress(foreign = 2)),
            page(receiving),
            page(receiving.copy(phase = ReceivePhase.FAILED)),
            page(ReceiveProgress(phase = ReceivePhase.DONE, content = TransferContent.Text("hi"))),
        )
        for (state in states) {
            val laid = state.layout()
            assertEquals(receiveButtons(state.receive), receiveButtons(laid.receive))
            assertEquals(cameraWanted(state, true), cameraWanted(laid, true))
            assertEquals(state.receive.progress.content, laid.receive.progress.content)
        }
        assertEquals(states.size, states.map { it.layout() }.distinct().size)
        // 又收到几帧、速率变了：版式不变
        val later = receiving.copy(rank = 5, useful = 5, duplicate = 40, bytesPerSecond = 2_900.0, remainingSeconds = 3.5)
        assertEquals(page(receiving).layout(), page(later).layout())
    }

    @Test
    fun `block count includes the container overhead and the file name`() {
        val text = SendUiState(text = "hi", textBytes = 2)
        assertEquals(SendStatus.READY, text.status)
        assertEquals(1, text.blocks)
        assertEquals(0.05, text.roundSeconds!!, 1e-9)
        // 1413 − 6 − 5（"a.bin"）= 1402 字节正好一块，多一个字节就两块
        val oneBlock = SendUiState(kind = PayloadKind.FILE, file = PickedFile("a.bin", 1402))
        assertEquals(1, oneBlock.blocks)
        assertEquals(2, oneBlock.copy(file = PickedFile("a.bin", 1403)).blocks)
    }

    @Test
    fun `long received text is cut for display only`() {
        val text = "字".repeat(2500)
        assertEquals(2000, LightCodeFormat.previewText(text).length)
        assertEquals("短", LightCodeFormat.previewText("短"))
        // 不切开代理对
        val emoji = "a".repeat(1999) + "😀" + "b"
        assertEquals(1999, LightCodeFormat.previewText(emoji).length)
    }

    @Test
    fun `file sizes are hints even when a stream advertises nothing or more than it can supply`() {
        val bytes = ByteArray(150_001) { (it * 71).toByte() }
        for (estimate in listOf(-1, 0, 1, 8192, bytes.size, Int.MAX_VALUE)) {
            fun source() = object : ByteArrayInputStream(bytes) {
                override fun available(): Int = if (estimate < 0) throw java.io.IOException("没有长度") else estimate
                override fun read(target: ByteArray, off: Int, len: Int): Int = super.read(target, off, minOf(23, len))
                fun used() = pos
            }
            assertArrayEquals(bytes, readAtMost(source(), bytes.size))
            assertArrayEquals(bytes, readAtMost(source(), bytes.size + 12))
            val short = source()
            assertNull(readAtMost(short, 77776))
            assertEquals(77777, short.used())
        }
    }

    @Test
    fun `reading stops one byte past the limit`() {
        assertArrayEquals(byteArrayOf(1, 2, 3), readAtMost(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3))
        assertNull(readAtMost(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)), 3))
        assertArrayEquals(ByteArray(0), readAtMost(ByteArrayInputStream(ByteArray(0)), 3))
    }
}
