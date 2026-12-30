package dev.toolbox.feature.lightcode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceivedPreviewTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private fun file(data: ByteArray, name: String = "a.bin") = TransferContent.File(name, data)

    @Test
    fun `images are recognised by their header, not by the name`() {
        val png = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0)
        assertEquals(ReceivedPreview.Image("image/png"), receivedPreview(file(png, "notes.txt")))
        assertEquals("image/jpeg", imageMime(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertEquals("image/gif", imageMime("GIF89a..".toByteArray()))
        assertEquals("image/webp", imageMime("RIFF\u0001\u0002\u0003\u0004WEBPVP8 ".toByteArray()))
        assertEquals("image/heif", imageMime(bytes(0, 0, 0, 24) + "ftypheic".toByteArray()))
        assertEquals("image/avif", imageMime(bytes(0, 0, 0, 24) + "ftypavif".toByteArray()))
        // 视频也用 ftyp；WAV 也用 RIFF
        assertNull(imageMime(bytes(0, 0, 0, 24) + "ftypisom".toByteArray()))
        assertNull(imageMime("RIFF\u0001\u0002\u0003\u0004WAVEfmt ".toByteArray()))
        assertNull(imageMime(ByteArray(0)))
        assertNull(receivedPreview(file(ByteArray(40), "photo.jpg")))
    }

    @Test
    fun `text that starts with BM is not a bitmap`() {
        val text = "BMI = 21.5, measured this morning"
        assertEquals(ReceivedPreview.Text(text), receivedPreview(file(text.toByteArray())))
        val bitmap = ByteArray(64)
        "BM".toByteArray().copyInto(bitmap)
        bitmap[2] = 64
        assertEquals("image/bmp", imageMime(bitmap))
    }

    @Test
    fun `text files must be clean UTF-8`() {
        assertEquals("a,b\r\n1\t2\n", plainText("a,b\r\n1\t2\n".toByteArray()))
        assertEquals("温度 25", plainText("\uFEFF温度 25".toByteArray()))
        assertNull(plainText(ByteArray(0)))
        assertNull(plainText(" \n".toByteArray()))
        assertNull(plainText("a\u0000b".toByteArray()))
        assertNull(plainText(bytes(0xC4, 0xE3, 0xBA, 0xC3)))
    }

    @Test
    fun `an image can be previewed only once it is decoded`() {
        val image = ReceiveUiState(preview = ReceivedPreview.Image("image/png"))
        assertFalse(canPreview(image, pictureReady = false))
        assertTrue(canPreview(image, pictureReady = true))
        assertTrue(canPreview(ReceiveUiState(preview = ReceivedPreview.Text("hi")), pictureReady = false))
        assertFalse(canPreview(ReceiveUiState(), pictureReady = false))
    }

    @Test
    fun `text is copied as text unless the clipboard cannot hold it`() {
        assertEquals("hi", copyText(TransferContent.Text("hi"), null))
        val small = file("hi".toByteArray())
        assertEquals("hi", copyText(small, receivedPreview(small)))
        val big = file(ByteArray(TransferContainer.MAX_TEXT_BYTES + 1) { 'a'.code.toByte() })
        assertTrue(receivedPreview(big) is ReceivedPreview.Text)
        assertNull(copyText(big, receivedPreview(big)))
        assertNull(copyText(file(ByteArray(4)), ReceivedPreview.Image("image/png")))
        assertNull(copyText(null, null))
    }

    @Test
    fun `clipboard limit preserves whole text and the next byte switches to a file`() {
        val size = TransferContainer.MAX_TEXT_BYTES
        val whole = file(ByteArray(size) { 65 })
        val preview = receivedPreview(whole) as ReceivedPreview.Text
        assertFalse(preview.limited)
        assertEquals("A".repeat(size), copyText(whole, preview))
        val large = file(whole.data + 65.toByte())
        val first = receivedPreview(large) as ReceivedPreview.Text
        assertTrue(first.limited)
        assertEquals("A".repeat(LightCodeFormat.TEXT_PREVIEW_CHARS), first.text)
        assertNull(copyText(large, first))
    }

    @Test
    fun `prefix drops one BOM and never splits a surrogate pair`() {
        val max = LightCodeFormat.TEXT_PREVIEW_CHARS
        for (len in listOf(max - 2, max - 1, max, max + 2, max + 3)) {
            val text = " ".repeat(len) + "🧭\uFEFF" + "温".repeat(90_000)
            val large = file(("\uFEFF" + text).toByteArray())
            val shown = receivedPreview(large) as ReceivedPreview.Text
            assertEquals(LightCodeFormat.previewText(text), shown.text)
            assertTrue(shown.limited)
        }
    }

    @Test
    fun `late nonblank and trailing controls are checked even after preview fills`() {
        val blank = "\uFEFF" + " \t\u2003\u00A0\r\n".repeat(40_000)
        assertNull(receivedPreview(file(blank.toByteArray())))
        val first = receivedPreview(file((blank + "X").toByteArray())) as ReceivedPreview.Text
        assertTrue(first.text.isBlank())
        assertTrue(first.limited)
        val head = ByteArray(TransferContainer.MAX_TEXT_BYTES + 8) { 65 }
        for (invalid in listOf(
            bytes(0), bytes(0x7F), bytes(0xC2, 0x80), bytes(0xC2, 0x9F), bytes(0xC0, 0x80),
            bytes(0xE2, 0x82), bytes(0xED, 0xA0, 0x80), bytes(0xF4, 0x90, 0x80, 0x80),
        )) {
            assertNull(receivedPreview(file(head + invalid)))
        }
    }

    @Test
    fun `long spaces retain a single late letter and reject invalid tails`() {
        val blank = ByteArray(300_000) { 32 }
        assertNull(receivedPreview(file(blank)))
        for (i in 0..7) {
            val prefix = blank.copyOfRange(0, blank.size - i)
            val text = receivedPreview(file(prefix + "好".toByteArray())) as ReceivedPreview.Text
            assertTrue(text.limited)
            assertTrue(text.text.isBlank())
            assertNull(receivedPreview(file(prefix + bytes(0xe0))))
            assertNull(receivedPreview(file(prefix + bytes(0, 65))))
        }
    }

    @Test
    fun `every lane of the ASCII fast path agrees with the strict decoder`() {
        val data = ByteArray(TransferContainer.MAX_TEXT_BYTES + 12) { 65 }
        val offset = LightCodeFormat.TEXT_PREVIEW_CHARS + 4
        // 定位到第一个快速扫描的字。包括高位字节、混入的空白、跨字节借位和进位。
        for (lane in 0..7) {
            for (c in listOf(0, 9, 10, 11, 13, 31, 32, 33, 126, 127, 128, 192, 255)) {
                data.fill(32, offset, offset + 8)
                data[offset + lane] = c.toByte()
                assertEquals(c in 32..126 || c == 9 || c == 10 || c == 13, receivedPreview(file(data)) != null)
            }
            "🧭Ω☃".toByteArray().copyInto(data, offset + lane)
            assertTrue(receivedPreview(file(data)) is ReceivedPreview.Text)
            data.fill(65, offset, offset + 20)
        }
    }
}
