package dev.toolbox.feature.records

import dev.toolbox.core.record.RecordMeta
import dev.toolbox.core.record.RecordStatus
import dev.toolbox.core.record.status
import java.io.File
import java.lang.ref.SoftReference
import java.util.concurrent.atomic.AtomicReference

/**
 * 退出详情页再打开同一条，复用最后一次扫出来的曲线。只留一条大文件的结果，内存紧张时可以回收。
 * 只用于本应用私有、已正常结束、之后不会再写的记录。重新加载清单或改名后元数据实例变了，重新读。
 */
internal object RecentPreview {
    private const val MIN_BYTES = 16L * 1024 * 1024
    private const val MAX_COLUMNS = 24 // 每列 8000 × (8 + 8 + 4) 字节，合计不超过 3.84 MB，另有占用标记及数组头。
    private class Entry(val meta: RecordMeta, val file: File, val modified: Long, val preview: RecordPreview)
    private val latest = AtomicReference<SoftReference<Entry>?>()

    suspend fun read(file: File, meta: RecordMeta): RecordPreview {
        meta.csvChange?.let { return CsvPreviewReader.read(file, meta.columns, limitBytes = it.previewBytes) }
        if (meta.status != RecordStatus.COMPLETE || meta.fileBytes < MIN_BYTES || meta.columns.size > MAX_COLUMNS ||
            file.length() != meta.fileBytes
        ) return CsvPreviewReader.read(file, meta.columns)

        val modified = file.lastModified()
        val hit = latest.get()?.get()
        if (hit != null && hit.meta === meta && hit.file == file && hit.modified == modified) return hit.preview
        val preview = CsvPreviewReader.read(file, meta.columns)
        if (preview.rows == meta.rowCount && file.length() == meta.fileBytes && file.lastModified() == modified) {
            latest.set(SoftReference(Entry(meta, file, modified, preview)))
        }
        return preview
    }

    fun forget(id: String) {
        val ref = latest.get() ?: return
        if (ref.get()?.meta?.id == id) latest.compareAndSet(ref, null)
    }
}
