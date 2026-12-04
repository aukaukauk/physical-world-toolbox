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

private val precision = MathContext(9, RoundingMode.HALF_UP)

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
        tool = p.getProperty("tool")?.let(ToolId::valueOf),
        sourceKey = p.getProperty("sourceKey"),
        title = field("title"),
        startedAtEpochMillis = field("startedAt").toLong(),
        endedAtEpochMillis = p.getProperty("endedAt")?.toLong(),
        columns = Collections.unmodifiableList(columns),
        rowCount = field("rowCount").toLong(),
        fileBytes = field("fileBytes").toLong(),
        complete = field("complete").toBooleanStrict(),
        stopReason = p.getProperty("stopReason")?.let(RecordStopReason::valueOf),
    )
}

/** 表头也可能含有带引号的换行。数据行均为数值，逐块扫描 CRLF 即可，最后一行只保留完整的。 */
internal fun recoverCsv(file: File, meta: RecordMeta): RecordMeta {
    val header = csvHeader(meta.columns)
    var rowCount = 0L
    var lastComplete = header.size.toLong()
    RandomAccessFile(file, "rw").use { data ->
        val actualHeader = ByteArray(header.size)
        val validHeader = data.length() >= header.size && run {
            data.readFully(actualHeader)
            actualHeader.contentEquals(header)
        }
        if (!validHeader) {
            // 只重建被截断的表头，不覆盖其他版本或损坏的文件。
            require(data.length() < header.size) { "录制表头与元数据不一致" }
            data.seek(0)
            data.write(header)
        } else {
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
