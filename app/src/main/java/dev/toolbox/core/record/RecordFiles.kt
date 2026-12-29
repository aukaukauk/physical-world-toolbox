package dev.toolbox.core.record

import dev.toolbox.core.catalog.ToolId
import java.io.File
import java.io.RandomAccessFile
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Collections
import java.util.Properties

import kotlin.math.abs
import kotlin.math.floor

private val precision = MathContext(9, RoundingMode.HALF_UP)

/** 10^0..10^22 在 IEEE 754 Double 中均为精确值。 */
private val POW10 = DoubleArray(23).also { p ->
    p[0] = 1.0
    for (i in 1 until p.size) p[i] = p[i - 1] * 10.0
}

/** 仅按字节写入 ASCII CSV 行，通过线程局部复用缓冲，避免每行构造 StringBuilder、BigDecimal 与临时数组。 */
private class AsciiRowBuilder(initialCapacity: Int) {
    private var buf = ByteArray(initialCapacity)
    private val digits = ByteArray(9)
    private var len = 0

    fun reset() {
        len = 0
    }

    private fun ensure(extra: Int) {
        val need = len + extra
        if (need <= buf.size) return
        buf = buf.copyOf(maxOf(buf.size * 2, need))
    }

    fun appendByte(b: Int) {
        ensure(1)
        buf[len++] = b.toByte()
    }

    fun appendAscii(s: String) {
        val n = s.length
        ensure(n)
        for (i in 0 until n) buf[len++] = s[i].code.toByte()
    }

    fun appendUnsignedLong(value: Long) {
        if (value < 10L) {
            appendByte('0'.code + value.toInt())
            return
        }
        ensure(20)
        var v = value
        val start = len
        while (v > 0L) {
            val q = v / 10L
            buf[len++] = ('0'.code + (v - q * 10L).toInt()).toByte()
            v = q
        }
        var l = start
        var r = len - 1
        while (l < r) {
            val t = buf[l]
            buf[l] = buf[r]
            buf[r] = t
            l++
            r--
        }
    }

    fun appendFixed6(fracMicros: Int) {
        ensure(6)
        var v = fracMicros
        for (i in 5 downTo 0) {
            val q = v / 10
            buf[len + i] = ('0'.code + (v - q * 10)).toByte()
            v = q
        }
        len += 6
    }

    fun appendZeros(count: Int) {
        if (count <= 0) return
        ensure(count)
        buf.fill('0'.code.toByte(), len, len + count)
        len += count
    }

    /** 写入 [digits]（范围 100_000_000..999_999_999），按 [exp10] 摆小数点并去掉小数末尾 0。 */
    fun appendSig9(digitsValue: Long, exp10: Int) {
        val d = digits
        var v = digitsValue.toInt()
        for (i in 8 downTo 0) {
            val q = v / 10
            d[i] = ('0'.code + (v - q * 10)).toByte()
            v = q
        }
        when {
            exp10 >= 8 -> {
                ensure(9 + (exp10 - 8))
                System.arraycopy(d, 0, buf, len, 9)
                len += 9
                appendZeros(exp10 - 8)
            }
            exp10 >= 0 -> {
                val intLen = exp10 + 1
                var end = 9
                while (end > intLen && d[end - 1] == '0'.code.toByte()) end--
                ensure(end + 1)
                System.arraycopy(d, 0, buf, len, intLen)
                len += intLen
                if (end > intLen) {
                    buf[len++] = '.'.code.toByte()
                    System.arraycopy(d, intLen, buf, len, end - intLen)
                    len += end - intLen
                }
            }
            else -> {
                var end = 9
                while (end > 1 && d[end - 1] == '0'.code.toByte()) end--
                val leadZeros = -exp10 - 1
                ensure(2 + leadZeros + end)
                buf[len++] = '0'.code.toByte()
                buf[len++] = '.'.code.toByte()
                if (leadZeros > 0) {
                    buf.fill('0'.code.toByte(), len, len + leadZeros)
                    len += leadZeros
                }
                System.arraycopy(d, 0, buf, len, end)
                len += end
            }
        }
    }

    fun toByteArray(): ByteArray = buf.copyOf(len)
}

/**
 * 快速格式化有效数字 9 位（HALF_UP、去小数尾 0、非科学计数），与
 * `BigDecimal.valueOf(value).round(precision).stripTrailingZeros().toPlainString()` 逐字节一致。
 * 落在半数边界容差（1e-4）或极端指数范围时回退到 [BigDecimal]。
 */
