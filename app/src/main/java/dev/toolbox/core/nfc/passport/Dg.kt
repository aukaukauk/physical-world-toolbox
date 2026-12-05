package dev.toolbox.core.nfc.passport

import dev.toolbox.core.nfc.apdu.TlvFormatException
import dev.toolbox.core.nfc.apdu.first
import dev.toolbox.core.nfc.apdu.parseTlvs
import java.time.LocalDate

/**
 * 解析 DG1：`61` → `5F1F` → 机读码文本。格式不对、没有机读码时返回 null。
 * 护照的 88 个字符拆成字段（年份按 [today] 定世纪），其余长度只按行切开。
 */
fun parseDg1(bytes: ByteArray, today: LocalDate): Dg1? {
    val mrz = try {
        val outer = parseTlvs(bytes).first(0x61) ?: return null
        outer.children().first(0x5F1F)?.value ?: return null
    } catch (_: TlvFormatException) {
        return null
    }
    val text = String(mrz, Charsets.US_ASCII)
    if (text.isEmpty() || text.any { it !in '0'..'9' && it !in 'A'..'Z' && it != '<' }) return null
    return Dg1(text, mrzLines(text), parseTd3(text, today))
}

/** 证件照的编码。 */
enum class FaceImageFormat {
    JPEG,

    /** JPEG 2000 的 JP2 文件格式。 */
    JP2,

    /** JPEG 2000 的裸码流。 */
    J2K,
}

/** DG2 里证件照的位置：从 [offset] 到文件尾。 */
data class FaceImage(val format: FaceImageFormat, val offset: Int)

/**
 * 在 DG2 里找证件照：不解析生物特征头，直接找图像的起始标记，取最先出现的那个。都没有时返回 null。
 */
fun findFaceImage(dg2: ByteArray): FaceImage? {
    var best: FaceImage? = null
    for ((format, marker) in IMAGE_MARKERS) {
        val at = indexOf(dg2, marker)
        if (at >= 0 && (best == null || at < best.offset)) best = FaceImage(format, at)
    }
    return best
}

private val IMAGE_MARKERS = listOf(
    FaceImageFormat.JPEG to bytes(0xFF, 0xD8, 0xFF),
    FaceImageFormat.JP2 to bytes(0x00, 0x00, 0x00, 0x0C, 0x6A, 0x50, 0x20, 0x20, 0x0D, 0x0A, 0x87, 0x0A),
    FaceImageFormat.J2K to bytes(0xFF, 0x4F, 0xFF, 0x51),
)

private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
    outer@ for (i in 0..haystack.size - needle.size) {
        for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
        return i
    }
    return -1
}
