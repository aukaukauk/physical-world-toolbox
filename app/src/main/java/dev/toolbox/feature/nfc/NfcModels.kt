package dev.toolbox.feature.nfc

import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.nfc.ChipInspection
import dev.toolbox.core.nfc.MifareClassicInfo
import dev.toolbox.core.nfc.NdefContent
import dev.toolbox.core.nfc.NdefRecordData
import dev.toolbox.core.nfc.NdefWriteResult
import dev.toolbox.core.nfc.NfcAvailability
import dev.toolbox.core.nfc.NfcTagSummary
import dev.toolbox.core.nfc.PageDump
import dev.toolbox.core.nfc.PageRole
import dev.toolbox.core.nfc.Protection
import dev.toolbox.core.nfc.SignatureCheck
import dev.toolbox.core.nfc.TYPE2_PAGE_BYTES
import dev.toolbox.core.nfc.Type2Chip
import dev.toolbox.core.nfc.ULTRALIGHT_C_KEY_PAGES
import dev.toolbox.core.nfc.pageRole
import dev.toolbox.core.nfc.decode
import dev.toolbox.core.nfc.encodeNdefMessage
import dev.toolbox.core.nfc.textRecord
import dev.toolbox.core.nfc.transit.OPAL_WEEKLY_TRIPS_CAP
import dev.toolbox.core.nfc.transit.TransitCard
import dev.toolbox.core.nfc.transit.TransitCurrency
import dev.toolbox.core.nfc.transit.TransitFact
import dev.toolbox.core.nfc.transit.TransitFactKey
import dev.toolbox.core.nfc.transit.TransitFactValue
import dev.toolbox.core.nfc.transit.TransitField
import dev.toolbox.core.nfc.transit.TransitGap
import dev.toolbox.core.nfc.transit.TransitPart
import dev.toolbox.core.nfc.transit.TransitScheme
import dev.toolbox.core.nfc.transit.TransitTransaction
import dev.toolbox.core.nfc.transit.TransitYearlessTime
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

    /** 读卡模式要不要跳过系统的 NDEF 探测：交通卡页签用不到 NDEF，省掉贴卡后的那几次来回。 */
    val skipsNdefCheck: Boolean
        get() = mode == NfcMode.TRANSIT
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
        // 读到的卡哪怕不全也不振：页面上有东西可看，缺的部分写明了原因。几个应用一个都没读成时没有可看的，照样「拒绝」
        null, is TransitOutcome.Cards -> null
        else -> HapticKind.REJECT
    }
}

/** 一次读取的结果。 */
sealed interface ReadOutcome {
    /** [chip] 是芯片体检的结果，摘要先上屏时为 null，体检做完（且有可显示的内容）再补上。 */
    data class Read(val facts: TagFacts, val chip: ChipFacts? = null) : ReadOutcome
    data object Failed : ReadOutcome
}

/** 一次写入的结果。[verified] 只在写成功后有意义：true 读回一致，false 不一致，null 没能读回。 */
data class WriteOutcome(val result: NdefWriteResult, val verified: Boolean? = null)

/** 一次交通卡读取的结果。卡号等只放在内存里的界面状态中，不保存、不写日志。 */
sealed interface TransitOutcome {
    /** 读到了，至少一张；一张卡上有几个交通应用就有几张。 */
    data class Cards(val cards: List<TransitCard>) : TransitOutcome

    /** 一张卡上认出了几个交通应用，一个都没读成：每个各一张，各处写「—」，缺口说明原因。 */
    data class Unread(val cards: List<TransitCard>) : TransitOutcome
    data object NotTransit : TransitOutcome

    /** 卡的射频技术这里读不了。 */
    data object NoTech : TransitOutcome
    data object ConnectFailed : TransitOutcome

    /** 还没读到能显示的东西卡就被拿开了；[scheme] 是已经认出的卡种。 */
    data class Interrupted(val scheme: TransitScheme?) : TransitOutcome

