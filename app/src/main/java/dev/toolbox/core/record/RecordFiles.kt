package dev.toolbox.core.record

import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.replaceFile
import dev.toolbox.core.tr
import java.io.File
import java.io.RandomAccessFile
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.nio.file.Files
import java.util.Collections
import java.util.Properties

private val precision = MathContext(9, RoundingMode.HALF_UP)

private const val TIME_ZH = "时间 (s)"
private const val TIME_EN = "Time (s)"

internal fun csvHeader(columns: List<RecordColumn>, time: String = tr(TIME_ZH, TIME_EN)): ByteArray = buildString {
    append('\uFEFF')
    append(time)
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

/**
 * 文件开头实际写着的表头：录的时候和现在的语言可能不一样，两种都认。写到一半的，按对得上的那种算；都对不上时为 null。
 */
internal fun writtenHeader(file: RandomAccessFile, columns: List<RecordColumn>): ByteArray? {
    val headers = listOf(tr(TIME_ZH, TIME_EN), TIME_ZH, TIME_EN).distinct().map { csvHeader(columns, it) }
    val start = ByteArray(minOf(file.length(), headers.maxOf { it.size }.toLong()).toInt())
    file.seek(0)
    file.readFully(start)
    return headers.firstOrNull { header -> (0 until minOf(start.size, header.size)).all { start[it] == header[it] } }
}

internal fun csvRow(elapsedNanos: Long, values: DoubleArray): ByteArray = buildString {
    append(BigDecimal.valueOf(elapsedNanos, 9).setScale(6, RoundingMode.HALF_UP).toPlainString())
    for (value in values) {
        append(',')
        if (value.isFinite()) append(BigDecimal.valueOf(value).round(precision).stripTrailingZeros().toPlainString())
    }
    append("\r\n")
}.toByteArray(Charsets.UTF_8)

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
    replaceFile(file) { p.store(it, null) }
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
    var rowCount = 0L
    var lastComplete = 0L
    RandomAccessFile(file, "rw").use { data ->
        // 只补写缺失的后缀。即使文件很短，已有内容也必须与已登记的表头完全吻合。
        val header = requireNotNull(writtenHeader(data, meta.columns)) { "录制表头与元数据不一致" }
        lastComplete = header.size.toLong()
        val length = data.length()
        if (length < header.size) {
            data.seek(length)
            data.write(header, length.toInt(), header.size - length.toInt())
        } else {
            data.seek(lastComplete)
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
