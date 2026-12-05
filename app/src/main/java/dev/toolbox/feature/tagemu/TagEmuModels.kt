package dev.toolbox.feature.tagemu

import dev.toolbox.core.nfc.NdefRecordData
import dev.toolbox.core.nfc.NfcAvailability
import dev.toolbox.core.nfc.encodeNdefMessage
import dev.toolbox.core.nfc.hce.NDEF_MESSAGE_MAX_BYTES
import dev.toolbox.core.nfc.textRecord
import dev.toolbox.core.nfc.uriRecord
import dev.toolbox.feature.nfc.normalizeUri
import dev.toolbox.ui.haptics.HapticKind
import java.io.ByteArrayOutputStream

/** 要模拟的内容种类，顺序就是页面上选项的顺序。 */
enum class EmuKind { URI, TEXT, WIFI, CONTACT }

/** Wi-Fi 的加密方式，顺序就是页面上选项的顺序。 */
enum class WifiSecurity { WPA2, OPEN }

/** 页面上的输入框。 */
enum class EmuInput { URI, TEXT, SSID, PASSWORD, NAME, PHONE, EMAIL }

/**
 * 输入框里的内容。只在 ViewModel 的内存里，不进页面保存状态（Wi-Fi 密码尤其不能落盘）。
 */
data class EmuInputs(
    val uri: String = "",
    val text: String = "",
    val ssid: String = "",
    val password: String = "",
    val security: WifiSecurity = WifiSecurity.WPA2,
    val name: String = "",
    val phone: String = "",
    val email: String = "",
) {
    operator fun get(input: EmuInput): String = when (input) {
        EmuInput.URI -> uri
        EmuInput.TEXT -> text
        EmuInput.SSID -> ssid
        EmuInput.PASSWORD -> password
        EmuInput.NAME -> name
        EmuInput.PHONE -> phone
        EmuInput.EMAIL -> email
    }

    fun with(input: EmuInput, value: String): EmuInputs = when (input) {
        EmuInput.URI -> copy(uri = value)
        EmuInput.TEXT -> copy(text = value)
        EmuInput.SSID -> copy(ssid = value)
        EmuInput.PASSWORD -> copy(password = value)
        EmuInput.NAME -> copy(name = value)
        EmuInput.PHONE -> copy(phone = value)
        EmuInput.EMAIL -> copy(email = value)
    }
}

/** 内容为什么不能模拟。页面按它取文案。 */
enum class EmuProblem {
    BAD_URI,
    SSID_MISSING,
    SSID_TOO_LONG,
    PASSWORD_LENGTH,
    PASSWORD_CHARS,
    NAME_MISSING,
    CONTACT_MISSING,
    TOO_LARGE,
}

/** 输入框里的内容能不能模拟。 */
sealed interface EmuDraft {
    data object Empty : EmuDraft
    data class Invalid(val problem: EmuProblem) : EmuDraft

    /** [sizeBytes] 是 NDEF 消息的字节数；[summary] 是网址补全后的样子，其余种类为 null。 */
    data class Ready(val records: List<NdefRecordData>, val sizeBytes: Int, val summary: String?) : EmuDraft
}

/** 这台手机能不能模拟标签。 */
enum class EmuAvailability { NO_NFC, NO_HCE, DISABLED, READY }

fun emuAvailability(nfc: NfcAvailability, supportsHce: Boolean): EmuAvailability = when {
    nfc == NfcAvailability.UNSUPPORTED -> EmuAvailability.NO_NFC
    !supportsHce -> EmuAvailability.NO_HCE
    nfc == NfcAvailability.DISABLED -> EmuAvailability.DISABLED
    else -> EmuAvailability.READY
}

/**
 * 标签模拟页的界面状态（纯数据）。
 *
 * @property emulating 用户点了开始、还没停（真正应答还要页面在前台、NFC 已开）。
 * @property preferred 这次开始后系统是否接受了「前台优先」；还没试过时为 null。
 * @property reads 这次开始以来被读完的次数。
 */
data class TagEmuUiState(
    val kind: EmuKind = EmuKind.URI,
    val inputs: EmuInputs = EmuInputs(),
    val draft: EmuDraft = EmuDraft.Empty,
    val emulating: Boolean = false,
    val preferred: Boolean? = null,
    val reads: Int = 0,
) {
    /** 主按钮能不能点：模拟中总能停；没开始时内容要合法。 */
    val canToggle: Boolean get() = emulating || draft is EmuDraft.Ready
}

// ── 内容 → NDEF ──