    /** 认出来了，关键一步被拒绝或格式不对。 */
    data class Failed(val scheme: TransitScheme, val gap: TransitGap) : TransitOutcome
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

/** 交通卡页签的结果区该画什么。[UNREAD] 是几个应用一个都没读成，逐个列出各自的原因。 */
enum class TransitPhase { PAUSED, WAITING, READING, CARD, CARD_PARTIAL, NOT_TRANSIT, NO_TECH, NO_CONNECTION, INTERRUPTED, FAILED, UNREAD }

fun NfcUiState.transitPhase(): TransitPhase = when {
    busy == NfcMode.TRANSIT -> TransitPhase.READING
    else -> when (val t = transit) {
        null -> if (listening) TransitPhase.WAITING else TransitPhase.PAUSED
        is TransitOutcome.Cards -> if (t.cards.any { it.gaps.isNotEmpty() }) TransitPhase.CARD_PARTIAL else TransitPhase.CARD
        TransitOutcome.NotTransit -> TransitPhase.NOT_TRANSIT
        TransitOutcome.NoTech -> TransitPhase.NO_TECH
        TransitOutcome.ConnectFailed -> TransitPhase.NO_CONNECTION
        is TransitOutcome.Interrupted -> TransitPhase.INTERRUPTED
        is TransitOutcome.Failed -> TransitPhase.FAILED
        is TransitOutcome.Unread -> TransitPhase.UNREAD
    }
}

/** 结果区要逐张画的卡：读到了的，或者几个应用都没读成的；别的结果只有一句话，为 null。 */
fun TransitOutcome.listedCards(): List<TransitCard>? = when (this) {
    is TransitOutcome.Cards -> cards
    is TransitOutcome.Unread -> cards
    else -> null
}

/**
 * 逐张画的卡上面那句话（[text] 代入张数）。[failure] 为 true 时这句本身就是读卡结果（一个都没读成），
 * 要和只认出一个、没读成时一样放进「交通卡」卡片、用正文色，不能当成一条「用法」说明。
 */
data class TransitListNote(@StringRes val text: Int, val failure: Boolean)

/**
 * 逐张画的卡上面那句话用哪一句；只有一张卡时不要，为 null。
 * 两个应用是不是同一个钱包还没有定论，两句都只说认出了几个、分开列出，不说余额怎么算。
 */
fun TransitOutcome.listNote(): TransitListNote? = when (this) {
    is TransitOutcome.Cards -> TransitListNote(R.string.nfc_transit_multi, failure = false).takeIf { cards.size > 1 }
    is TransitOutcome.Unread -> TransitListNote(R.string.nfc_transit_multi_unread, failure = true)
    else -> null
}

/**
 * 失败时能不能说「认出了这张卡」：卡在选应用这一步就没过（回了别的状态字、应答不对），
 * 其实还不知道它是不是这种卡，页面不能说认出了。
 */
fun TransitGap.cardRecognised(): Boolean = part != TransitPart.IDENTIFY

/** 最小记账单位 → 「27.55」（小数位数按 [currency]，0 位时没有小数点）；负数用「−」，不加千位分隔。 */
fun formatMoney(minor: Long, currency: TransitCurrency): String {
    val negative = minor < 0
    val abs = minor.toBigInteger().abs()
    val digits = currency.fractionDigits
    val text = if (digits == 0) {
        abs.toString()
    } else {
        val scale = 10.toBigInteger().pow(digits)
        "${abs.divide(scale)}.${abs.mod(scale).toString().padStart(digits, '0')}"
    }
    return if (negative) "$MINUS_SIGN$text" else text
}

/** 交易金额：消费「−2.00」，充值「+50.00」，其他不带符号。记录里没有金额时为 null（页面写「—」）。 */
fun formatTransactionAmount(tx: TransitTransaction, currency: TransitCurrency): String? {
    val amount = tx.amountMinor?.let { formatMoney(it, currency) } ?: return null
    return when (tx.kind) {
        TransitTransaction.Kind.PURCHASE -> "$MINUS_SIGN$amount"
        TransitTransaction.Kind.RECHARGE -> "+$amount"
        TransitTransaction.Kind.OTHER -> amount
    }
}

/** 卡号每 4 位空一格；没有卡号时为 null。 */
fun formatCardNumber(number: String?): String? = number?.chunked(4)?.joinToString(" ")

fun formatDate(date: LocalDate?): String? =
    date?.let { "%04d-%02d-%02d".format(Locale.ROOT, it.year, it.monthValue, it.dayOfMonth) }

fun formatDateTime(time: LocalDateTime?): String? = time?.let(::formatMoment)

/** 到分钟的时间：「2015-07-27 18:24」。 */
private fun formatMoment(time: LocalDateTime): String =
    "%04d-%02d-%02d %02d:%02d".format(Locale.ROOT, time.year, time.monthValue, time.dayOfMonth, time.hour, time.minute)

/** 一笔交易的时间：有时分用时分，只有日期用日期，再没有就用不带年的月日时分（「12-05 14:17」），都没有为 null。 */
fun transitWhen(tx: TransitTransaction): String? = formatDateTime(tx.time) ?: formatDate(tx.date) ?: formatYearless(tx.yearless)

private fun formatYearless(time: TransitYearlessTime?): String? =
    time?.let { "%02d-%02d %02d:%02d".format(Locale.ROOT, it.month, it.day, it.hour, it.minute) }

/** 交通卡字段卡里，卡种下面的一行。 */
sealed interface TransitRow {
    data object CardNumber : TransitRow

