package dev.toolbox.core.nfc.emv

import dev.toolbox.core.nfc.apdu.ApduLostException
import dev.toolbox.core.nfc.apdu.ApduReply
import dev.toolbox.core.nfc.apdu.TlvFormatException
import dev.toolbox.core.nfc.apdu.findAllDeep
import dev.toolbox.core.nfc.apdu.findDeep
import dev.toolbox.core.nfc.apdu.parseDol
import dev.toolbox.core.nfc.apdu.send
import dev.toolbox.core.nfc.transit.ApduTransport
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.UnsupportedCharsetException
import java.time.DateTimeException
import java.time.LocalDate
import java.time.YearMonth

/**
 * 读银行卡（EMV 非接）对任何读卡器都公开的部分：支付目录 → 选应用 → 取处理选项 → 读记录 → 取数据 → 交易日志。
 *
 * 完整卡号不出这个文件：拿到卡号后只留后四位和位数，装过卡号、磁道数据的数组用完清零；
 * 记录原文不进返回值。持卡人姓名（5F20）不读。
 * 读到多少给多少：只要选中了一个应用，后面哪一步没走通都返回 [EmvResult.Card]，那一步记在 [EmvCard.problem]。
 */
object EmvReader {
    /** 阻塞调用，调用方负责连接和关闭。[unpredictable] 是 4 字节不可预知数，[today] 填进交易日期。 */
    fun read(transport: ApduTransport, today: LocalDate, unpredictable: ByteArray): EmvResult =
        Session(transport, today, unpredictable).run()

    /**
     * 卡上有没有银行卡的支付应用。只选目录和应用，不取处理选项，卡里的交易计数不变。通信断了时为 null。
     * 只认六大卡组织：公交卡也可能有支付目录，里面列的是交通应用。
     */
    fun hasPaymentApp(transport: ApduTransport): Boolean? = try {
        val directory = transport.send(selectCommand(PPSE))
        val listed = if (directory.ok) directoryCandidates(directory.data) else emptyList()
        if (listed.isNotEmpty()) {
            listed.any { networkOf(it.aidHex) != CardNetwork.OTHER }
        } else {
            KNOWN_AIDS.any { transport.send(selectCommand(it.hexToByteArray())).ok }
        }
    } catch (_: ApduLostException) {
        null
    }
}

/** 支付目录或直接选中得到的候选应用。 */
private class Candidate(val aidHex: String, val label: String?, val priority: Int?)

/** 一个应用读出来的东西。卡号只剩后四位和位数。 */
private class AppRead(
    val app: EmvApp,
    val panLast4: String?,
    val panLength: Int?,
    val expiry: YearMonth?,
    val effective: LocalDate?,
    val issuerCountry: Int?,
    val atc: Int?,
    val pinTries: Int?,
    val cashBalanceMinor: Long?,
    val log: List<EmvLogEntry>,
    val logStatus: LogStatus,
    val problem: EmvProblem?,
)

/** 读到一半通信断了：带上当时在哪一步。 */
private class Lost(val step: EmvStep) : Exception()

