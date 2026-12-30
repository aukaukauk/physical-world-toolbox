package dev.toolbox.feature.nfc

import dev.toolbox.core.nfc.NdefRecordData
import dev.toolbox.core.nfc.encodeNdefFile
import dev.toolbox.core.nfc.validateNdefRecords
import dev.toolbox.core.nfc.hce.NDEF_MESSAGE_MAX_BYTES
import dev.toolbox.core.nfc.textRecord
import dev.toolbox.core.nfc.uriRecord
import dev.toolbox.ui.haptics.HapticKind
import java.io.ByteArrayOutputStream
import java.util.Locale

/** 标签内容的种类，顺序就是页面上选项的顺序。 */
enum class ContentKind { URI, TEXT, WIFI, CONTACT }

/** 页面上的输入框。 */
enum class ContentInput { URI, TEXT, SSID, PASSWORD, NAME, PHONE, EMAIL }

/**
 * 输入框里的内容。只在 ViewModel 的内存里，不进页面保存状态（Wi-Fi 密码尤其不能落盘）。
 */
data class ContentInputs(
    val uri: String = "",
    val text: String = "",
    val ssid: String = "",
    val password: String = "",
    val name: String = "",
    val phone: String = "",
    val email: String = "",
) {
    operator fun get(input: ContentInput): String = when (input) {
        ContentInput.URI -> uri
        ContentInput.TEXT -> text
        ContentInput.SSID -> ssid
        ContentInput.PASSWORD -> password
        ContentInput.NAME -> name
        ContentInput.PHONE -> phone
        ContentInput.EMAIL -> email
    }

    fun with(input: ContentInput, value: String): ContentInputs = when (input) {
        ContentInput.URI -> copy(uri = value)
        ContentInput.TEXT -> copy(text = value)
        ContentInput.SSID -> copy(ssid = value)
        ContentInput.PASSWORD -> copy(password = value)
        ContentInput.NAME -> copy(name = value)
        ContentInput.PHONE -> copy(phone = value)
        ContentInput.EMAIL -> copy(email = value)
    }
}

/** 内容为什么不能用。页面按它取文案。 */
enum class ContentProblem {
    BAD_URI,
    SSID_MISSING,
    SSID_TOO_LONG,
    PASSWORD_LENGTH,
    PASSWORD_CHARS,
    NAME_MISSING,
    CONTACT_MISSING,
    TOO_LARGE,
}

/** 输入框里的内容能不能写、能不能模拟。 */
sealed interface ContentDraft {
    data object Empty : ContentDraft
    data class Invalid(val problem: ContentProblem) : ContentDraft

    /** [sizeBytes] 是 NDEF 消息的字节数。 */
    data class Ready(val records: List<NdefRecordData>, val sizeBytes: Int) : ContentDraft
}

/**
 * 「写入」「模拟」两个页签共用的内容，和模拟的状态（纯数据）。
 *
 * @property emulating 用户点了开始、还没停（真正应答还要页面在前台、NFC 已开）。
 * @property preferred 这次开始后系统是否接受了「前台优先」；还没试过时为 null。
 * @property reads 这次开始以来被读完的次数。
 */
data class TagContentState(
    val kind: ContentKind = ContentKind.URI,
    val inputs: ContentInputs = ContentInputs(),
    val draft: ContentDraft = ContentDraft.Empty,
    val emulating: Boolean = false,
    val preferred: Boolean? = null,
    val reads: Int = 0,
) {
    /** 主按钮能不能点：模拟中总能停；没开始时内容要合法。 */
    val canToggle: Boolean get() = emulating || draft is ContentDraft.Ready
}

// ── 内容 → NDEF ──

internal const val WSC_MIME = "application/vnd.wfa.wsc"
internal const val VCARD_MIME = "text/vcard"

private const val SSID_MAX_BYTES = 32
private const val PASSWORD_MIN = 8
private const val PASSWORD_MAX = 63