    /** 这种卡特有的一行。 */
    data class Fact(val fact: TransitFact) : TransitRow

    data object Validity : TransitRow
}

/**
 * 字段卡里卡种下面画哪几行，按顺序：卡号、这种卡特有的几行、有效期。
 * 卡号、有效期只画这种卡本来就有的（这次没读到也画，写「—」）；特有的行只画读到了的。
 */
fun TransitCard.fieldRows(): List<TransitRow> = buildList {
    if (TransitField.CARD_NUMBER in scheme.fields) add(TransitRow.CardNumber)
    facts.forEach { add(TransitRow.Fact(it)) }
    if (TransitField.VALIDITY in scheme.fields) add(TransitRow.Validity)
}

/** 有效期一行的值写成什么。 */
sealed interface TransitValidityText {
    /** 两个日期都有：「2024-04-18 至 2029-04-17」。 */
    data class Range(val from: String, val until: String) : TransitValidityText

    /** 只有启用日：「2024-04-18 起」。单写这一天会被当成到期日。 */
    data class Since(val from: String) : TransitValidityText

    /** 只有到期日：只写这一天。 */
    data class Until(val until: String) : TransitValidityText
}

/**
 * 有效期一行的值；两个日期都没有时为 null（页面写「—」）。
 * 有的卡读得到启用日、到期日那一栏却是全 FF 或解析不出，这时要写明是从哪天起。
 */
fun TransitCard.validityText(): TransitValidityText? {
    val from = formatDate(validFrom)
    val until = formatDate(validUntil)
    return when {
        from != null && until != null -> TransitValidityText.Range(from, until)
        from != null -> TransitValidityText.Since(from)
        until != null -> TransitValidityText.Until(until)
        else -> null
    }
}

/** 字段卡里特有的一行，值写成什么。 */
sealed interface TransitFactText {
    /** 卡里的原样内容（代码、时间），不经字符串资源。 */
    data class Raw(val text: String) : TransitFactText

    /** 一条字符串；[count] 不为 null 时代入它。 */
    data class Res(@StringRes val id: Int, val count: Int? = null) : TransitFactText

