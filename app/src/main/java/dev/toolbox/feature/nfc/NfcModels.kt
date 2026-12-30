package dev.toolbox.feature.nfc

import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.nfc.ChipInspection
import dev.toolbox.core.nfc.MifareClassicInfo
import dev.toolbox.core.nfc.NdefContent
import dev.toolbox.core.nfc.NdefRecordData
import dev.toolbox.core.nfc.NdefWriteResult
import dev.toolbox.core.nfc.NfcTagSummary
import dev.toolbox.core.nfc.PageDump
import dev.toolbox.core.nfc.PageRole
import dev.toolbox.core.nfc.PasswordResult
import dev.toolbox.core.nfc.Protection
import dev.toolbox.core.nfc.SignatureCheck
import dev.toolbox.core.nfc.TYPE2_PAGE_BYTES
import dev.toolbox.core.nfc.Type2Chip
import dev.toolbox.core.nfc.ULTRALIGHT_C_KEY_PAGES
import dev.toolbox.core.nfc.appendHexByte
import dev.toolbox.core.nfc.pageRole
import dev.toolbox.core.nfc.decode
import dev.toolbox.core.nfc.validateNdefRecords
import dev.toolbox.core.nfc.transit.OPAL_WEEKLY_TRIPS_CAP
import dev.toolbox.core.nfc.transit.TransitCard
import dev.toolbox.core.nfc.transit.TransitCurrency
import dev.toolbox.core.nfc.transit.TransitFact
import dev.toolbox.core.nfc.transit.TransitFactKey
import dev.toolbox.core.nfc.transit.TransitFactValue
import dev.toolbox.core.nfc.transit.TransitField
import dev.toolbox.core.nfc.transit.TransitGap
import dev.toolbox.core.nfc.transit.TransitPart
import dev.toolbox.core.nfc.transit.TransitResult
import dev.toolbox.core.nfc.transit.TransitScheme
import dev.toolbox.core.nfc.transit.TransitTransaction
import dev.toolbox.core.nfc.transit.TransitYearlessTime
import dev.toolbox.ui.haptics.HapticKind
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale

/** 页面上的三个页签。 */
enum class NfcMode { READ, WRITE, EMULATE }

/** 要等一张卡贴上来才能做的事。[WRITE] 在写入页签里发起，其余在读取页签里发起。 */
enum class TagJob { WRITE, BANK, COPY, ERASE, LOCK, SET_PASSWORD, CLEAR_PASSWORD }

/** 正在处理的一张卡：在读还是在改。 */
enum class NfcBusy { READING, WRITING }

/**
 * 读取、写入两个页签的界面状态（纯数据）。要写的内容和模拟在 [TagContentState] 里。
 *
 * @property busy 正在处理一张卡；一次只处理一张。
 * @property armed 在等一张卡来做的事；没有时读取页签贴上就认，写入页签贴上不理。
 * @property round 每定下一件要做的事加 1。读卡模式跟着它重开一次，卡一直贴着没拿开也能马上被再发现。
 * @property done 上一件事做得怎么样；换页签、读下一张卡、开始下一件事时清掉。
 * @property lastCapacity 上次读到的 NDEF 标签容量，写入前提示内容会不会太大。
 * @property finished 处理完了几张卡，和 [haptic] 在同一次更新里写入，页面靠它出触感。
 */
data class NfcUiState(
    val mode: NfcMode = NfcMode.READ,
    val busy: NfcBusy? = null,
    val armed: TagJob? = null,
    val round: Int = 0,
    val read: ReadOutcome? = null,
    val done: JobOutcome? = null,
    val lastCapacity: Int? = null,
    val finished: Int = 0,
    val haptic: HapticKind? = null,
) {
    /** 读卡模式要不要开着（还要页面在前台、NFC 已开）。模拟时必须关掉：读卡模式会停掉卡模拟。 */
    val readerWanted: Boolean get() = mode != NfcMode.EMULATE

    /** 是不是在等一张卡贴上来。 */
    val waiting: Boolean get() = busy == null && (armed != null || mode == NfcMode.READ && read == null && done == null)
}

/** 贴上来的卡认成了什么。 */
sealed interface ReadOutcome {
    /**
     * 普通标签。[records] 是标签上的原始记录，复制到另一张时原样写过去。
     * [chip] 是芯片体检的结果，摘要先上屏时为 null，体检做完（且有可显示的内容）再补上。
     */
    data class Tag(
        val facts: TagFacts,
        val records: List<NdefRecordData> = emptyList(),
        val chip: ChipFacts? = null,
    ) : ReadOutcome

    /** 交通卡。[payment] 为 true 时这张卡同时是银行卡。 */
    data class Transit(val outcome: TransitOutcome, val payment: Boolean = false) : ReadOutcome