/** 输入框的内容 → 能不能模拟、要发出的记录、消息大小。 */
fun contentDraft(kind: ContentKind, inputs: ContentInputs): ContentDraft {
    val built: ContentDraft = when (kind) {
        ContentKind.URI -> {
            val uri = normalizeUri(inputs.uri) ?: return ContentDraft.Empty
            try {
                ContentDraft.Ready(listOf(uriRecord(uri)), 0)
            } catch (_: IllegalArgumentException) {
                ContentDraft.Invalid(ContentProblem.BAD_URI)
            }
        }
        ContentKind.TEXT -> {
            if (inputs.text.isBlank()) return ContentDraft.Empty
            // 换行统一成 CRLF 不会缩短文本。UTF-8 字节数也不会少于 UTF-16 码元数。
            if (inputs.text.length > NDEF_MESSAGE_MAX_BYTES) return ContentDraft.Invalid(ContentProblem.TOO_LARGE)
            ContentDraft.Ready(listOf(textRecord(inputs.text)), 0)
        }
        ContentKind.WIFI -> wifiDraft(inputs)
        ContentKind.CONTACT -> contactDraft(inputs)
    }
    if (built !is ContentDraft.Ready) return built
    val size = validateNdefRecords(built.records)
    return if (size > NDEF_MESSAGE_MAX_BYTES) ContentDraft.Invalid(ContentProblem.TOO_LARGE) else built.copy(sizeBytes = size)
}

/** 密码留空就是没有密码的网络。 */
private fun wifiDraft(inputs: ContentInputs): ContentDraft {
    val ssid = inputs.ssid
    val password = inputs.password
    val open = password.isEmpty()
    if (ssid.isEmpty() && open) return ContentDraft.Empty
    if (ssid.isEmpty()) return ContentDraft.Invalid(ContentProblem.SSID_MISSING)
    if (ssid.length > SSID_MAX_BYTES || ssid.toByteArray(Charsets.UTF_8).size > SSID_MAX_BYTES) return ContentDraft.Invalid(ContentProblem.SSID_TOO_LONG)
    if (!open) {
        if (password.any { it.code !in 0x20..0x7E }) return ContentDraft.Invalid(ContentProblem.PASSWORD_CHARS)
        if (password.length !in PASSWORD_MIN..PASSWORD_MAX) return ContentDraft.Invalid(ContentProblem.PASSWORD_LENGTH)
    }
    val record = NdefRecordData(2, WSC_MIME.toByteArray(Charsets.US_ASCII), byteArrayOf(), wifiPayload(ssid, password, open))
    return ContentDraft.Ready(listOf(record), 0)
}

/**
 * Wi-Fi 简易配置（WSC）的凭据载荷：属性都是 2 字节编号 + 2 字节长度 + 值（大端）。
 * 凭据里依次是网络序号、SSID、认证方式、加密方式、密钥、MAC（全 FF），后面跟一个表明 WSC 2.0 的厂商扩展。
 */
fun wifiPayload(ssid: String, password: String, open: Boolean): ByteArray {
    val credential = ByteArrayOutputStream().apply {
        attribute(0x1026, byteArrayOf(0x01))
        attribute(0x1045, ssid.toByteArray(Charsets.UTF_8))
        attribute(0x1003, if (open) byteArrayOf(0x00, 0x01) else byteArrayOf(0x00, 0x20))
        attribute(0x100F, if (open) byteArrayOf(0x00, 0x01) else byteArrayOf(0x00, 0x08))
        attribute(0x1027, if (open) byteArrayOf() else password.toByteArray(Charsets.US_ASCII))
        attribute(0x1020, ByteArray(6) { 0xFF.toByte() })
    }.toByteArray()
    return ByteArrayOutputStream().apply {
        attribute(0x100E, credential)
        attribute(0x1049, byteArrayOf(0x00, 0x37, 0x2A, 0x00, 0x01, 0x20))
    }.toByteArray()
}

/** 从 Wi-Fi 凭据里找网络名称；格式不对时为 null。密码不取出来，页面上不显示。 */
fun wifiSsid(payload: ByteArray): String? = wscAttribute(payload, 0x100E)?.let { wscAttribute(it, 0x1045) }
    ?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }

