package dev.toolbox.feature.nfc

import dev.toolbox.core.nfc.MifareClassicInfo
import dev.toolbox.core.nfc.NdefContent
import dev.toolbox.core.nfc.NdefRecordData
import dev.toolbox.core.nfc.NdefWriteResult
import dev.toolbox.core.nfc.NfcAvailability
import dev.toolbox.core.nfc.NfcTagSummary
import dev.toolbox.core.nfc.decode
import dev.toolbox.core.nfc.encodeNdefMessage
import dev.toolbox.core.nfc.textRecord
import dev.toolbox.core.nfc.transit.TransitCard
import dev.toolbox.core.nfc.transit.TransitTransaction
import dev.toolbox.core.nfc.uriRecord
import dev.toolbox.ui.haptics.HapticKind
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

/** 页面上的三个页签。 */
enum class NfcMode { READ, WRITE, TRANSIT }

/** 写入的内容类型。 */
enum class WriteKind { TEXT, URI }

/**
 * NFC 页的界面状态（纯数据）。
 *
 * @property listening 读取、交通卡页签是否在等标签（用户可以暂停）。写入页签只看 [writeArmed]。
 * @property busy 正在处理一张卡时是哪个页签发起的；一次只处理一张。
 * @property unarmedTap 写入页签还没点「写入标签」时贴了卡。
 * @property lastCapacity 上次读到的 NDEF 标签容量，写入前提示内容会不会太大。
 */
data class NfcUiState(
    val availability: NfcAvailability = NfcAvailability.READY,
    val mode: NfcMode = NfcMode.READ,
    val listening: Boolean = true,
    val busy: NfcMode? = null,
    val read: ReadOutcome? = null,
    val writeKind: WriteKind = WriteKind.TEXT,
    val textInput: String = "",
    val uriInput: String = "",
    val draft: WriteDraft = WriteDraft.Empty,
    val writeArmed: Boolean = false,
    val unarmedTap: Boolean = false,
    val write: WriteOutcome? = null,
    val transit: TransitOutcome? = null,
    val lastCapacity: Int? = null,
) {
    /** 读卡模式要不要开着（还要页面在前台、NFC 已开）。 */
    val readerWanted: Boolean
        get() = if (mode == NfcMode.WRITE) true else listening
}

/**
 * 一张卡处理完时出哪种触感，[finished] 是发起这次处理的页签。贴上标签的那一下系统自己会振，所以读出来了不再出；
 * 没读出来、没写成出「拒绝」，写成了出「确认」（可以拿开了）。写进去但读回来不一致也算没写成。
 */
fun NfcUiState.outcomeHaptic(finished: NfcMode): HapticKind? = when (finished) {
    NfcMode.READ -> if (read == ReadOutcome.Failed) HapticKind.REJECT else null
    NfcMode.WRITE -> write?.let {
        if (it.result == NdefWriteResult.Written && it.verified != false) HapticKind.CONFIRM else HapticKind.REJECT
    }
    NfcMode.TRANSIT -> when (transit) {
        null, is TransitOutcome.Card -> null
        else -> HapticKind.REJECT
    }
}

/** 一次读取的结果。 */
sealed interface ReadOutcome {
    data class Read(val facts: TagFacts) : ReadOutcome
    data object Failed : ReadOutcome
}

/** 一次写入的结果。[verified] 只在写成功后有意义：true 读回一致，false 不一致，null 没能读回。 */
data class WriteOutcome(val result: NdefWriteResult, val verified: Boolean? = null)

/** 一次交通卡读取的结果。卡号等只放在内存里的界面状态中，不保存、不写日志。 */
sealed interface TransitOutcome {
    data class Card(val card: TransitCard) : TransitOutcome
    data object NotTransit : TransitOutcome
    data object NoIsoDep : TransitOutcome
    data object ConnectFailed : TransitOutcome
    data class Failed(val reason: String) : TransitOutcome
}

/** 写入框里的内容是否能写。 */
sealed interface WriteDraft {
    data object Empty : WriteDraft
    data object InvalidUri : WriteDraft
    data class Ready(val records: List<NdefRecordData>, val sizeBytes: Int, val normalized: String) : WriteDraft
}

// ── 标签摘要 → 界面数据 ──

/** 记录的内容类型，界面据此选标题。 */
enum class RecordKind { TEXT, URI, SMART_POSTER, MIME, ANDROID_APP, EXTERNAL, UNKNOWN, EMPTY }