    /** 认出是银行卡，还没读：读一次会让卡里的交易计数加 1，等用户点了再读。 */
    data object BankFound : ReadOutcome

    data class Bank(val outcome: BankCardOutcome) : ReadOutcome

    data object Failed : ReadOutcome
}

/** 是否可以读这张卡的银行卡部分。 */
val ReadOutcome?.offersBankRead: Boolean
    get() = this == ReadOutcome.BankFound || this is ReadOutcome.Transit && payment

/** 读完一张卡出哪种触感：贴上的那一下系统自己会振，读出来了不再出；没有东西可看时出「拒绝」。 */
fun ReadOutcome.haptic(): HapticKind? = when (this) {
    is ReadOutcome.Tag, ReadOutcome.BankFound -> null
    // 读到的卡哪怕不全也不振：页面上有东西可看，缺的部分写明了原因
    is ReadOutcome.Transit -> if (outcome is TransitOutcome.Cards) null else HapticKind.REJECT
    is ReadOutcome.Bank -> if (outcome is BankCardOutcome.Read) null else HapticKind.REJECT
    ReadOutcome.Failed -> HapticKind.REJECT
}

/** 一件事做完的结果。[problem] 为 null 是做成了。 */
data class JobOutcome(val job: TagJob, val problem: JobProblem? = null)

/** 为什么没做成。 */
sealed interface JobProblem {
    /** 贴上来的不是刚才读的那张。擦除、锁定、密码只认刚才那张，免得动错标签。 */
    data object OtherTag : JobProblem
    data object ReadOnly : JobProblem
    data class TooLarge(val needed: Int, val capacity: Int) : JobProblem
    data object NotNdef : JobProblem

    /** 写进去了，读回来不一样。 */
    data object Mismatch : JobProblem

    /** 写进去了，但没能读回来确认。不算失败。 */
    data object Unverified : JobProblem
    data object WrongPassword : JobProblem
    data object PasswordUnsupported : JobProblem

    /** [reason] 是一句说明；说不清时为 null。 */
    data class Failed(val reason: String?) : JobProblem
}

/** 做完一件事出哪种触感：做成了出「确认」（可以拿开了），没做成出「拒绝」。 */
fun JobOutcome.haptic(): HapticKind =
    if (problem == null || problem == JobProblem.Unverified) HapticKind.CONFIRM else HapticKind.REJECT

/** 写入的结果 → 哪里没做成。[verified] 只在写成功后有意义：true 读回一致，false 不一致，null 没能读回。 */
fun writeProblem(result: NdefWriteResult, verified: Boolean?): JobProblem? = when (result) {
    NdefWriteResult.Written -> when (verified) {
        true -> null
        false -> JobProblem.Mismatch
        null -> JobProblem.Unverified
    }
    else -> result.problem()
}

/** 擦除、锁定的结果 → 哪里没做成。 */
fun NdefWriteResult.problem(): JobProblem? = when (this) {
    NdefWriteResult.Written -> null
    NdefWriteResult.ReadOnly -> JobProblem.ReadOnly
    is NdefWriteResult.TooLarge -> JobProblem.TooLarge(needed, capacity)
    NdefWriteResult.NotNdef -> JobProblem.NotNdef
    is NdefWriteResult.Failed -> JobProblem.Failed(reason.takeIf { it.isNotBlank() })
}

fun PasswordResult.problem(): JobProblem? = when (this) {
    PasswordResult.DONE -> null
    PasswordResult.WRONG -> JobProblem.WrongPassword
    PasswordResult.UNSUPPORTED -> JobProblem.PasswordUnsupported
    PasswordResult.FAILED -> JobProblem.Failed(null)
}

/** 一次交通卡读取的结果。卡号等只放在内存里的界面状态中，不保存、不写日志。 */
sealed interface TransitOutcome {
    /** 读到了，至少一张；一张卡上有几个交通应用就有几张。 */
    data class Cards(val cards: List<TransitCard>) : TransitOutcome

    /** 一张卡上认出了几个交通应用，一个都没读成：每个各一张，各处写「—」，缺口说明原因。 */
    data class Unread(val cards: List<TransitCard>) : TransitOutcome

    /** 还没读到能显示的东西卡就被拿开了；[scheme] 是已经认出的卡种，还不知道是什么卡时为 null。 */
    data class Interrupted(val scheme: TransitScheme?) : TransitOutcome

    /** 认出来了，关键一步被拒绝或格式不对。 */
    data class Failed(val scheme: TransitScheme, val gap: TransitGap) : TransitOutcome
}

