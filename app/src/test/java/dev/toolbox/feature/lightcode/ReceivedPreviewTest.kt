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
}