private class Session(
    private val transport: ApduTransport,
    private val today: LocalDate,
    private val unpredictable: ByteArray,
) {
    private fun pdolData(pdol: ByteArray?): ByteArray = pdolBytes(pdol, today, unpredictable)

    private fun send(step: EmvStep, command: ByteArray): ApduReply = try {
        transport.send(command)
    } catch (_: ApduLostException) {
        throw Lost(step)
    }

    fun run(): EmvResult {
        val candidates = try {
            findCandidates()
        } catch (lost: Lost) {
            return EmvResult.Failed(EmvProblem(lost.step, null))
        } ?: return EmvResult.NotPaymentCard
        if (candidates.isEmpty()) return EmvResult.NotPaymentCard

        val listed = mutableListOf<EmvApp>()
        var primary: AppRead? = null
        var first: AppRead? = null
        var lastRejected: Int? = null
        var lostAt: EmvStep? = null
        for (candidate in candidates) {
            val kind = appKindOf(candidate.aidHex)
            if (primary != null) {
                // 卡号等已经读到了：其余应用只进列表，不再选（少让卡做一次交易计数）
                listed += EmvApp(candidate.aidHex, candidate.label, kind)
                continue
            }
            val selected = try {
                send(EmvStep.SELECT, selectCommand(candidate.aidHex.hexToByteArray()))
            } catch (lost: Lost) {
                lostAt = lost.step
                break
            }
            if (!selected.ok) {
                lastRejected = selected.sw
                continue
            }
            val label = labelOf(selected.data) ?: candidate.label
            val app = EmvApp(candidate.aidHex, label, kind)
            listed += app
            val read = readApp(app, selected.data)
            if (first == null) first = read
            if (read.panLast4 != null) primary = read
            // 通信断了（卡移开了），后面的应用也选不中
            if (read.problem != null && read.problem.sw == null) break
        }
        val chosen = primary ?: first
            ?: return EmvResult.Failed(EmvProblem(EmvStep.SELECT, if (lostAt != null) null else lastRejected))
        val apps = listOf(chosen.app) + listed.filter { it !== chosen.app }
        return EmvResult.Card(
            EmvCard(
                network = networkOf(chosen.app.aidHex),
                apps = apps,
                panLast4 = chosen.panLast4,
                panLength = chosen.panLength,
                expiry = chosen.expiry,
                effective = chosen.effective,
                issuerCountry = chosen.issuerCountry,
                atc = chosen.atc,
                pinTries = chosen.pinTries,
                cashBalanceMinor = chosen.cashBalanceMinor,
                log = chosen.log,
                logStatus = chosen.logStatus,
                problem = chosen.problem ?: lostAt?.let { EmvProblem(it, null) },
            ),
        )
    }

    /**
     * 先选支付目录（2PAY.SYS.DDF01），按优先级取前 3 个应用；目录选不中或是空的，逐个直接试已知的应用标识。
     * 一个都没有时返回 null。直接试的过程中断了：已经选中过的留作候选，一个都没有时抛 [Lost]。
     */
    private fun findCandidates(): List<Candidate>? {
        val directory = send(EmvStep.DIRECTORY, selectCommand(PPSE))
        if (directory.ok) {
            val listed = directoryCandidates(directory.data)
            if (listed.isNotEmpty()) return listed
        }
        val found = mutableListOf<Candidate>()
        for (aid in KNOWN_AIDS) {
            val reply = try {
                send(EmvStep.SELECT, selectCommand(aid.hexToByteArray()))
            } catch (lost: Lost) {
                if (found.isEmpty()) throw lost
                break
            }
            if (reply.ok) found += Candidate(aid, labelOf(reply.data), null)
        }
        return found.ifEmpty { null }
    }

    private fun readApp(app: EmvApp, fci: ByteArray): AppRead {
        val fields = CardFields()
        var problem: EmvProblem? = null
        var atc: Int? = null
        var pinTries: Int? = null
        var cash: Long? = null
        var log: List<EmvLogEntry> = emptyList()
        var logStatus = LogStatus.NONE
        try {
            val pdol = findDeep(fci, 0x9F38)
            var gpo = send(EmvStep.PROCESSING_OPTIONS, gpoCommand(pdolData(pdol)))
            if (!gpo.ok && pdol != null) gpo = send(EmvStep.PROCESSING_OPTIONS, gpoCommand(ByteArray(0)))
            var afl = ByteArray(0)
            if (gpo.ok) {
                afl = aflOf(gpo.data)
                fields.collect(gpo.data)
            }
            gpo.data.fill(0)

            var recordRejected: Int? = null
            var recordsRead = 0
            for (entry in aflEntries(afl)) {
                for (record in entry.first..entry.last) {
                    if (recordsRead >= MAX_RECORDS) break
                    recordsRead++
                    val reply = send(EmvStep.RECORDS, readRecordCommand(record, entry.sfi))
                    if (reply.ok) fields.collect(reply.data) else if (recordRejected == null) recordRejected = reply.sw
                    reply.data.fill(0)
                }
            }
            if (!fields.hasPan) {
                // 取处理选项没走通或没给 AFL：直接按常见的位置读 SFI 1–3 的前 3 条
                for (sfi in 1..3) {
                    for (record in 1..3) {
                        val reply = send(EmvStep.RECORDS, readRecordCommand(record, sfi))
                        val ok = reply.ok
                        if (ok) fields.collect(reply.data)
                        reply.data.fill(0)
                        if (!ok) break
                    }
                }
            }
            if (!fields.hasPan) {
                problem = when {
                    !gpo.ok -> EmvProblem(EmvStep.PROCESSING_OPTIONS, gpo.sw)
                    recordRejected != null -> EmvProblem(EmvStep.RECORDS, recordRejected)
                    else -> null
                }
            }

            atc = getData(0x9F36)?.takeIf { it.size == 2 }?.let { ((it[0].toInt() and 0xFF) shl 8) or (it[1].toInt() and 0xFF) }
            pinTries = getData(0x9F17)?.takeIf { it.size == 1 }?.let { it[0].toInt() and 0xFF }
            cash = getData(0x9F79)?.takeIf { it.size == 6 }?.let(::bcdNumber)

            val entry = findDeep(fci, 0x9F4D) ?: findDeep(fci, 0xDF60)
            if (entry != null) {
                val outcome = readLog(entry)
                log = outcome.entries
                logStatus = outcome.status
                if (outcome.lost) problem = problem ?: EmvProblem(EmvStep.LOG, null)
                outcome.rejected?.let { problem = problem ?: EmvProblem(EmvStep.LOG, it) }
            }
        } catch (lost: Lost) {
            problem = EmvProblem(lost.step, null)
        }
        val pan = fields.panSummary()
        val expiry = fields.expiry()
        val effective = fields.effective()
        val country = fields.country()
        fields.clear()
        return AppRead(
            app = app,
            panLast4 = pan?.first,
            panLength = pan?.second,
            expiry = expiry,
            effective = effective,
            issuerCountry = country,
            atc = atc,
            pinTries = pinTries,
            cashBalanceMinor = cash,
            log = log,
            logStatus = logStatus,
            problem = problem,
        )
    }

    /** 取数据（80 CA）：被拒绝时为 null；断了抛 [Lost]。 */
    private fun getData(tag: Int): ByteArray? {
        val reply = send(EmvStep.DATA, getDataCommand(tag))
        if (!reply.ok) return null
        return findDeep(reply.data, tag)
    }

    /** [rejected]：某条日志记录被卡拒绝时的状态字（6A83「没有这条」不算）。 */
    private class LogOutcome(
        val entries: List<EmvLogEntry>,
        val status: LogStatus,
        val lost: Boolean,
        val rejected: Int? = null,
    )

    /**
     * 按卡给的格式读交易日志。格式取不到就不猜（[LogStatus.UNREADABLE]）。
     * 读的过程中卡移开了，不管读到几条都是 [LogStatus.PARTIAL]：再贴一次可以重读，不是读不出。
     */
    private fun readLog(entry: ByteArray): LogOutcome {
        if (entry.size < 2) return LogOutcome(emptyList(), LogStatus.UNREADABLE, false)
        val sfi = entry[0].toInt() and 0xFF
        val count = entry[1].toInt() and 0xFF
        if (sfi !in 11..30) return LogOutcome(emptyList(), LogStatus.UNREADABLE, false)
        val format = try {
            val reply = send(EmvStep.LOG, getDataCommand(0x9F4F))
            if (!reply.ok) return LogOutcome(emptyList(), LogStatus.UNREADABLE, false)
            val dol = findDeep(reply.data, 0x9F4F) ?: return LogOutcome(emptyList(), LogStatus.UNREADABLE, false)
            parseDol(dol)
        } catch (_: Lost) {
            return LogOutcome(emptyList(), LogStatus.PARTIAL, true)
        } catch (_: TlvFormatException) {
            return LogOutcome(emptyList(), LogStatus.UNREADABLE, false)
        }
        if (format.isEmpty()) return LogOutcome(emptyList(), LogStatus.UNREADABLE, false)
        val total = format.sumOf { it.second }
        val entries = mutableListOf<EmvLogEntry>()
        var skipped = 0
        for (n in 1..minOf(count, MAX_LOG_ENTRIES)) {
            val reply = try {
                send(EmvStep.LOG, readRecordCommand(n, sfi))
            } catch (_: Lost) {
                return LogOutcome(entries.toList(), LogStatus.PARTIAL, true)
            }
            if (reply.sw == SW_RECORD_NOT_FOUND) break
            if (!reply.ok) {
                // 卡拒绝了这条（不是卡移开了）：重贴多半还是一样，已读到的按日志到此为止交出，状态字另记
                val status = if (entries.isEmpty()) LogStatus.UNREADABLE else LogStatus.READ
                return LogOutcome(entries.toList(), status, false, rejected = reply.sw)
            }
            val data = reply.data
            if (data.all { it == 0.toByte() }) break
            if (data.size != total) {
                skipped++
                continue
            }
            entries += logEntry(format, data)
        }
        val status = if (entries.isEmpty() && skipped > 0) LogStatus.UNREADABLE else LogStatus.READ
        return LogOutcome(entries.toList(), status, false)
    }
}