/**
 * NDEF 记录的一行展示。[detail] 是标题旁的补充（语言、MIME 类型、外部类型名、TNF），
 * [body] 是内容；[hex] 为 true 时 body 是十六进制字节。
 */
data class RecordRow(val kind: RecordKind, val detail: String?, val body: String, val hex: Boolean)

/** 标签摘要的显示数据。null 表示没有这一项（界面不显示或写「—」）。 */
data class TagFacts(
    val typeLabel: String,
    val uid: String,
    val techs: List<String>,
    val atqaSak: String?,
    val maxTransceive: Int?,
    val classic: MifareClassicInfo?,
    val versionHex: String?,
    val ndefType: String?,
    val capacity: Int?,
    val usedBytes: Int?,
    val writable: Boolean?,
    val canLock: Boolean?,
    /** null：不是 NDEF 标签，或者 NDEF 内容没读完（见 [ndefIncomplete]）。 */
    val records: List<RecordRow>?,
    val ndefIncomplete: Boolean,
    val hasIsoDep: Boolean,
)

fun tagFacts(summary: NfcTagSummary): TagFacts {
    val ndef = summary.ndef
    val message = ndef?.message
    val atqaSak = when {
        summary.atqaHex != null && summary.sakHex != null -> "${summary.atqaHex} / ${summary.sakHex}"
        else -> summary.atqaHex ?: summary.sakHex
    }
    return TagFacts(
        typeLabel = summary.typeLabel,
        uid = summary.uidHex,
        techs = summary.techs,
        atqaSak = atqaSak,
        maxTransceive = summary.maxTransceiveLength,
        classic = summary.mifareClassic,
        versionHex = summary.ultralight?.versionHex?.chunked(2)?.joinToString(" "),
        ndefType = ndef?.type?.let(::ndefTypeLabel),
        capacity = ndef?.maxSize?.takeIf { it > 0 },
        usedBytes = message?.let(::messageSize),
        writable = ndef?.isWritable,
        canLock = ndef?.canMakeReadOnly,
        records = message?.let(::recordRows),
        ndefIncomplete = ndef != null && message == null,
        hasIsoDep = "IsoDep" in summary.techs,
    )
}

