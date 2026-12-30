package dev.toolbox.core.nfc

import java.net.URI
import java.net.URISyntaxException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/** 供界面展示的记录内容；未知的类型或损坏的载荷保留原始记录。 */
sealed interface NdefContent {
    data class Text(val language: String, val text: String) : NdefContent
    data class Uri(val uri: String) : NdefContent
    data class SmartPoster(val uri: String?, val titles: List<Text>) : NdefContent
    data class Mime(val mimeType: String, val payload: ByteArray) : NdefContent {
        override fun equals(other: Any?): Boolean =
            other is Mime && mimeType == other.mimeType && payload.contentEquals(other.payload)
        override fun hashCode(): Int = 31 * mimeType.hashCode() + payload.contentHashCode()
    }
    data class AndroidApp(val packageName: String) : NdefContent
    data class External(val domainType: String, val payload: ByteArray) : NdefContent {
        override fun equals(other: Any?): Boolean =
            other is External && domainType == other.domainType && payload.contentEquals(other.payload)
        override fun hashCode(): Int = 31 * domainType.hashCode() + payload.contentHashCode()
    }
    data class Unknown(val record: NdefRecordData) : NdefContent
}

// NFC Forum URI RTD 1.0 §3.2.2，索引就是记录里的前缀码。
private val uriPrefixes = listOf(
    "", "http://www.", "https://www.", "http://", "https://", "tel:", "mailto:",
    "ftp://anonymous:anonymous@", "ftp://ftp.", "ftps://", "sftp://", "smb://", "nfs://", "ftp://",
    "dav://", "news:", "telnet://", "imap:", "rtsp://", "urn:", "pop:", "sip:", "sips:", "tftp:",
    "btspp://", "btl2cap://", "btgoep://", "tcpobex://", "irdaobex://", "file://", "urn:epc:id:",
    "urn:epc:tag:", "urn:epc:pat:", "urn:epc:raw:", "urn:epc:", "urn:nfc:",
)
private val languageTag = Regex("[A-Za-z]{1,8}(?:-[A-Za-z0-9]{1,8})*")
private val textType = byteArrayOf(0x54)
private val uriType = byteArrayOf(0x55)
private val posterType = byteArrayOf(0x53, 0x70)

private fun ByteArray.readString(charset: Charset, start: Int = 0, length: Int = size - start): String? =
    try {
        charset.newDecoder().decode(ByteBuffer.wrap(this, start, length)).toString()
    } catch (_: CharacterCodingException) {
        null
    }

private fun ByteArray.decodeText(): NdefContent.Text? {
    val status = firstOrNull()?.toInt() ?: return null
    val length = status and 0x3f
    if (length >= size) return null
    val language = readString(Charsets.US_ASCII, 1, length) ?: return null
    if (!languageTag.matches(language)) return null
    val charset = if (status and 0x80 == 0) Charsets.UTF_8 else Charsets.UTF_16
    val text = readString(charset, 1 + length) ?: return null
    return NdefContent.Text(language, text)
}

// 只检查绝对 URI 的语法，保留 IRI 的 Unicode 文字、转义形式和自定义协议。
private fun String.isAbsoluteUri(): Boolean = try {
    URI(this).isAbsolute
} catch (_: URISyntaxException) {
    false
}

private fun ByteArray.decodeUri(): NdefContent.Uri? {
    val code = firstOrNull()?.toInt()?.and(0xff) ?: return null
    val rest = readString(Charsets.UTF_8, 1) ?: return null
    // URI RTD 规定读取保留码时按 0x00 处理。
    val uri = uriPrefixes.getOrElse(code) { "" } + rest
    return if (uri.isAbsoluteUri()) NdefContent.Uri(uri) else null
}

private fun ByteArray.decodePoster(): NdefContent.SmartPoster? {
    val records = try {
        parseNdefMessage(this)
    } catch (_: NdefFormatException) {
        return null
    }
    var uri: String? = null
    val titles = mutableListOf<NdefContent.Text>()
    val languages = mutableSetOf<String>()
    // 只读取海报直属的 URI 和标题；扩展字段的载荷不会改变该海报的含义。
    for (record in records) {
        if (record.tnf != 1) continue
        when {
            record.type.contentEquals(textType) -> {
                val title = record.payload.decodeText() ?: return null
                if (!languages.add(title.language.lowercase())) return null
                titles.add(title)
            }
            record.type.contentEquals(uriType) -> {
                if (uri != null) return null
                uri = record.payload.decodeUri()?.uri ?: return null
            }
        }
    }
    return NdefContent.SmartPoster(uri, titles)
}

/** 解读文本、URI、智能海报、MIME 和外部类型；不执行记录里的 URI 或应用。 */
fun NdefRecordData.decode(): NdefContent {
    val content = when (tnf) {
        1 -> when {
            type.contentEquals(textType) -> payload.decodeText()
            type.contentEquals(uriType) -> payload.decodeUri()
            type.contentEquals(posterType) -> payload.decodePoster()
            else -> null
        }
        2 -> type.readString(Charsets.US_ASCII)?.let { NdefContent.Mime(it, payload) }
        3 -> type.readString(Charsets.UTF_8)?.takeIf { it.isAbsoluteUri() }?.let { NdefContent.Uri(it) }
        4 -> type.readString(Charsets.US_ASCII)?.let { name ->
            if (name.equals("android.com:pkg", ignoreCase = true)) {
                payload.readString(Charsets.UTF_8)?.let { NdefContent.AndroidApp(it) }
            } else {
                NdefContent.External(name, payload)
            }
        }
        else -> null
    }
    return content ?: NdefContent.Unknown(this)
}

/** 创建 UTF-8 文本记录；语言标记为最多 63 字节的 RFC 3066 标记。 */
fun textRecord(text: String, language: String = "zh"): NdefRecordData {
    require(language.length <= 63 && (language == "zh" || languageTag.matches(language))) { "文本记录的语言标记无效" }
    val body = normalizeLines(text).toByteArray()
    val payload = ByteArray(1 + language.length + body.size)
    payload[0] = language.length.toByte()
    for (i in language.indices) payload[1 + i] = language[i].code.toByte()
    body.copyInto(payload, 1 + language.length)
    return NdefRecordData(1, textType.copyOf(), byteArrayOf(), payload)
}

/** 只在发现单独的 CR 或 LF 后才建新串，已有的 CRLF 原样保留。 */
private fun normalizeLines(text: String): String {
    if ('\n' !in text && '\r' !in text) return text
    var out: StringBuilder? = null
    var start = 0
    var i = 0
    while (i < text.length) {
        val c = text[i++]
        if (c == '\r' && text.getOrNull(i) == '\n') {
            i++
        } else if (c == '\r' || c == '\n') {
            if (out == null) out = StringBuilder(text.length)
            out.append(text, start, i - 1).append("\r\n")
            start = i
        }
    }
    return out?.append(text, start, text.length)?.toString() ?: text
}

/** 使用最长匹配前缀创建 URI 短写；URI 的其余部分按 UTF-8 保存。 */
fun uriRecord(uri: String): NdefRecordData {
    require(uri.isAbsoluteUri()) { "需要格式有效的绝对 URI" }
    var code = 0
    for (i in uriPrefixes.indices) {
        val prefix = uriPrefixes[i]
        if (prefix.length > uriPrefixes[code].length && uri.startsWith(prefix)) code = i
    }
    val payload = byteArrayOf(code.toByte()) + uri.substring(uriPrefixes[code].length).toByteArray()
    return NdefRecordData(1, uriType.copyOf(), byteArrayOf(), payload)
}