    /** 字符串数组里的第 [index] 项，文字见 [pick]。 */
    data class ArrayItem(@ArrayRes val id: Int, val index: Int) : TransitFactText
}

/** 从数组 [items] 里取第 [TransitFactText.ArrayItem.index] 项；读卡器只给有名字的序号，万一越界，照原样写出序号。 */
fun TransitFactText.ArrayItem.pick(items: Array<String>): String = items.getOrNull(index) ?: index.toString()

/**
 * 特有的一行的值怎么写：代码原样，时间到分钟；次数带「次」，开关的说法看是哪一行（自动充值「开着 / 没开」，
 * 卡状态「已冻结 / 正常」），交通方式按卡里的代码取数组里的名字。
 */
fun TransitFact.text(): TransitFactText = when (val v = value) {
    is TransitFactValue.Code -> TransitFactText.Raw(v.hex)
    is TransitFactValue.Moment -> TransitFactText.Raw(formatMoment(v.time))
    is TransitFactValue.Count -> when {
        key != TransitFactKey.WEEKLY_TRIPS -> TransitFactText.Raw(v.n.toString())
        // 卡里的数到上限就不再增加，实际可能更多
        v.n >= OPAL_WEEKLY_TRIPS_CAP -> TransitFactText.Res(R.string.nfc_transit_count_trips_max)
        else -> TransitFactText.Res(R.string.nfc_transit_count_trips, v.n)
    }
    is TransitFactValue.Flag -> when (key) {
        TransitFactKey.BLOCKED -> TransitFactText.Res(if (v.on) R.string.nfc_transit_blocked_yes else R.string.nfc_transit_blocked_no)
        else -> TransitFactText.Res(if (v.on) R.string.nfc_transit_flag_on else R.string.nfc_transit_flag_off)
    }
    is TransitFactValue.Choice -> when (key) {
        TransitFactKey.LAST_MODE -> TransitFactText.ArrayItem(R.array.nfc_transit_opal_modes, v.index)
        else -> TransitFactText.Raw(v.index.toString())
    }
}

/**
 * 「某某没读成 / 没读到」那句话里，没读成的这一部分叫什么。
 * 卡信息那一部分要和页面上的行对得上：[card] 给出时看它实际缺了哪几行，没有卡可看（整体没读成）时按这种卡本来有的行说。
 */
@StringRes
internal fun transitPartLabel(part: TransitPart, scheme: TransitScheme, card: TransitCard? = null): Int = when (part) {
    TransitPart.IDENTIFY -> R.string.nfc_transit_part_identify
    TransitPart.BALANCE -> R.string.nfc_transit_part_balance
    TransitPart.CARD_INFO -> cardInfoLabel(scheme, card)
    TransitPart.TRANSACTIONS -> R.string.nfc_transit_part_transactions
    TransitPart.EXTRA -> R.string.nfc_transit_part_extra
}

/**
 * 有「卡号」一行的卡：缺卡号说卡号，缺有效期说有效期，两样都缺说「卡号和有效期」。
 * 没有「卡号」一行的卡不提卡号，笼统说卡信息；两样都在却记了缺口时也只能笼统说。
 */
@StringRes
private fun cardInfoLabel(scheme: TransitScheme, card: TransitCard?): Int {
    if (TransitField.CARD_NUMBER !in scheme.fields) return R.string.nfc_transit_part_card_details
    val numberMissing = card?.cardNumber == null
    // 有效期一行只要有一个日期就不是「—」
    val validityMissing = TransitField.VALIDITY in scheme.fields && (card == null || card.validFrom == null && card.validUntil == null)
    return when {
        numberMissing && validityMissing -> R.string.nfc_transit_part_card_info
        numberMissing -> R.string.nfc_transit_part_card_number
        validityMissing -> R.string.nfc_transit_part_validity
        else -> R.string.nfc_transit_part_card_details
    }
}

/** 记录没读成时，记录卡顶上那句话怎么说。 */
enum class TransitTxNote {
    /** 余额没读成，读卡器就没有去读记录：说记录没有接着读。 */
    SKIPPED,

    /** 余额没读成，记录自己也没读到一条：照实说记录没读到、为什么，不说「余额不受影响」。 */
    UNREAD,