private fun AsciiRowBuilder.appendFiniteDouble(value: Double) {
    if (value == 0.0) {
        appendByte('0'.code)
        return
    }
    val neg = value < 0.0
    val absVal = if (neg) -value else value
    if (absVal >= 1e-12 && absVal < 1e15) {
        val exp2 = ((absVal.toRawBits() ushr 52).toInt() and 0x7FF) - 1023
        // log10(2) ≈ 78913 / 262144，最多偏 1，校正一次即精确
        var exp10 = (exp2 * 78913) shr 18
        val scaleCheck = if (exp10 >= 0) absVal / POW10[exp10] else absVal * POW10[-exp10]
        if (scaleCheck >= 10.0) {
            exp10++
        } else if (scaleCheck < 1.0) {
            exp10--
        }
        val shift = 8 - exp10
        if (shift in -6..22) {
            val scaled = if (shift >= 0) absVal * POW10[shift] else absVal / POW10[-shift]
            if (scaled >= 100_000_000.0 && scaled < 1_000_000_000.0) {
                val fl = floor(scaled)
                val frac = scaled - fl
                // 远离 0.5 舍入界时（误差上限 < 3e-7，远小于 1e-4），结果与 BigDecimal 严格一致
                if (abs(frac - 0.5) > 1e-4) {
                    var rounded = fl.toLong() + if (frac > 0.5) 1L else 0L
                    if (rounded == 1_000_000_000L) {
                        rounded = 100_000_000L
                        exp10++
                    }
                    if (neg) appendByte('-'.code)
                    appendSig9(rounded, exp10)
                    return
                }
            }
        }
    }
    appendAscii(BigDecimal.valueOf(value).round(precision).stripTrailingZeros().toPlainString())
}

internal fun csvHeader(columns: List<RecordColumn>): ByteArray = buildString {
    append('\uFEFF')
    append("时间 (s)")
    for (column in columns) {
        append(',')
        val label = column.unit?.takeIf(String::isNotBlank)?.let { "${column.label} ($it)" } ?: column.label
        if (label.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
            append('"').append(label.replace("\"", "\"\"")).append('"')
        } else {
            append(label)
        }
    }
    append("\r\n")
}.toByteArray(Charsets.UTF_8)

private val rowBuilder = ThreadLocal.withInitial { AsciiRowBuilder(128) }

internal fun csvRow(elapsedNanos: Long, values: DoubleArray): ByteArray {
    val out = rowBuilder.get()!!
    out.reset()
    if (elapsedNanos in 0L..(Long.MAX_VALUE - 500L)) {
        val micros = (elapsedNanos + 500L) / 1_000L
        out.appendUnsignedLong(micros / 1_000_000L)
        out.appendByte('.'.code)
        out.appendFixed6((micros % 1_000_000L).toInt())
    } else {
        out.appendAscii(BigDecimal.valueOf(elapsedNanos, 9).setScale(6, RoundingMode.HALF_UP).toPlainString())
    }
    for (value in values) {
        out.appendByte(','.code)
        if (value.isFinite()) out.appendFiniteDouble(value)
    }
    out.appendByte('\r'.code)
    out.appendByte('\n'.code)
    return out.toByteArray()
}