private fun wscAttribute(bytes: ByteArray, id: Int): ByteArray? {
    fun short(at: Int) = (bytes[at].toInt() and 0xff shl 8) or (bytes[at + 1].toInt() and 0xff)
    var at = 0
    while (at + 4 <= bytes.size) {
        val end = at + 4 + short(at + 2)
        if (end > bytes.size) return null
        if (short(at) == id) return bytes.copyOfRange(at + 4, end)
        at = end
    }
    return null
}

private fun ByteArrayOutputStream.attribute(id: Int, value: ByteArray) {
    write(id ushr 8)
    write(id and 0xFF)
    write(value.size ushr 8)
    write(value.size and 0xFF)
    write(value)
}

private fun contactDraft(inputs: ContentInputs): ContentDraft {
    val name = inputs.name.trim()
    val phone = inputs.phone.trim()
    val email = inputs.email.trim()
    if (name.isEmpty() && phone.isEmpty() && email.isEmpty()) return ContentDraft.Empty
    if (name.isEmpty()) return ContentDraft.Invalid(ContentProblem.NAME_MISSING)
    if (phone.isEmpty() && email.isEmpty()) return ContentDraft.Invalid(ContentProblem.CONTACT_MISSING)
    if (name.length > NDEF_MESSAGE_MAX_BYTES || phone.length > NDEF_MESSAGE_MAX_BYTES || email.length > NDEF_MESSAGE_MAX_BYTES) {
        return ContentDraft.Invalid(ContentProblem.TOO_LARGE)
    }
    val record = NdefRecordData(
        2,
        VCARD_MIME.toByteArray(Charsets.US_ASCII),
        byteArrayOf(),
        vcard(name, phone, email).toByteArray(Charsets.UTF_8),
    )
    return ContentDraft.Ready(listOf(record), 0)
}

/** vCard 3.0 名片。空的电话、邮箱不写那一行。 */
fun vcard(name: String, phone: String, email: String): String = buildString {
    append("BEGIN:VCARD\r\nVERSION:3.0\r\n")
    val escapedName = vcardEscape(name)
    append("FN:").append(escapedName).append("\r\n")
    append("N:").append(escapedName).append(";;;;\r\n")
    if (phone.isNotEmpty()) append("TEL:").append(vcardEscape(phone)).append("\r\n")
    if (email.isNotEmpty()) append("EMAIL:").append(vcardEscape(email)).append("\r\n")
    append("END:VCARD\r\n")
}

/** vCard 值里的反斜杠、逗号、分号、换行要转义。 */
fun vcardEscape(value: String): String = buildString {
    var i = 0
    while (i < value.length) {
        when (val c = value[i]) {
            '\\' -> append("\\\\")
            ',' -> append("\\,")
            ';' -> append("\\;")
            '\r' -> {
                append("\\n")
                if (i + 1 < value.length && value[i + 1] == '\n') i++
            }
            '\n' -> append("\\n")
            else -> append(c)
        }
        i++
    }
}

/** 名片里的姓名、电话、邮箱，一样一行；一样都没有时为 null。 */
fun contactLines(vcard: String): String? = vcard.lines().mapNotNull { line ->
    val name = line.substringBefore(':').substringBefore(';').uppercase(Locale.ROOT)
    if (name == "FN" || name == "TEL" || name == "EMAIL") vcardUnescape(line.substringAfter(':', "")).trim() else null
}.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }?.joinToString("\n")

private fun vcardUnescape(value: String): String =
    ESCAPED.replace(value) { if (it.groupValues[1].lowercase(Locale.ROOT) == "n") " " else it.groupValues[1] }

private val ESCAPED = Regex("""\\(.)""")

/** 要模拟的 NDEF 文件：两字节大端长度 + NDEF 消息。 */
fun ndefFile(records: List<NdefRecordData>): ByteArray = encodeNdefFile(records)

/** 被读次数变化时的触感：多了一次出「确认」（对方读完了，可以拿开）；清零、不变不出。 */
fun readHaptic(from: Int, to: Int): HapticKind? = if (to > from) HapticKind.CONFIRM else null