    /** 记录没读全：下面是出错前读到的几条，余额不受影响。 */
    PARTIAL,
}

/**
 * 记录卡顶上的说明；记录没有缺口时为 null。记录是不是因为余额没读成才没去读，以读卡器记的为准（[TransitGap.skipped]），
 * 不按缺口的样子猜：有的卡余额没读成时照样读记录，记录被拒绝或到点没读和「没有接着读」长得一样。
 * 余额只是数不合常理时记录照常读过，照旧说没读全。
 */
internal fun TransitCard.transactionsNote(): TransitTxNote? {
    val transactionsGap = gaps.firstOrNull { it.part == TransitPart.TRANSACTIONS } ?: return null
    val balanceGap = gaps.firstOrNull { it.part == TransitPart.BALANCE }
    val nothingRead = balanceGap != null &&
        balanceGap.cause != TransitGap.Cause.IMPLAUSIBLE &&
        balanceMinor == null &&
        transactionsGap.read == 0 &&
        transactions.isEmpty()
    return when {
        !nothingRead -> TransitTxNote.PARTIAL
        transactionsGap.skipped -> TransitTxNote.SKIPPED
        else -> TransitTxNote.UNREAD
    }
}

// ── 芯片体检 ──

/** 计数器一行。 */
sealed interface CounterFact {
    /** NTAG21x 的读计数（含这一次）。 */
    data class Reads(val count: Int) : CounterFact

    /** NTAG21x 的读计数没开。 */
    data object Disabled : CounterFact

    /** NTAG21x 回 NAK 且配置页读不到，或标签移开了。 */
    data object Unreadable : CounterFact