/** 探测结果 → 页面上的交通卡结果；不是交通卡、没连上时为 null（按别的卡接着认）。 */
fun TransitResult?.outcome(): TransitOutcome? = when (this) {
    null, TransitResult.NotTransitCard, TransitResult.NoSupportedTech -> null
    is TransitResult.Success -> TransitOutcome.Cards(cards)
    is TransitResult.Unread -> TransitOutcome.Unread(cards)
    is TransitResult.Lost -> TransitOutcome.Interrupted(scheme)
    is TransitResult.Failed -> TransitOutcome.Failed(scheme, gap)
}

// ── 对读到的标签能做什么 ──

/** 「管理标签」里的一项，顺序就是显示的顺序。 */
enum class TagAction { OPEN, COPY_TEXT, COPY_UID, COPY_TAG, SET_PASSWORD, CLEAR_PASSWORD, ERASE, LOCK }

/**
 * 这张标签能做的事。有密码时改不了内容，只留取消密码；密码的两项要等芯片体检做完才知道。
 * 配置页读不到、但内存读到了一部分时，也当成有密码。
 */
fun ReadOutcome.Tag.actions(): List<TagAction> = buildList {
    if (openableUri(records) != null) add(TagAction.OPEN)
    if (copyableText(records) != null) add(TagAction.COPY_TEXT)
    if (facts.uid.isNotEmpty()) add(TagAction.COPY_UID)
    if (records.any { it.tnf != 0 }) add(TagAction.COPY_TAG)
    val protection = chip?.protection
    val hasPassword = protection is Protection.From || protection == Protection.Unknown && chip.memory != null
    if (hasPassword) {
        add(TagAction.CLEAR_PASSWORD)
    } else if (facts.writable == true) {
        if (protection == Protection.Off) add(TagAction.SET_PASSWORD)
        if (records.any { it.tnf != 0 }) add(TagAction.ERASE)
        if (facts.canLock == true) add(TagAction.LOCK)
    }
}

private val OPENABLE_SCHEMES = setOf("http", "https", "tel", "mailto", "sms", "smsto", "geo", "market")

/** 第一条能交给别的应用打开的网址。只认常见的几种协议，别的（本机文件、指定应用的）不打开。 */
fun openableUri(records: List<NdefRecordData>): String? = records.firstNotNullOfOrNull { record ->
    val uri = when (val content = record.decode()) {
        is NdefContent.Uri -> content.uri
        is NdefContent.SmartPoster -> content.uri
        else -> null
    }
    uri?.takeIf { it.substringBefore(':', "").lowercase(Locale.ROOT) in OPENABLE_SCHEMES }
}

/** 各条记录里的文字，一条一行，不截断；一条文字都没有时为 null。 */
fun copyableText(records: List<NdefRecordData>): String? = records.mapNotNull { record ->
    when (val content = record.decode()) {
        is NdefContent.Text -> content.text
        is NdefContent.Uri -> content.uri
        is NdefContent.SmartPoster -> (content.titles.map { it.text } + listOfNotNull(content.uri)).joinToString("\n")
        is NdefContent.Mime -> if (content.mimeType.isTextual()) content.payload.utf8OrNull() else null
        is NdefContent.AndroidApp -> content.packageName
        is NdefContent.External, is NdefContent.Unknown -> null
    }?.takeIf { it.isNotBlank() }
}.takeIf { it.isNotEmpty() }?.joinToString("\n")

// ── 标签摘要 → 界面数据 ──