/** 一个应用里散在各条记录中的字段：每种只取第一次出现的。卡号、磁道数据用完由 [clear] 清零。 */
private class CardFields {
    private var pan: ByteArray? = null
    private var track2: ByteArray? = null
    private var expiry: ByteArray? = null
    private var effective: ByteArray? = null
    private var country: ByteArray? = null

    val hasPan: Boolean get() = panSummary() != null

    fun collect(response: ByteArray) {
        if (pan == null) pan = findDeep(response, 0x5A)
        if (track2 == null) track2 = findDeep(response, 0x57)
        if (expiry == null) expiry = findDeep(response, 0x5F24)
        if (effective == null) effective = findDeep(response, 0x5F25)
        if (country == null) country = findDeep(response, 0x5F28)
    }

    /** (后四位, 位数)。先看 5A，没有再看二磁道等效数据（57）里分隔符之前的数字。 */
    fun panSummary(): Pair<String, Int>? {
        pan?.let { bytes -> digitsSummary(bytes, stopAt = 0xF)?.let { return it } }
        track2?.let { bytes -> digitsSummary(bytes, stopAt = 0xD)?.let { return it } }
        return null
    }

    fun expiry(): YearMonth? {
        expiry?.takeIf { it.size == 3 }?.let { bytes ->
            val yy = bcdByte(bytes[0])
            val mm = bcdByte(bytes[1])
            return if (yy >= 0 && mm in 1..12) YearMonth.of(2000 + yy, mm) else null
        }
        val t = track2 ?: return null
        val nibbles = nibbles(t)
        val separator = nibbles.indexOf(0xD)
        try {
            if (separator < 0 || separator + 4 >= nibbles.size) return null
            val digits = (1..4).map { nibbles[separator + it] }
            if (digits.any { it > 9 }) return null
            val yy = digits[0] * 10 + digits[1]
            val mm = digits[2] * 10 + digits[3]
            return if (mm in 1..12) YearMonth.of(2000 + yy, mm) else null
        } finally {
            nibbles.fill(0)
        }
    }