    /** Ultralight EV1 的三个单向计数器，没读到的是 null。 */
    data class Ev1(val values: List<Int?>) : CounterFact
}

/**
 * 内存的一行：[page] 两位十六进制页号；[hex] 四个字节（读不出为 null）；[ascii] 可见字符，其余写「.」；
 * [role] 这一页的作用，用户数据页为 null。
 */
data class DumpLine(val page: String, val hex: String?, val ascii: String?, val role: PageRole?)

/**
 * 「内存」卡片的数据。[firstUnreadable] 是从哪一页起读不出（两位十六进制），[hasPasswordPages] 读到了密码页
 * （按芯片规定总读成 00，要提醒）。
 */
data class MemoryFacts(
    val lines: List<DumpLine>,
    val firstUnreadable: String?,
    val hasPasswordPages: Boolean,
) {
    val pages: Int get() = lines.size
    val bytes: Int get() = lines.size * TYPE2_PAGE_BYTES
}

/** FeliCa 的系统码（「0003、FE00」用的四位十六进制）和 PMm（十六进制，空格分隔）。 */
data class FelicaFacts(val systemCodes: List<String>, val pmm: String?)

/**
 * 芯片体检的显示数据。null 的项不显示；Type 2 标签用前五项，FeliCa 只用 [felica]。
 *
 * @property lockBytes 第 2 页的后两个字节（静态锁定位），原样显示。
 * @property locked 静态锁定位里有页被锁成只读（只看锁页的位，不看冻结锁定位本身的那三位）。
 */
data class ChipFacts(
    val signature: SignatureCheck?,
    val counter: CounterFact?,
    val protection: Protection?,
    val lockBytes: String?,
    val locked: Boolean?,
    val memory: MemoryFacts?,
    val felica: FelicaFacts?,
) {
    /** 「芯片体检」卡片有没有可显示的行。 */
    val hasCheckRows: Boolean
        get() = signature != null || counter != null || protection != null || lockBytes != null || felica != null
}

/** 体检结果 → 显示数据；没有任何可显示的内容时为 null（页面和没做体检一样）。 */
fun chipFacts(inspection: ChipInspection): ChipFacts? {
    val felica = inspection.felica?.let { info ->
        FelicaFacts(
            systemCodes = info.systemCodes.map { "%04X".format(Locale.ROOT, it) },
            pmm = info.pmm?.let { hexPreview(it) },
        )
    }
    val chip = inspection.chip
    val counters = inspection.counters
    val counter = when {
        inspection.counterDisabled -> CounterFact.Disabled
        counters == null -> null
        chip?.isNtag == true -> counters.firstOrNull()?.let { CounterFact.Reads(it) } ?: CounterFact.Unreadable
        chip?.isEv1 == true -> CounterFact.Ev1(counters)
        else -> null
    }
    val lockPage = inspection.dump?.pages?.getOrNull(2)
    val memory = inspection.dump?.let { dump ->
        if (dump.readPages == 0) return@let null
        val lines = dumpLines(chip, dump)
        MemoryFacts(
            lines = lines,
            firstUnreadable = dump.firstUnreadable?.let(::pageHex),
            hasPasswordPages = lines.any { it.hex != null && (it.role == PageRole.PASSWORD || it.role == PageRole.PASSWORD_ACK) },
        )
    }
    val facts = ChipFacts(
        signature = inspection.signature,
        counter = counter,
        protection = inspection.protection,
        lockBytes = lockPage?.copyOfRange(2, 4)?.let { hexPreview(it) },
        locked = lockPage?.let { it[2].toInt() and STATIC_PAGE_LOCK_BITS != 0 || it[3].toInt() != 0 },
        memory = memory,
        felica = felica,
    )
    return facts.takeIf { it.hasCheckRows || it.memory != null }
}

/** 第 2 页第 3 个字节里锁第 3–7 页的位；低 3 位冻结的是锁定位本身。 */
private const val STATIC_PAGE_LOCK_BITS = 0xF8

/** 内存逐页的行；Ultralight C 的 4 个密钥页读不出，接在后面标出来。 */
fun dumpLines(chip: Type2Chip?, dump: PageDump): List<DumpLine> {
    val read = dump.pages.mapIndexed { index, page ->
        DumpLine(
            page = pageHex(index),
            hex = page?.let { hexPreview(it) },
            ascii = page?.let(::asciiOf),
            role = pageRole(chip, index),
        )
    }
    if (chip != Type2Chip.ULTRALIGHT_C || dump.totalPages != ULTRALIGHT_C_KEY_PAGES.first) return read
    return read + ULTRALIGHT_C_KEY_PAGES.map { DumpLine(pageHex(it), hex = null, ascii = null, role = PageRole.KEY) }
}

/** 内存转储里列与列之间空两格。 */
private const val DUMP_COLUMN_GAP = "  "

/** 内存转储的一行：页号、四个字节（读不出时换成 [unreadable]）、ASCII、作用说明 [role]，读不出的页没有 ASCII 列。 */
fun dumpRowText(line: DumpLine, unreadable: String, role: String?): String =
    listOfNotNull(line.page, line.hex ?: unreadable, line.ascii, role).joinToString(DUMP_COLUMN_GAP)

/** 页号连同后面的列间空格，每页都一样，后面就是字节那一列。 */
const val DUMP_PAGE_PREFIX = "00$DUMP_COLUMN_GAP"

/** 读得出的页上作用说明前面那一段（页号、字节、ASCII 和列间空格）。每页字数一样，等宽字体下量它就是作用说明那一列的起点。 */
val DUMP_ROLE_PREFIX: String = dumpRowText(DumpLine("00", "00 00 00 00", "....", null), unreadable = "", role = "")

/** 缩进以后一行至少还要放得下几个字（em）：最短的作用说明「配置」「密码」是两个字。 */
private const val DUMP_MIN_REST_EM = 2f

/**
 * 内存转储续行的悬挂缩进，单位是字号的倍数（em）。[rolePrefix]、[pagePrefix] 是 [DUMP_ROLE_PREFIX]、[DUMP_PAGE_PREFIX]
 * 量出来的宽度，[fontSize] 是字号，[width] 是可用宽度，单位都相同。
 * 作用说明放不下折行时，续行缩进到作用说明那一列；那一列放不下两个字（字号更大）时退到字节那一列。
 * 两种都让续行不从页号那一列开始、看着像多出来一页。连字节那一列也放不下两个字时返回 0。
 */
fun dumpRestIndentEm(rolePrefix: Float, pagePrefix: Float, fontSize: Float, width: Float): Float {
    if (fontSize <= 0f) return 0f
    val prefix = listOf(rolePrefix, pagePrefix).firstOrNull { it + DUMP_MIN_REST_EM * fontSize <= width } ?: return 0f
    return prefix / fontSize
}

/** 页号写成两位十六进制。 */
fun pageHex(page: Int): String = "%02X".format(Locale.ROOT, page)

private fun asciiOf(bytes: ByteArray): String = buildString {
    for (b in bytes) {
        val c = b.toInt() and 0xff
        append(if (c in 0x20..0x7e) c.toChar() else '.')
    }
}
