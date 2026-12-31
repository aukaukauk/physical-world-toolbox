package dev.toolbox.core.nfc

import dev.toolbox.core.tr

/** 一次贴卡读到的摘要。ATQA 按空中传输的字节顺序显示，UID 各字节以冒号隔开。 */
data class NfcTagSummary(
    val uidHex: String,
    val techs: List<String>,
    val typeLabel: String,
    val atqaHex: String?,
    val sakHex: String?,
    val mifareClassic: MifareClassicInfo?,
    val ultralight: UltralightInfo?,
    val ndef: NdefInfo?,
)

/** 系统报告的 Classic 兼容存储布局。 */
data class MifareClassicInfo(val sectorCount: Int, val blockCount: Int, val sizeBytes: Int)

/** 型号来自版本响应或系统的类型提示。versionHex 为读到的八字节版本响应。 */
data class UltralightInfo(val model: String, val versionHex: String?)

/** message 为空列表表示标签尚无消息，null 表示本次读取失败。 */
data class NdefInfo(
    val type: String,
    val maxSize: Int,
    val isWritable: Boolean,
    val canMakeReadOnly: Boolean?,
    val message: List<NdefRecordData>?,
)

internal fun ByteArray.tagHex(separator: String = ""): String = buildString(size * (2 + separator.length)) {
    for (i in this@tagHex.indices) {
        if (i > 0) append(separator)
        appendHexByte(this@tagHex[i])
    }
}

/** 把一个字节写成两位大写十六进制。一张卡上千个字节，逐个走 `String.format` 要好几毫秒。 */
internal fun StringBuilder.appendHexByte(byte: Byte): StringBuilder =
    append(HEX_DIGITS[(byte.toInt() shr 4) and 0xf]).append(HEX_DIGITS[byte.toInt() and 0xf])

private const val HEX_DIGITS = "0123456789ABCDEF"

/** NXP NTAG213/215/216 表 28、MF0ULX1 表 15。匹配完整版本，以免仅凭容量误认其他芯片。 */
internal fun versionModel(version: ByteArray): String? = when (version.tagHex()) {
    "0004040201000F03" -> "NTAG213"
    "0004040201001103" -> "NTAG215"
    "0004040201001303" -> "NTAG216"
    "0004030101000B03", "0004030201000B03" -> "MIFARE Ultralight EV1 (48 B)"
    "0004030101000E03", "0004030201000E03" -> "MIFARE Ultralight EV1 (128 B)"
    else -> null
}

/** NXP AN10833 表 3、4。仅用于决定是否尝试读 Type 2 版本，不据此断言型号。 */
internal fun mayBeType2(sak: Int?, atqa: ByteArray?): Boolean =
    sak == 0 && atqa.contentEquals(byteArrayOf(0x44, 0x00))

internal fun classicLabel(family: String, size: Int): String = when (size) {
    320 -> "$family Mini"
    1024 -> "$family 1K"
    2048 -> "$family 2K"
    4096 -> "$family 4K"
    else -> family
}

/** 缺少型号响应或系统专用技术时，显示协议或兼容系列。ATQA 单独不足以识别芯片。 */
internal fun tagFamilyLabel(techs: List<String>, sak: Int?, atqa: ByteArray?): String = when {
    "IsoDep" in techs -> tr("ISO 14443-4 (CPU 卡)", "ISO 14443-4 (smart card)")
    "NfcF" in techs -> "FeliCa"
    "NfcV" in techs -> "ISO 15693 (NFC-V)"
    "NfcB" in techs -> "ISO 14443-3 B"
    "NfcA" in techs -> when {
        sak != null && sak and 0x24 == 0x20 -> tr("ISO 14443-4 (CPU 卡)", "ISO 14443-4 (smart card)")
        mayBeType2(sak, atqa) -> tr("NFC-A（可能为 Type 2 标签）", "NFC-A (possibly a Type 2 tag)")
        sak == 0x08 || sak == 0x18 -> tr("MIFARE Classic / Plus 兼容卡", "MIFARE Classic / Plus compatible")
        else -> "ISO 14443-3 A"
    }
    "NfcBarcode" in techs -> tr("NFC 条码", "NFC barcode")
    else -> tr("未知 NFC 标签", "Unknown NFC tag")
}
