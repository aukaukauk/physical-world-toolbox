package dev.toolbox.feature.lightcode

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/** 收到的内容能怎么预览。别的文件（PDF、压缩包……）没有预览。 */
sealed interface ReceivedPreview {
    /** 图片，[mime] 按文件头认出来，不看扩展名。 */
    data class Image(val mime: String) : ReceivedPreview

    /** 发来的文本，或者内容是 UTF-8 文本的文件。[text] 是全文。 */
    data class Text(val text: String) : ReceivedPreview
}

/** 这份内容的预览；不能预览时为 null。纯函数，几 MB 的文件要整个扫一遍，不在主线程上调用。 */
fun receivedPreview(content: TransferContent): ReceivedPreview? = when (content) {
    is TransferContent.Text -> ReceivedPreview.Text(content.text)
    is TransferContent.File -> imageMime(content.data)?.let(ReceivedPreview::Image)
        ?: plainText(content.data)?.let(ReceivedPreview::Text)
}

/**
 * 能不能打开预览。图片要等解码好才算（[pictureReady]）：文件头对、内容却坏了的图片解不出来，就当没有预览。
 */
fun canPreview(receive: ReceiveUiState, pictureReady: Boolean): Boolean = when (receive.preview) {
    is ReceivedPreview.Text -> true
    is ReceivedPreview.Image -> pictureReady
    null -> false
}

/**
 * 预览窗口点「复制」时放进剪贴板的文字；为 null 时复制的是文件本身：图片，以及大到剪贴板装不下的文本文件。
 */
fun copyText(content: TransferContent?, preview: ReceivedPreview?): String? = when (content) {
    is TransferContent.Text -> content.text
    is TransferContent.File -> (preview as? ReceivedPreview.Text)?.text?.takeIf { content.data.size <= TransferContainer.MAX_TEXT_BYTES }
    null -> null
}

/** 按文件头认图片，返回它的 MIME 类型。 */
internal fun imageMime(data: ByteArray): String? = when {
    data.hasAt(0, "\u0089PNG\r\n\u001A\n") -> "image/png"
    data.hasAt(0, "\u00FF\u00D8\u00FF") -> "image/jpeg"
    data.hasAt(0, "GIF87a") || data.hasAt(0, "GIF89a") -> "image/gif"
    data.hasAt(0, "RIFF") && data.hasAt(8, "WEBP") -> "image/webp"
    // 「BM」两个字母太常见，再看文件头里写的长度对不对
    data.hasAt(0, "BM") && data.size >= 26 && littleEndianInt(data, 2) == data.size -> "image/bmp"
    data.hasAt(4, "ftyp") -> when {
        HEIF_BRANDS.any { data.hasAt(8, it) } -> "image/heif"
        data.hasAt(8, "avif") -> "image/avif"
        else -> null
    }
    else -> null
}

/** 整个文件是 UTF-8 文本时返回它（去掉开头的 BOM）；空文件、带控制字符的、解不出来的返回 null。 */
internal fun plainText(data: ByteArray): String? {
    if (data.isEmpty()) return null
    val text = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString().removePrefix("\uFEFF")
    } catch (_: CharacterCodingException) {
        return null
    }
    return text.takeIf { it.isNotBlank() && it.none { c -> c.isISOControl() && c !in TEXT_CONTROLS } }
}

private const val TEXT_CONTROLS = "\t\n\r"
private val HEIF_BRANDS = listOf("heic", "heix", "mif1", "msf1", "hevc")

private fun ByteArray.hasAt(offset: Int, magic: String): Boolean =
    size >= offset + magic.length && magic.indices.all { (this[offset + it].toInt() and 0xFF) == magic[it].code }

private fun littleEndianInt(data: ByteArray, offset: Int): Int =
    (0..3).sumOf { (data[offset + it].toInt() and 0xFF) shl (8 * it) }
