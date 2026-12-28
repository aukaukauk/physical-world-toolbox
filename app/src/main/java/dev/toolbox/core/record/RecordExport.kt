package dev.toolbox.core.record

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmm", Locale.ROOT)
private val invalidNameChars = Regex("""[\p{Cntrl}<>:"/\\|?*]+""")

/** 建议的下载文件名。为扩展名和日期预留空间，避免长中文标题超出文件系统的字节限制。 */
fun RecordStore.suggestedFileName(id: String): String = fileNameFor(get(id), "csv")

/** 附件的建议文件名：和 CSV 同一个「标题_日期时间」，后缀用附件的（RINEX 观测文件是 `.obs`）。没有附件时为 null。 */
fun RecordStore.suggestedAttachmentName(id: String): String? {
    val meta = get(id)
    return meta.attachment?.let { fileNameFor(meta, it.extension) }
}

private fun fileNameFor(meta: RecordMeta, extension: String): String {
    val cleaned = meta.title.replace(invalidNameChars, "_").trim(' ', '.', '_')
    val title = cleaned.codePoints().limit(55).toArray().let { String(it, 0, it.size) }.ifEmpty { "录制" }
    val time = stamp.format(Instant.ofEpochMilli(meta.startedAtEpochMillis).atZone(ZoneId.systemDefault()))
    return "${title}_$time.$extension"
}

/** 分享附件（同 [shareIntent]，MIME 类型用附件登记的）。没有附件时抛 [IllegalArgumentException]。 */
fun RecordStore.attachmentShareIntent(context: Context, id: String): Intent {
    val meta = get(id)
    val attachment = requireNotNull(meta.attachment) { "这条记录没有附件" }
    val file = requireNotNull(attachmentFile(id))
    val fileName = fileNameFor(meta, attachment.extension)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.records", file, fileName)
    return Intent(Intent.ACTION_SEND).apply {
        type = attachment.mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(fileName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** 把附件复制到 ACTION_CREATE_DOCUMENT 选中的位置。调用方在 IO 线程执行。 */
fun RecordStore.copyAttachmentTo(contentResolver: ContentResolver, id: String, target: Uri) {
    val file = attachmentFile(id) ?: throw IOException("这条记录没有附件")
    file.inputStream().use { input ->
        val output = contentResolver.openOutputStream(target, "wt") ?: throw IOException("无法打开目标文件")
        output.use { input.copyTo(it) }
    }
}

/** 使用临时只读授权分享选中的 CSV。接收应用看到的文件名来自 [suggestedFileName]。 */
fun RecordStore.shareIntent(context: Context, id: String): Intent {
    val fileName = suggestedFileName(id)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.records", csvFile(id), fileName)
    return Intent(Intent.ACTION_SEND).apply {
        type = "text/csv"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(fileName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** 一次分享好几条：各条的 CSV，有附件的连附件一起。只有一个文件时和 [shareIntent] 一样。 */
fun RecordStore.shareIntent(context: Context, ids: List<String>): Intent {
    val files = ids.flatMap { id ->
        val meta = get(id)
        val authority = "${context.packageName}.records"
        val csv = suggestedFileName(id).let { it to FileProvider.getUriForFile(context, authority, csvFile(id), it) }
        val attachment = meta.attachment?.let { a ->
            attachmentFile(id)?.let { file -> fileNameFor(meta, a.extension).let { it to FileProvider.getUriForFile(context, authority, file, it) } }
        }
        listOfNotNull(csv, attachment)
    }
    require(files.isNotEmpty()) { "没有要分享的记录" }
    if (files.size == 1) return shareIntent(context, ids.first())
    val uris = ArrayList(files.map { it.second })
    return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        type = if (files.size == ids.size) "text/csv" else "*/*"
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        clipData = ClipData.newRawUri(files.first().first, uris.first()).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** 复制到 ACTION_CREATE_DOCUMENT 选中的位置。调用方在 IO 线程执行。 */
fun RecordStore.copyTo(contentResolver: ContentResolver, id: String, target: Uri) {
    csvFile(id).inputStream().use { input ->
        val output = contentResolver.openOutputStream(target, "wt") ?: throw IOException("无法打开目标文件")
        output.use { input.copyTo(it) }
    }
}
