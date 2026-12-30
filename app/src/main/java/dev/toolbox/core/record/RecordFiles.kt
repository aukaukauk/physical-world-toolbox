package dev.toolbox.core.record

import dev.toolbox.core.catalog.ToolId
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Collections
import java.util.Properties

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

/** 单独要一行时返回独立数组。连续写文件在协程内复用同一个 [CsvRowEncoder]。 */
internal fun csvRow(elapsedNanos: Long, values: DoubleArray): ByteArray {
    val encoder = CsvRowEncoder(values.size)
    val length = encoder.encode(elapsedNanos, values)
    return encoder.bytes.copyOf(length)
}

internal fun saveMeta(file: File, record: RecordMeta) {
    val meta = record.forStorage()
    val p = Properties()
    p.setProperty("id", meta.id)
    meta.tool?.let { p.setProperty("tool", it.name) }
    meta.sourceKey?.let { p.setProperty("sourceKey", it) }
    p.setProperty("title", meta.title)
    if (meta.customTitle) p.setProperty("customTitle", "true")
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

/**
 * 只有行数、长度在变时，追加一条旧版读取器也能忽略的属性。一次正常录制最多 119 条，
 * 改名、记缺口、收尾或恢复时仍整份原子替换。附件长度另有提交边界，不混进这里。
 * 上次整份替换留下了临时文件时，也按完整元数据重写。
 */
internal fun saveProgress(file: File, meta: RecordMeta) {
    if (meta.attachment != null || meta.gaps.isNotEmpty() || meta.complete || meta.stopReason != null ||
        !file.isFile || File(file.parentFile, file.name + ".tmp").exists()
    ) {
        saveMeta(file, meta)
        return
    }
    // 开头的换行隔开上次可能没写完的尾巴。每条都有独立的键，截到任意一字节都不会覆盖上一条。
    val pair = "${meta.fileBytes}/${meta.rowCount}"
    file.appendText("\nflushed.$pair.known=$pair\n", Charsets.US_ASCII)
}

/** 只认键和值都完整且相互吻合的最后一条。CSV 仍由 [recoverCsv] 核对长度和换行位置。 */
private fun RecordMeta.withProgress(properties: Properties): RecordMeta {
    if (complete || stopReason != null || attachment != null || gaps.isNotEmpty()) return this
    var bytes = fileBytes
    var rows = rowCount
    for ((key, value) in properties) {
        if (key !is String || !key.startsWith("flushed.") || value !is String || key != "flushed.$value.known") continue
        val size = value.substringBefore('/').toLongOrNull() ?: continue
        val count = value.substringAfter('/', "").toLongOrNull() ?: continue
        if (size > bytes && count > rows) {
            bytes = size
            rows = count
        }
    }
    return if (bytes == fileBytes) this else copy(rowCount = rows, fileBytes = bytes)
}

internal fun loadMeta(file: File): RecordMeta {
    val p = Properties().apply { file.bufferedReader(Charsets.UTF_8).use(::load) }
    fun field(name: String): String = requireNotNull(p.getProperty(name)) { "元数据缺少 $name" }
    require(field("id") == file.nameWithoutExtension) { "录制文件标识不匹配" }
    // 每列至少有两个不同的字段（key 和 label）。先用文件里实际读到的属性数检查，再按列数分配。
    val count = field("columns").toInt()
    require(count in 0..p.size / 2) { "录制列数和元数据不匹配" }
    val columns = List(count) { i ->
        RecordColumn(field("column.$i.key"), field("column.$i.label"), p.getProperty("column.$i.unit"))
    }
    return RecordMeta(
        id = field("id"),
        // 录它的工具后来从目录里删掉了：不认工具，记录照样列出来，来源按 sourceKey 算
        tool = p.getProperty("tool")?.let { name -> ToolId.entries.firstOrNull { it.name == name } },
        sourceKey = p.getProperty("sourceKey"),
        title = field("title"),
        customTitle = p.getProperty("customTitle") == "true",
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
    ).withProgress(p)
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
 * @param written 本进程刚冲刷过的行数和长度，可以直接使用。
 * @param checkpoint 重启后尝试接着旁文件登记的进度往下数。只信仍在录制的进度，而且要核对行尾。
 */
internal fun recoverCsv(file: File, meta: RecordMeta, written: Boolean = false, checkpoint: Boolean = false): RecordMeta {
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
            // 一行至少有「0.000000」、每列前的逗号和 CRLF。文件比进度短、边界不是行尾、
            // 或上次已经修复过而长度又变了，都从头数。核对失败后把读指针放回表头后面。
            val resumed = checkpoint && !meta.complete && meta.stopReason == null &&
                meta.fileBytes in lastComplete..data.length() &&
                meta.rowCount in 1..((meta.fileBytes - lastComplete) / (10L + meta.columns.size)) &&
                run {
                    data.seek(meta.fileBytes - 2)
                    data.read() == 13 && data.read() == 10
                }
            if (resumed || (written && meta.fileBytes in lastComplete..data.length())) {
                rowCount = meta.rowCount
                lastComplete = meta.fileBytes
            }
            val tail = completeRows(data, lastComplete, data.length())
            rowCount += tail.rows
            lastComplete = tail.bytes
        }
        if (data.length() != lastComplete) data.setLength(lastComplete)
    }
    return meta.copy(
        rowCount = rowCount, fileBytes = lastComplete, complete = false, endedAtEpochMillis = null,
        stopReason = if (meta.stopReason == RecordStopReason.WRITE_ERROR) meta.stopReason else RecordStopReason.INTERRUPTED,
    )
}

/** 正常收尾的文件只核对大小。异常时只读，按已登记的范围数完整行，既不补写表头，也不截尾。 */
internal fun checkClosedCsv(file: File, meta: RecordMeta): RecordMeta {
    val bytes = file.length()
    if (bytes == meta.fileBytes) return meta
    val header = csvHeader(meta.columns)
    val limit = minOf(bytes, meta.fileBytes)
    val readable = try {
        if (limit < header.size) null else RandomAccessFile(file, "r").use { data ->
            val prefix = ByteArray(header.size)
            data.readFully(prefix)
            if (prefix.contentEquals(header)) completeRows(data, header.size.toLong(), limit) else null
        }
    } catch (_: IOException) {
        // 无法确认内容时不冒充完整记录。下次重开仍按原登记重试。
        null
    }
    return meta.copy(
        rowCount = readable?.rows ?: 0,
        fileBytes = bytes,
        csvChange = CsvChange(meta.fileBytes, meta.rowCount, readable?.bytes ?: 0),
    )
}

private data class CompleteRows(val rows: Long, val bytes: Long)

/** 从表头或上一个已知行尾读到指定边界。列名里可以有换行，不能从文件开头数。 */
private fun completeRows(data: RandomAccessFile, from: Long, until: Long): CompleteRows {
    data.seek(from)
    var position = from
    var lastComplete = from
    var rows = 0L
    var cr = false
    if (from >= until) return CompleteRows(0, from)
    val buffer = ByteArray(minOf(64 * 1024L, until - from).toInt())
    while (position < until) {
        val size = data.read(buffer, 0, minOf(buffer.size.toLong(), until - position).toInt())
        if (size < 0) break
        for (i in 0 until size) {
            position++
            val b = buffer[i].toInt()
            if (cr && b == 10) {
                rows++
                lastComplete = position
            }
            cr = b == 13
        }
    }
    return CompleteRows(rows, lastComplete)
}