/** 记录的内容类型，界面据此选标题。 */
enum class RecordKind { TEXT, URI, SMART_POSTER, WIFI, CONTACT, MIME, ANDROID_APP, EXTERNAL, UNKNOWN, EMPTY }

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
        validateNdefRecords(records)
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
            val ssid = if (content.mimeType.equals(WSC_MIME, ignoreCase = true)) wifiSsid(content.payload) else null
            val contact = if (text != null && content.mimeType.startsWith(VCARD_MIME, ignoreCase = true)) contactLines(text) else null
            if (ssid != null) {
                RecordRow(RecordKind.WIFI, null, ssid, hex = false)
            } else if (contact != null) {
                RecordRow(RecordKind.CONTACT, null, contact.clip(), hex = false)
            } else if (text != null) {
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
fun hexPreview(bytes: ByteArray, max: Int = HEX_PREVIEW_BYTES): String = buildString {
    for (i in 0 until minOf(max, bytes.size)) {
        if (i > 0) append(' ')
        appendHexByte(bytes[i])
    }
    if (bytes.size > max) append(" …")
}

// 每个字节显示两位十六进制，排序等价于无符号字节序。超过截断处只保留是否有省略号。
internal fun compareHexPreviews(a: ByteArray, b: ByteArray): Int {
    for (i in 0 until minOf(HEX_PREVIEW_BYTES, a.size, b.size)) {
        val diff = (a[i].toInt() and 255) - (b[i].toInt() and 255)
        if (diff != 0) return diff
    }
    return minOf(a.size, HEX_PREVIEW_BYTES + 1) - minOf(b.size, HEX_PREVIEW_BYTES + 1)
}

private val SCHEME_ONLY = listOf("tel:", "mailto:", "sms:", "smsto:", "geo:", "market:", "urn:", "sip:", "sips:")

/**
 * 输入框里的网址 → 要写入的绝对 URI。没写协议时按 https:// 补上（「example.com」）；
 * 写了 `xxx://` 或电话、邮件这类无斜杠协议时原样用。空白返回 null。
 */
fun normalizeUri(input: String): String? {
    val s = input.trim()
    if (s.isEmpty()) return null
    // 路径、参数或片段里可能嵌入另一个完整网址，只看第一个分隔符之前的协议。
    val colon = s.indexOf("://")
    if (colon >= 0 && (0 until colon).none { s[it] == '/' || s[it] == '?' || s[it] == '#' }) return s
    return if (SCHEME_ONLY.any { s.startsWith(it, ignoreCase = true) }) s else "https://$s"
}

// ── 交通卡 ──

const val MINUS_SIGN = '−'

/** 结果区要逐张画的卡：读到了的，或者几个应用都没读成的；别的结果只有一句话，为 null。 */
fun TransitOutcome.listedCards(): List<TransitCard>? = when (this) {
    is TransitOutcome.Cards -> cards
    is TransitOutcome.Unread -> cards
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

/**
 * 一笔交易的时间：有时分用时分，只有日期用日期，再没有就用不带年的月日时分，都没有为 null。
 * 今年（[thisYear]）的不写年份，「12-05 14:17」；往年的写全。
 */
fun transitWhen(tx: TransitTransaction, thisYear: Int): String? {
    val year = tx.time?.year ?: tx.date?.year
    val text = formatDateTime(tx.time) ?: formatDate(tx.date) ?: return formatYearless(tx.yearless)
    return if (year == thisYear) text.substringAfter('-') else text
}

private fun formatYearless(time: TransitYearlessTime?): String? =
    time?.let { "%02d-%02d %02d:%02d".format(Locale.ROOT, it.month, it.day, it.hour, it.minute) }

/** 有效期写成什么。 */
sealed interface TransitValidityText {
    /** 只有启用日：「2024-04-18 起」。单写这一天会被当成到期日。 */
    data class Since(val from: String) : TransitValidityText

    /** 有到期日：只写到哪天，从哪天起不写。 */
    data class Until(val until: String) : TransitValidityText
}

/** 有效期的值；两个日期都没有时为 null（页面写「—」）。有的卡读得到启用日、到期日那一栏却是全 FF 或解析不出。 */
fun TransitCard.validityText(): TransitValidityText? =
    formatDate(validUntil)?.let { TransitValidityText.Until(it) } ?: formatDate(validFrom)?.let { TransitValidityText.Since(it) }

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
 * [role] 这一页的作用，用户数据页为 null。[through] 不为 null 时这一行代表从 [page] 到它的好几页，内容都一样。
 */
data class DumpLine(val page: String, val hex: String?, val ascii: String?, val role: PageRole?, val through: String? = null)

/**
 * 「内存」卡片的数据。[lines] 是合并过重复页的行，[pages] 是实际的页数；[firstUnreadable] 是从哪一页起读不出（两位十六进制），[hasPasswordPages] 读到了密码页
 * （按芯片规定总读成 00，要提醒）。
 */
data class MemoryFacts(
    val lines: List<DumpLine>,
    val pages: Int,
    val firstUnreadable: String?,
    val hasPasswordPages: Boolean,
) {
    val bytes: Int get() = pages * TYPE2_PAGE_BYTES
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
            lines = foldRepeats(lines),
            pages = lines.size,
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

/** 连着 [MIN_REPEAT] 页以上内容相同的用户数据页合成一行；有专门作用的页各占一行，不合并。 */
fun foldRepeats(lines: List<DumpLine>): List<DumpLine> {
    val out = ArrayList<DumpLine>(lines.size)
    var from = 0
    while (from < lines.size) {
        val first = lines[from]
        var end = from + 1
        if (first.role == null) while (end < lines.size && lines[end].role == null && lines[end].hex == first.hex) end++
        if (end - from >= MIN_REPEAT) out += first.copy(through = lines[end - 1].page) else out += lines.subList(from, end)
        from = end
    }
    return out
}

/** 至少连着几页一样才合并：两页合成一行省不了什么，反而少看见一页。 */
private const val MIN_REPEAT = 3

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
fun pageHex(page: Int): String = Integer.toHexString(page).uppercase(Locale.ROOT).padStart(2, '0')

private fun asciiOf(bytes: ByteArray): String = buildString {
    for (b in bytes) {
        val c = b.toInt() and 0xff
        append(if (c in 0x20..0x7e) c.toChar() else '.')
    }
}