    fun effective(): LocalDate? = effective?.takeIf { it.size == 3 }?.let { bcdDate(it) }

    fun country(): Int? = country?.takeIf { it.size == 2 }?.let(::bcdNumber)?.toInt()

    fun clear() {
        pan?.fill(0)
        track2?.fill(0)
        pan = null
        track2 = null
    }
}

/** 从 BCD 数字串里取后四位和位数，读到 [stopAt]（或任何非数字）为止；位数不在 8..19 时为 null。 */
private fun digitsSummary(bytes: ByteArray, stopAt: Int): Pair<String, Int>? {
    val nibbles = nibbles(bytes)
    try {
        var length = nibbles.indexOfFirst { it == stopAt || it > 9 }
        if (length < 0) length = nibbles.size
        if (length !in 8..19) return null
        val last4 = CharArray(4) { ('0' + nibbles[length - 4 + it]) }
        return String(last4) to length
    } finally {
        nibbles.fill(0)
    }
}

private fun nibbles(bytes: ByteArray): IntArray = IntArray(bytes.size * 2) { i ->
    val b = bytes[i / 2].toInt() and 0xFF
    if (i % 2 == 0) b ushr 4 else b and 0x0F
}

private fun bcdByte(b: Byte): Int {
    val v = b.toInt() and 0xFF
    val tens = v ushr 4
    val ones = v and 0x0F
    return if (tens <= 9 && ones <= 9) tens * 10 + ones else -1
}

