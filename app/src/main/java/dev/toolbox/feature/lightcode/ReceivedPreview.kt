package dev.toolbox.feature.lightcode

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException

/** 收到的内容能怎么预览。别的文件（PDF、压缩包……）没有预览。 */
sealed interface ReceivedPreview {
    /** 图片，[mime] 按文件头认出来，不看扩展名。 */
    data class Image(val mime: String) : ReceivedPreview

    /** 可以复制的文本保留全文。[limited] 为真时只保留界面显示的部分，复制和保存使用原文件。 */
    data class Text(val text: String, val limited: Boolean = false) : ReceivedPreview
}

/** 这份内容的预览；不能预览时为 null。纯函数，几 MB 的文件要整个扫一遍，不在主线程上调用。 */
fun receivedPreview(content: TransferContent): ReceivedPreview? = when (content) {
    is TransferContent.Text -> ReceivedPreview.Text(content.text)
    is TransferContent.File -> imageMime(content.data)?.let(ReceivedPreview::Image)
        ?: if (content.data.size > TransferContainer.MAX_TEXT_BYTES) largeText(content.data)
        else plainText(content.data)?.let { ReceivedPreview.Text(it) }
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

/**
 * 超过剪贴板上限的文件必须完整验证 UTF-8、控制字符和空白，不把整份内容变成大字符串。
 * 解码器严格报告坏码。多留几格，确保首块能装下 BOM 和预览边界处的代理对。
 */
private fun largeText(data: ByteArray): ReceivedPreview.Text? {
    val decoder = Charsets.UTF_8.newDecoder()
    val source = ByteBuffer.wrap(data)
    // 该路径的文件超过 256,000 字节，合法 UTF-8 即使每字三字节也一定超过展示上限。
    val limit = LightCodeFormat.TEXT_PREVIEW_CHARS
    val chars = CharArray(limit + 4)
    val block = CharBuffer.wrap(chars)
    var prefix: String? = null
    var visible = false
    var finishing = false
    while (true) {
        block.clear()
        // 输入耗尽不代表解码器里没有字节。有的实现到 flush 才报告末尾被截断的多字节字符。
        val status = if (finishing) decoder.flush(block) else decoder.decode(source, block, true)
        if (status.isError) return null
        val count = block.position()
        val first = if (prefix == null && count > 0 && chars[0] == '\uFEFF') 1 else 0
        for (i in first until count) {
            if (chars[i].isDisallowedControl()) return null
        }
        if (!visible) {
            for (i in first until count) {
                if (!chars[i].isWhitespace()) {
                    visible = true
                    break
                }
            }
        }
        if (prefix == null) {
            var end = minOf(count, first + limit)
            if (end > first && chars[end - 1].isHighSurrogate()) end--
            prefix = String(chars, first, end - first)
        }
        if (status.isUnderflow) {
            if (finishing) break
            finishing = true
        } else if (!finishing) {
            if (visible) {
                skipPrintableAscii(data, source)
            } else {
                // 预览全是空格时仍要检查后面是否有文字。只跳过确认的空白，首个其他字节仍交给解码器。
                var i = source.position()
                while (i <= data.size - 8 && source.getLong(i) == SPACES) i += 8
                source.position(i)
            }
        }
    }
    return if (visible) ReceivedPreview.Text(checkNotNull(prefix), limited = true) else null
}

/**
 * 越过已经确认是可打印 ASCII 或制表、换行的一段。其他字节一律留给严格解码器。
 * 每字节都在 0x20..0x7E 时，原值、减 32、加 1 的最高位都为零，且不存在跨字节借位和进位。
 */
private fun skipPrintableAscii(data: ByteArray, source: ByteBuffer) {
    var i = source.position()
    while (i < data.size) {
        if (i <= data.size - 8) {
            val word = source.getLong(i)
            val high = (word or (word - SPACES) or (word + ONES)) and HIGH_BITS
            if (high == 0L) {
                i += 8
                continue
            }
            // 大端。借位可能让相邻字节提前停下，此时逐个核实。
            i += high.countLeadingZeroBits() / 8
        }
        val c = data[i].toInt()
        if (c !in 32..126 && c != 9 && c != 10 && c != 13) break
        i++
    }
    source.position(i)
}

/** 整个文件是 UTF-8 文本时返回它（去掉开头的 BOM）；空文件、带控制字符的、解不出来的返回 null。 */
internal fun plainText(data: ByteArray): String? {
    if (data.isEmpty()) return null
    val source = ByteBuffer.wrap(data)
    skipPrintableAscii(data, source)
    if (!source.hasRemaining()) return String(data, Charsets.US_ASCII).takeIf { it.isNotBlank() }
    source.rewind()
    val text = try {
        Charsets.UTF_8.newDecoder().decode(source).toString().removePrefix("\uFEFF")
    } catch (_: CharacterCodingException) {
        return null
    }
    return text.takeIf { it.isNotBlank() && it.none { c -> c.isDisallowedControl() } }
}

private const val ONES = 0x0101_0101_0101_0101L
private const val SPACES = 0x2020_2020_2020_2020L
private const val HIGH_BITS = -0x7f7f_7f7f_7f7f_7f80L

private fun Char.isDisallowedControl() =
    (code < 32 && this != '\t' && this != '\n' && this != '\r') || code in 127..159

private val HEIF_BRANDS = listOf("heic", "heix", "mif1", "msf1", "hevc")

private fun ByteArray.hasAt(offset: Int, magic: String): Boolean =
    size >= offset + magic.length && magic.indices.all { (this[offset + it].toInt() and 0xFF) == magic[it].code }

private fun littleEndianInt(data: ByteArray, offset: Int): Int =
    (0..3).sumOf { (data[offset + it].toInt() and 0xFF) shl (8 * it) }