/** 当前消息编码后的字节数；空消息为 0。记录不合规时为 null。 */
internal fun messageSize(records: List<NdefRecordData>): Int? = when {
    records.isEmpty() -> 0
    else -> try {
        encodeNdefMessage(records).size
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** Android 的 Ndef.getType() 字符串 → 简短的名称。不认识的原样返回。 */
internal fun ndefTypeLabel(type: String): String = when (type) {
    "org.nfcforum.ndef.type1" -> "NFC Forum Type 1"
    "org.nfcforum.ndef.type2" -> "NFC Forum Type 2"
    "org.nfcforum.ndef.type3" -> "NFC Forum Type 3"
    "org.nfcforum.ndef.type4" -> "NFC Forum Type 4"
    "com.nxp.ndef.mifareclassic" -> "MIFARE Classic"
    "com.nxp.ndef.icodesli" -> "ICODE SLI"
    else -> type
}

private const val HEX_PREVIEW_BYTES = 64
private const val TEXT_PREVIEW_CHARS = 400

fun recordRows(records: List<NdefRecordData>): List<RecordRow> = records.map(::recordRow)

internal fun recordRow(record: NdefRecordData): RecordRow {
    if (record.tnf == 0) return RecordRow(RecordKind.EMPTY, null, "", hex = false)
    return when (val content = record.decode()) {
        is NdefContent.Text -> RecordRow(RecordKind.TEXT, content.language, content.text.clip(), hex = false)
        is NdefContent.Uri -> RecordRow(RecordKind.URI, null, content.uri.clip(), hex = false)
        is NdefContent.SmartPoster -> RecordRow(
            RecordKind.SMART_POSTER,
            null,
            (listOfNotNull(content.uri) + content.titles.map { it.text }).joinToString("\n").clip(),
            hex = false,
        )
        is NdefContent.Mime -> {
            val text = if (content.mimeType.isTextual()) content.payload.utf8OrNull() else null
            if (text != null) {
                RecordRow(RecordKind.MIME, content.mimeType, text.clip(), hex = false)
            } else {
                RecordRow(RecordKind.MIME, content.mimeType, hexPreview(content.payload), hex = true)
            }
        }
        is NdefContent.AndroidApp -> RecordRow(RecordKind.ANDROID_APP, null, content.packageName.clip(), hex = false)
        is NdefContent.External -> RecordRow(RecordKind.EXTERNAL, content.domainType, hexPreview(content.payload), hex = true)
        is NdefContent.Unknown -> {
            val r = content.record
            val type = if (r.type.isEmpty()) "" else " · ${hexPreview(r.type)}"
            RecordRow(RecordKind.UNKNOWN, "TNF ${r.tnf}$type", hexPreview(r.payload), hex = true)
        }
    }
}

private fun String.isTextual(): Boolean {
    val t = lowercase(Locale.ROOT)
    return t.startsWith("text/") || t == "application/json" || t.endsWith("+json") || t.endsWith("+xml") ||
        t == "application/xml"
}

private fun ByteArray.utf8OrNull(): String? = try {
    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(this)).toString()
} catch (_: CharacterCodingException) {
    null
}

private fun String.clip(max: Int = TEXT_PREVIEW_CHARS): String = if (length <= max) this else take(max) + "…"

/** 十六进制字节，空格分隔；超过 [max] 字节时截断并以「…」结尾。空数组返回空串。 */
fun hexPreview(bytes: ByteArray, max: Int = HEX_PREVIEW_BYTES): String {
    val shown = bytes.take(max).joinToString(" ") { "%02X".format(Locale.ROOT, it.toInt() and 0xff) }
    return if (bytes.size > max) "$shown …" else shown
}

// ── 写入 ──

private val SCHEME_ONLY = listOf("tel:", "mailto:", "sms:", "smsto:", "geo:", "market:", "urn:", "sip:", "sips:")

/**
 * 输入框里的网址 → 要写入的绝对 URI。没写协议时按 https:// 补上（「example.com」）；
 * 写了 `xxx://` 或电话、邮件这类无斜杠协议时原样用。空白返回 null。
 */
fun normalizeUri(input: String): String? {
    val s = input.trim()
    if (s.isEmpty()) return null
    val lower = s.lowercase(Locale.ROOT)
    return if ("://" in s || SCHEME_ONLY.any { lower.startsWith(it) }) s else "https://$s"
}

/** 写入框的内容 → 能不能写、要写的记录、编码后的字节数。 */
fun writeDraft(kind: WriteKind, input: String): WriteDraft = when (kind) {
    WriteKind.TEXT -> {
        if (input.isBlank()) {
            WriteDraft.Empty
        } else {
            val records = listOf(textRecord(input))
            WriteDraft.Ready(records, encodeNdefMessage(records).size, input)
        }
    }
    WriteKind.URI -> {
        val uri = normalizeUri(input)
        if (uri == null) {
            WriteDraft.Empty
        } else {
            try {
                val records = listOf(uriRecord(uri))
                WriteDraft.Ready(records, encodeNdefMessage(records).size, uri)
            } catch (_: IllegalArgumentException) {
                WriteDraft.InvalidUri
            }
        }
    }
}

// ── 交通卡 ──

const val MINUS_SIGN = '−'

/** 分 → 「27.55」；负数用「−」。 */
fun formatYuan(fen: Long): String {
    val negative = fen < 0
    val abs = if (negative) -(fen.toBigInteger()) else fen.toBigInteger()
    val yuan = abs.divide(100.toBigInteger())
    val cents = abs.mod(100.toBigInteger()).toInt()
    val text = "$yuan.${cents.toString().padStart(2, '0')}"
    return if (negative) "$MINUS_SIGN$text" else text
}

/** 交易金额：消费「−2.00」，充值「+50.00」，其他不带符号。 */
fun formatTransactionAmount(tx: TransitTransaction): String = when (tx.kind) {
    TransitTransaction.Kind.PURCHASE -> "$MINUS_SIGN${formatYuan(tx.amountFen)}"
    TransitTransaction.Kind.RECHARGE -> "+${formatYuan(tx.amountFen)}"
    TransitTransaction.Kind.OTHER -> formatYuan(tx.amountFen)
}

/** 卡号每 4 位空一格。 */
fun formatCardNumber(number: String): String = number.chunked(4).joinToString(" ")

fun formatDate(date: LocalDate?): String? =
    date?.let { "%04d-%02d-%02d".format(Locale.ROOT, it.year, it.monthValue, it.dayOfMonth) }

fun formatDateTime(time: LocalDateTime?): String? = time?.let {
    "%04d-%02d-%02d %02d:%02d".format(Locale.ROOT, it.year, it.monthValue, it.dayOfMonth, it.hour, it.minute)
}