/** BCD 数字串转数；有非数字的半字节时为 null。 */
internal fun bcdNumber(bytes: ByteArray): Long? {
    var value = 0L
    for (b in bytes) {
        val d = bcdByte(b)
        if (d < 0) return null
        value = value * 100 + d
    }
    return value
}

/** YYMMDD（年份 2000 + YY）。 */
private fun bcdDate(bytes: ByteArray): LocalDate? {
    val yy = bcdByte(bytes[0])
    val mm = bcdByte(bytes[1])
    val dd = bcdByte(bytes[2])
    if (yy < 0 || mm < 0 || dd < 0) return null
    return try {
        LocalDate.of(2000 + yy, mm, dd)
    } catch (_: DateTimeException) {
        null
    }
}

private fun logEntry(format: List<Pair<Int, Int>>, data: ByteArray): EmvLogEntry {
    var offset = 0
    var date: LocalDate? = null
    var time: ByteArray? = null
    var amount: Long? = null
    var currency: Int? = null
    var type: Int? = null
    var merchant: String? = null
    for ((tag, length) in format) {
        val field = data.copyOfRange(offset, offset + length)
        offset += length
        when (tag) {
            0x9A -> if (length == 3) date = bcdDate(field)
            0x9F21 -> if (length == 3) time = field
            0x9F02 -> amount = bcdNumber(field)
            0x5F2A -> currency = bcdNumber(field)?.toInt()
            0x9C -> type = field.firstOrNull()?.let { it.toInt() and 0xFF }
            0x9F4E -> merchant = merchantName(field)
        }
    }
    val at = date?.let { d ->
        time?.let { t ->
            val h = bcdByte(t[0])
            val m = bcdByte(t[1])
            val s = bcdByte(t[2])
            try {
                if (h < 0 || m < 0 || s < 0) null else d.atTime(h, m, s)
            } catch (_: DateTimeException) {
                null
            }
        }
    }
    return EmvLogEntry(at, amount, currency, type, merchant)
}

/** 商户名：先按严格的 UTF-8 解，不行再按 GBK；去掉首尾空白和 00。还有不可见字符就不显示。 */
internal fun merchantName(bytes: ByteArray): String? {
    val text = strictDecode(bytes, Charsets.UTF_8) ?: gbk()?.let { strictDecode(bytes, it) } ?: return null
    val trimmed = text.trim { it.isWhitespace() || it == '\u0000' }
    if (trimmed.isEmpty() || trimmed.any(::invisible)) return null
    return trimmed
}

private fun gbk(): Charset? = try {
    Charset.forName("GBK")
} catch (_: UnsupportedCharsetException) {
    null
}

private fun strictDecode(bytes: ByteArray, charset: Charset): String? = try {
    charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString()
} catch (_: CharacterCodingException) {
    null
}

private fun invisible(c: Char): Boolean {
    if (c == ' ') return false
    if (Character.isISOControl(c)) return true
    return when (Character.getType(c).toByte()) {
        Character.FORMAT, Character.UNASSIGNED, Character.PRIVATE_USE, Character.SURROGATE,
        Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
        -> true
        else -> false
    }
}

/** 应用名：标签 50，没有用 9F12。只收可显示的字符。 */
private fun labelOf(fci: ByteArray): String? = (findDeep(fci, 0x50) ?: findDeep(fci, 0x9F12))?.let(::labelText)

private fun labelText(bytes: ByteArray): String? {
    val text = String(bytes, Charsets.ISO_8859_1).trim { it.isWhitespace() || it == '\u0000' }
    return text.takeIf { it.isNotEmpty() && text.none(::invisible) }
}