internal fun saveMeta(file: File, meta: RecordMeta) {
    val p = Properties()
    p.setProperty("id", meta.id)
    meta.tool?.let { p.setProperty("tool", it.name) }
    meta.sourceKey?.let { p.setProperty("sourceKey", it) }
    p.setProperty("title", meta.title)
    p.setProperty("startedAt", meta.startedAtEpochMillis.toString())
    meta.endedAtEpochMillis?.let { p.setProperty("endedAt", it.toString()) }
    p.setProperty("rowCount", meta.rowCount.toString())
    p.setProperty("fileBytes", meta.fileBytes.toString())
    p.setProperty("complete", meta.complete.toString())
    meta.stopReason?.let { p.setProperty("stopReason", it.name) }
    if (meta.gaps.isNotEmpty()) p.setProperty("gaps", RecordGaps.encode(meta.gaps))
    meta.attachment?.let { a ->
        p.setProperty("attachment.kind", a.kind)
        p.setProperty("attachment.extension", a.extension)
        p.setProperty("attachment.name", a.displayName)
        p.setProperty("attachment.mime", a.mimeType)
        p.setProperty("attachment.bytes", a.bytes.toString())
    }
    p.setProperty("columns", meta.columns.size.toString())
    for ((i, column) in meta.columns.withIndex()) {
        p.setProperty("column.$i.key", column.key)
        p.setProperty("column.$i.label", column.label)
        column.unit?.let { p.setProperty("column.$i.unit", it) }
    }
    // 同一文件系统内原子替换，即使进程在改名或停止时退出，也能读到完整的一版元数据。
    val temporary = File(file.parentFile, file.name + ".tmp")
    try {
        temporary.bufferedWriter(Charsets.UTF_8).use { p.store(it, null) }
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally {
        Files.deleteIfExists(temporary.toPath())
    }
}

internal fun loadMeta(file: File): RecordMeta {
    val p = Properties().apply { file.bufferedReader(Charsets.UTF_8).use(::load) }
    fun field(name: String): String = requireNotNull(p.getProperty(name)) { "元数据缺少 $name" }
    require(field("id") == file.nameWithoutExtension) { "录制文件标识不匹配" }
    val columns = List(field("columns").toInt()) { i ->
        RecordColumn(field("column.$i.key"), field("column.$i.label"), p.getProperty("column.$i.unit"))
    }
    return RecordMeta(
        id = field("id"),
        // 录它的工具后来从目录里删掉了：不认工具，记录照样列出来，来源按 sourceKey 算
        tool = p.getProperty("tool")?.let { name -> ToolId.entries.firstOrNull { it.name == name } },
        sourceKey = p.getProperty("sourceKey"),
        title = field("title"),
        startedAtEpochMillis = field("startedAt").toLong(),
        endedAtEpochMillis = p.getProperty("endedAt")?.toLong(),
        columns = Collections.unmodifiableList(columns),
        rowCount = field("rowCount").toLong(),
        fileBytes = field("fileBytes").toLong(),
        complete = field("complete").toBooleanStrict(),
        stopReason = p.getProperty("stopReason")?.let(RecordStopReason::valueOf),
        // 以前的记录没有这几项：没有附件
        attachment = p.getProperty("attachment.kind")?.let { kind ->
            RecordAttachment(
                kind = kind,
                extension = field("attachment.extension"),
                displayName = field("attachment.name"),
                mimeType = field("attachment.mime"),
                bytes = field("attachment.bytes").toLong(),
            )
        },
        gaps = RecordGaps.decode(p.getProperty("gaps")),
    )
}

/**
 * 恢复附件。附件的内容格式存储层不认识，以旁文件里登记的长度为准：写附件的协程每写完一个完整单元
 * （例如一个 RINEX 历元）就记下长度，最多每 [RecordingLimits.flushMillis] 写一次旁文件。文件比登记的长
 * （最后一次登记之后又写了、或写到一半进程没了）就截回登记的长度；比登记的短（文件系统丢了尾巴）就以文件为准。
 * 文件不见了：正常结束的记录去掉附件，没结束的建一个空文件、长度记 0。
 */
internal fun recoverAttachment(file: File, meta: RecordMeta): RecordMeta {
    val a = meta.attachment ?: return meta
    if (!file.isFile) {
        if (meta.complete) return meta.copy(attachment = null)
        file.parentFile?.let { Files.createDirectories(it.toPath()) }
        file.writeBytes(ByteArray(0))
        return meta.copy(attachment = a.copy(bytes = 0))
    }
    val length = file.length()
    val keep = minOf(length, a.bytes)
    if (length > keep) RandomAccessFile(file, "rw").use { it.setLength(keep) }
    return if (keep == a.bytes) meta else meta.copy(attachment = a.copy(bytes = keep))
}

/**
 * 表头也可能含有带引号的换行。数据行均为数值，逐块扫描 CRLF 即可，最后一行只保留完整的。
 *
 * @param written 登记的行数和长度都已经写进文件了：从那里往后看就行，不把整个文件（最大 2 GB）重读一遍。
 */
internal fun recoverCsv(file: File, meta: RecordMeta, written: Boolean = false): RecordMeta {
    val header = csvHeader(meta.columns)
    var rowCount = 0L
    var lastComplete = header.size.toLong()
    RandomAccessFile(file, "rw").use { data ->
        val prefix = ByteArray(minOf(data.length(), header.size.toLong()).toInt())
        data.readFully(prefix)
        // 只补写缺失的后缀。即使文件很短，已有内容也必须与已登记的表头完全吻合。
        require(prefix.indices.all { prefix[it] == header[it] }) { "录制表头与元数据不一致" }
        if (prefix.size < header.size) {
            data.write(header, prefix.size, header.size - prefix.size)
        } else {
            if (written && meta.fileBytes in lastComplete..data.length()) {
                rowCount = meta.rowCount
                lastComplete = meta.fileBytes
                data.seek(lastComplete)
            }
            val buffer = ByteArray(64 * 1024)
            var position = lastComplete
            var cr = false
            while (true) {
                val size = data.read(buffer)
                if (size < 0) break
                for (i in 0 until size) {
                    position++
                    val b = buffer[i].toInt()
                    if (cr && b == 10) {
                        rowCount++
                        lastComplete = position
                    }
                    cr = b == 13
                }
            }
        }
        if (data.length() != lastComplete) data.setLength(lastComplete)
    }
    return meta.copy(
        rowCount = rowCount, fileBytes = lastComplete, complete = false, endedAtEpochMillis = null,
        stopReason = if (meta.stopReason == RecordStopReason.WRITE_ERROR) meta.stopReason else RecordStopReason.INTERRUPTED,
    )
}