private const val WSC_MIME = "application/vnd.wfa.wsc"
private const val VCARD_MIME = "text/vcard"

private const val SSID_MAX_BYTES = 32
private const val PASSWORD_MIN = 8
private const val PASSWORD_MAX = 63

/** 输入框的内容 → 能不能模拟、要发出的记录、消息大小。 */
fun emuDraft(kind: EmuKind, inputs: EmuInputs): EmuDraft {
    val built: EmuDraft = when (kind) {
        EmuKind.URI -> {
            val uri = normalizeUri(inputs.uri) ?: return EmuDraft.Empty
            try {
                EmuDraft.Ready(listOf(uriRecord(uri)), 0, uri)
            } catch (_: IllegalArgumentException) {
                EmuDraft.Invalid(EmuProblem.BAD_URI)
            }
        }
        EmuKind.TEXT -> {
            if (inputs.text.isBlank()) return EmuDraft.Empty
            EmuDraft.Ready(listOf(textRecord(inputs.text)), 0, null)
        }
        EmuKind.WIFI -> wifiDraft(inputs)
        EmuKind.CONTACT -> contactDraft(inputs)
    }
    if (built !is EmuDraft.Ready) return built
    val size = encodeNdefMessage(built.records).size
    return if (size > NDEF_MESSAGE_MAX_BYTES) EmuDraft.Invalid(EmuProblem.TOO_LARGE) else built.copy(sizeBytes = size)
}

private fun wifiDraft(inputs: EmuInputs): EmuDraft {
    val ssid = inputs.ssid
    val open = inputs.security == WifiSecurity.OPEN
    val password = if (open) "" else inputs.password
    if (ssid.isEmpty() && password.isEmpty()) return EmuDraft.Empty
    if (ssid.isEmpty()) return EmuDraft.Invalid(EmuProblem.SSID_MISSING)
    if (ssid.toByteArray(Charsets.UTF_8).size > SSID_MAX_BYTES) return EmuDraft.Invalid(EmuProblem.SSID_TOO_LONG)
    if (!open) {
        if (password.any { it.code !in 0x20..0x7E }) return EmuDraft.Invalid(EmuProblem.PASSWORD_CHARS)
        if (password.length !in PASSWORD_MIN..PASSWORD_MAX) return EmuDraft.Invalid(EmuProblem.PASSWORD_LENGTH)
    }
    val record = NdefRecordData(2, WSC_MIME.toByteArray(Charsets.US_ASCII), byteArrayOf(), wifiPayload(ssid, password, open))
    return EmuDraft.Ready(listOf(record), 0, null)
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

private fun ByteArrayOutputStream.attribute(id: Int, value: ByteArray) {
    write(id ushr 8)
    write(id and 0xFF)
    write(value.size ushr 8)
    write(value.size and 0xFF)
    write(value)
}

private fun contactDraft(inputs: EmuInputs): EmuDraft {
    val name = inputs.name.trim()
    val phone = inputs.phone.trim()
    val email = inputs.email.trim()
    if (name.isEmpty() && phone.isEmpty() && email.isEmpty()) return EmuDraft.Empty
    if (name.isEmpty()) return EmuDraft.Invalid(EmuProblem.NAME_MISSING)
    if (phone.isEmpty() && email.isEmpty()) return EmuDraft.Invalid(EmuProblem.CONTACT_MISSING)
    val record = NdefRecordData(
        2,
        VCARD_MIME.toByteArray(Charsets.US_ASCII),
        byteArrayOf(),
        vcard(name, phone, email).toByteArray(Charsets.UTF_8),
    )
    return EmuDraft.Ready(listOf(record), 0, null)
}

/** vCard 3.0 名片。空的电话、邮箱不写那一行。 */
fun vcard(name: String, phone: String, email: String): String = buildString {
    append("BEGIN:VCARD\r\nVERSION:3.0\r\n")
    append("FN:").append(vcardEscape(name)).append("\r\n")
    append("N:").append(vcardEscape(name)).append(";;;;\r\n")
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

/** 要模拟的 NDEF 文件：两字节大端长度 + NDEF 消息。 */
fun ndefFile(records: List<NdefRecordData>): ByteArray {
    val message = encodeNdefMessage(records)
    return byteArrayOf((message.size ushr 8).toByte(), message.size.toByte()) + message
}

/** 被读次数变化时的触感：多了一次出「确认」（对方读完了，可以拿开）；清零、不变不出。 */
fun readHaptic(from: Int, to: Int): HapticKind? = if (to > from) HapticKind.CONFIRM else null