/** 目录里每个应用模板（61）的标识、名字和优先级。优先级小的在前，没有（或为 0）的排最后，取前 3 个。 */
private fun directoryCandidates(data: ByteArray): List<Candidate> =
    findAllDeep(data, 0x61).mapNotNull { template ->
        val inner = template.value
        val aid = findDeep(inner, 0x4F)?.takeIf { it.size in 5..16 } ?: return@mapNotNull null
        val priority = findDeep(inner, 0x87)?.firstOrNull()?.let { it.toInt() and 0x0F }?.takeIf { it != 0 }
        Candidate(aid.toHexString().uppercase(), findDeep(inner, 0x50)?.let(::labelText), priority)
    }
        .sortedBy { it.priority ?: Int.MAX_VALUE }
        .take(MAX_CANDIDATES)

/** AFL：取处理选项格式 1（80：2 字节 AIP + AFL）或格式 2（77 里的 94）。 */
private fun aflOf(data: ByteArray): ByteArray {
    if (data.isEmpty()) return ByteArray(0)
    return when (data[0].toInt() and 0xFF) {
        0x80 -> findDeep(data, 0x80)?.takeIf { it.size >= 2 }?.let { it.copyOfRange(2, it.size) } ?: ByteArray(0)
        0x77 -> findDeep(data, 0x94) ?: ByteArray(0)
        else -> ByteArray(0)
    }
}

private class AflEntry(val sfi: Int, val first: Int, val last: Int)

/** AFL 每 4 字节一条：SFI、首记录、末记录、参与脱机认证的条数。不合理的条目跳过。 */
private fun aflEntries(afl: ByteArray): List<AflEntry> = (0 until afl.size / 4).mapNotNull { i ->
    val sfi = (afl[i * 4].toInt() and 0xFF) ushr 3
    val first = afl[i * 4 + 1].toInt() and 0xFF
    val last = afl[i * 4 + 2].toInt() and 0xFF
    if (sfi !in 1..30 || first < 1 || last < first) null else AflEntry(sfi, first, last)
}

/** 按 PDOL 填数据：表里没有的填 0，长度不够截断、多了补 0。没有 PDOL 或编码不对时为空。 */
internal fun pdolBytes(pdol: ByteArray?, today: LocalDate, unpredictable: ByteArray): ByteArray {
    if (pdol == null) return ByteArray(0)
    val dol = try {
        parseDol(pdol)
    } catch (_: TlvFormatException) {
        return ByteArray(0)
    }
    val out = ByteArrayOutputStream()
    for ((tag, length) in dol) {
        val value = pdolValue(tag, today, unpredictable) ?: ByteArray(length)
        out.write(value.copyOf(length))
    }
    return out.toByteArray()
}

private fun selectCommand(aid: ByteArray): ByteArray =
    byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, aid.size.toByte()) + aid + byteArrayOf(0x00)

/** 取处理选项：数据放在 83 模板里；超过短 APDU 能装的就当没有 PDOL。 */
private fun gpoCommand(pdolData: ByteArray): ByteArray {
    val data = if (pdolData.size > 0x7F) ByteArray(0) else pdolData
    return byteArrayOf(0x80.toByte(), 0xA8.toByte(), 0x00, 0x00, (data.size + 2).toByte(), 0x83.toByte(), data.size.toByte()) +
        data + byteArrayOf(0x00)
}

private fun readRecordCommand(record: Int, sfi: Int): ByteArray =
    byteArrayOf(0x00, 0xB2.toByte(), record.toByte(), ((sfi shl 3) or 4).toByte(), 0x00)

private fun getDataCommand(tag: Int): ByteArray =
    byteArrayOf(0x80.toByte(), 0xCA.toByte(), (tag ushr 8).toByte(), tag.toByte(), 0x00)

private val PPSE = "2PAY.SYS.DDF01".toByteArray(Charsets.US_ASCII)
private const val SW_RECORD_NOT_FOUND = 0x6A83
private const val MAX_CANDIDATES = 3
private const val MAX_RECORDS = 24
private const val MAX_LOG_ENTRIES = 10
