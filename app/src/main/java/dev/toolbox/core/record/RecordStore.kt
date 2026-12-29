package dev.toolbox.core.record

import android.content.Context
import dev.toolbox.core.catalog.ToolId
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 一条记录最多录多少：「新录制」里的数据源全选上、每条读数都记（每秒最多 100 行，一行两百多字节），录一整夜也装得下。
 *
 * @property bytes CSV 的大小上限。小于 2 的 31 次方：有的应用用 32 位整数记文件大小，再大的收不了。
 * @property attachmentBytes 附件的大小上限（和 CSV 分开算）。
 * @property attachmentQueue 附件排队的代码块最多几个（一个 RINEX 历元一个，约每秒一个）。
 */
internal data class RecordingLimits(
    val rows: Long = 100_000_000,
    val bytes: Long = 2_000_000_000,
    val queueRows: Int = 1024,
    val flushMillis: Long = 1000,
    val attachmentBytes: Long = 2_000_000_000,
    val attachmentQueue: Int = 256,
)

/** 一个进程内每个目录共用一个实例。[forApp] 为各页面返回同一个存储。同步文件操作放在 IO 线程。 */
class RecordStore internal constructor(
    private val rootDir: File,
    private val clock: () -> Long,
    private val limits: RecordingLimits,
    private val writerDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(rootDir: File, clock: () -> Long = System::currentTimeMillis) :
        this(rootDir, clock, RecordingLimits())

    private val csvDir = File(rootDir, "csv")
    private val attachDir = File(rootDir, ATTACH_DIR)
    private val byId = mutableMapOf<String, RecordMeta>()
    private val active = mutableMapOf<String, ActiveRecording>()
    private val listing = MutableStateFlow<List<RecordMeta>>(emptyList())
    val records: StateFlow<List<RecordMeta>> = listing.asStateFlow()

    init {
        Files.createDirectories(csvDir.toPath())
        Files.createDirectories(attachDir.toPath())
        recover()
    }

    private fun sidecar(id: String) = File(rootDir, "$id.properties")
    private fun csv(id: String) = File(csvDir, "$id.csv")
    private fun deletion(id: String) = File(rootDir, "$id.deleting")
    private fun attachment(id: String, extension: String) = File(attachDir, "$id.$extension")

    /**
     * 每个已开始的会话独占一个 CSV（有附件时再加一个附件文件）。返回前已经写下表头和初始元数据。
     *
     * @param attachment 可选的附件（[RecordAttachment.bytes] 忽略，从 0 开始）。
     */
    @Synchronized
    fun start(
        tool: ToolId?,
        sourceKey: String?,
        title: String,
        columns: List<RecordColumn>,
        attachment: RecordAttachment? = null,
    ): ActiveRecording {
        val copy = Collections.unmodifiableList(ArrayList(columns))
        require(copy.map { it.key }.distinct().size == copy.size) { "列标识不能重复" }
        val header = csvHeader(copy)
        require(header.size <= limits.bytes) { "表头超过文件上限" }
        val now = clock()
        val stamp = idStamp.format(Instant.ofEpochMilli(now))
        val serial = byId.keys.asSequence().filter { it.startsWith("$stamp-") }
            .mapNotNull { it.removePrefix("$stamp-").substringBefore('-').toLongOrNull(36) }.maxOrNull() ?: -1L
        val sequence = (serial + 1).toString(36).padStart(6, '0')
        // 单毫秒内按启动顺序排序。即便时钟回拨、同一毫秒内删除又重录，旧会话也不会命中新记录。
        val id = "$stamp-$sequence-${java.util.UUID.randomUUID()}"
        if (sidecar(id).exists() || csv(id).exists()) throw IOException("录制文件名冲突")

        val attached = attachment?.copy(bytes = 0)
        val attachedFile = attached?.let { attachment(id, it.extension) }
        val meta = RecordMeta(id, tool, sourceKey, title, now, null, copy, 0, header.size.toLong(), false, attachment = attached)
        // 先登记元数据。即使尚未来得及创建 CSV、附件进程就退出，恢复时也能重建空表、空附件。
        saveMeta(sidecar(id), meta)
        try {
            csv(id).writeBytes(header)
            attachedFile?.writeBytes(ByteArray(0))
        } catch (error: Exception) {
            Files.deleteIfExists(csv(id).toPath())
            attachedFile?.let { Files.deleteIfExists(it.toPath()) }
            Files.deleteIfExists(sidecar(id).toPath())
            throw error
        }
        val recording = ActiveRecording(this, csv(id), meta, limits, writerDispatcher, attachedFile)
        active[id] = recording
        byId[id] = meta
        publish()
        recording.launchWriter()
        return recording
    }

    @Synchronized
    fun rename(id: String, title: String) {
        val current = get(id)
        val updated = current.copy(title = title)
        saveMeta(sidecar(id), updated)
        update(updated)
    }

    /** 删除已经关闭的记录，重复删除无副作用。正在录制时使用 ActiveRecording.discard。 */
    @Synchronized
    fun delete(id: String) {
        if (id !in byId) return
        check(id !in active) { "请先停止或放弃正在进行的录制" }
        if (!deletion(id).exists()) {
            Files.move(sidecar(id).toPath(), deletion(id).toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
        finishDeletion(id)
        byId.remove(id)
        publish()
    }

    private fun finishDeletion(id: String) {
        Files.deleteIfExists(csv(id).toPath())
        // 附件的后缀记在旁文件里，删除到一半时旁文件可能已经改名：按记录 id 前缀找（id 里带 UUID，不会误删别的）
        attachDir.listFiles { f -> f.name.startsWith("$id.") }?.forEach { Files.deleteIfExists(it.toPath()) }
        Files.deleteIfExists(deletion(id).toPath())
    }

    @Synchronized
    fun csvFile(id: String): File = csv(get(id).id)

    /** 这条记录的附件文件；没有附件时为 null。 */
    @Synchronized
    fun attachmentFile(id: String): File? {
        val meta = get(id)
        return meta.attachment?.let { attachment(meta.id, it.extension) }
    }

    @Synchronized
    internal fun get(id: String): RecordMeta = requireNotNull(byId[id]) { "找不到录制记录" }

    /** 从旁文件重建清单。启动时自动执行，也可重复调用，当前实例仍在写的文件会跳过。 */
    @Synchronized
    fun recover() {
        val files = rootDir.listFiles() ?: throw IOException("无法读取录制目录")
        val restored = mutableMapOf<String, RecordMeta>()
        for (file in files) {
            val id = file.nameWithoutExtension
            if (id in active) continue
            when (file.extension) {
                "deleting" -> try {
                    finishDeletion(id)
                } catch (_: IOException) {
                    // 没删干净：下次启动再删
                }
                "properties" -> restore(id, file)?.let { restored[id] = it }
            }
        }
        byId.keys.retainAll(active.keys)
        byId.putAll(restored)
        publish()
    }

    /** 收拾一条记录；认不出来的返回 null，原件留着。哪一条出了问题都不耽误别的。 */
    private fun restore(id: String, file: File): RecordMeta? {
        val meta = try {
            loadMeta(file)
        } catch (_: IllegalArgumentException) {
            return null
        } catch (_: IOException) {
            return null
        }
        if (meta.complete && !csv(id).isFile) return null
        val actual = try {
            val rows = if (meta.complete || isRecovered(csv(id), meta)) meta else recoverCsv(csv(id), meta)
            rows.attachment?.let { recoverAttachment(attachment(id, it.extension), rows) } ?: rows
        } catch (_: IllegalArgumentException) {
            // 表头和登记的对不上
            return null
        } catch (_: IOException) {
            // 读写不了，例如存储满了：没录完的照样列出来，好让人删掉它腾地方
            if (meta.complete) return meta
            return meta.copy(fileBytes = csv(id).length(), stopReason = meta.stopReason ?: RecordStopReason.INTERRUPTED)
        }
        if (actual != meta) {
            try {
                saveMeta(file, actual)
            } catch (_: IOException) {
                // 存储还满着，旁文件写不进去：先照收拾好的列出来，下次启动再写
            }
        }
        return actual
    }

    /**
     * 没正常结束的这一条，上次启动时已经收拾过了：文件和登记的一样长。收拾要把整个文件读一遍（最大 2 GB），
     * 收拾完它仍然标着「未正常结束」，不认出来就每次启动都要重读。
     * 刚被中断、还没收拾的不会被错当成收拾过：旁文件里登记的长度只有表头，写进去过一行就对不上。
     */
    private fun isRecovered(csv: File, meta: RecordMeta): Boolean =
        meta.stopReason != null && csv.isFile && csv.length() == meta.fileBytes

    @Synchronized
    internal fun progress(id: String, rows: Long, bytes: Long) {
        update(get(id).copy(rowCount = rows, fileBytes = bytes))
    }

    /** 数据源断了、又好了：记进元数据。马上写旁文件，进程突然没了也还在。 */
    @Synchronized
    internal fun setGaps(id: String, gaps: List<RecordGap>) {
        if (id !in active) return
        val updated = get(id).copy(gaps = gaps)
        update(updated)
        saveMeta(sidecar(id), updated)
    }

    /** 附件写完一个单元：更新长度；[persist] 时同时写旁文件（崩溃恢复以它为准，见 [recoverAttachment]）。 */
    @Synchronized
    internal fun attachmentProgress(id: String, bytes: Long, persist: Boolean) {
        val current = get(id)
        val attachment = current.attachment ?: return
        val updated = current.copy(attachment = attachment.copy(bytes = bytes))
        if (persist) saveMeta(sidecar(id), updated)
        update(updated)
    }

    @Synchronized
    internal fun finish(id: String, rows: Long, bytes: Long, reason: RecordStopReason, attachmentBytes: Long? = null): RecordMeta {
        val before = get(id)
        val meta = before.copy(
            rowCount = rows, fileBytes = bytes, endedAtEpochMillis = clock(), complete = true, stopReason = reason,
            attachment = before.attachment?.let { a -> attachmentBytes?.let { a.copy(bytes = it) } ?: a },
        )
        saveMeta(sidecar(id), meta)
        // Unconfined 观察者可能在赋值处立即重入并删除或改名。先提交内部状态，
        // 再通知两个流，最后从最新的索引发布清单，保留观察者刚完成的更改。
        val recording = active.remove(id)
        byId[id] = meta
        recording?.updateMeta(meta)
        publish()
        return meta
    }

    /**
     * 写入失败时以文件内容为准。上次登记的（[progress]）都已经写进去了，从那里往后看：拿着锁，不能把整个文件重读一遍。
     * 即使元数据也无法写回，下次启动仍可使用最早的旁文件恢复。
     */
    @Synchronized
    internal fun writeFailed(id: String) {
        val incomplete = get(id).copy(endedAtEpochMillis = null, complete = false, stopReason = RecordStopReason.WRITE_ERROR)
        try {
            update(incomplete)
            val actual = recoverCsv(csv(id), incomplete, written = true)
            update(actual)
            saveMeta(sidecar(id), actual)
        } finally {
            active.remove(id)
        }
    }

    private fun update(meta: RecordMeta) {
        byId[meta.id] = meta
        publish()
        byId[meta.id]?.let { latest -> active[meta.id]?.updateMeta(latest) }
    }

    private fun publish() {
        listing.value = Collections.unmodifiableList(byId.values.sortedWith(
            compareByDescending<RecordMeta> { it.startedAtEpochMillis }.thenByDescending { it.id },
        ))
    }

    companion object {
        /** 附件放在记录目录下的这个子目录（FileProvider 的路径配置 `res/xml/record_paths.xml` 里登记了）。 */
        const val ATTACH_DIR = "attach"

        private val idStamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT).withZone(ZoneOffset.UTC)
        private var appStore: RecordStore? = null

        @Synchronized
        fun forApp(context: Context): RecordStore = appStore ?: RecordStore(
            File(context.applicationContext.filesDir, "records"),
        ).also { appStore = it }
    }
}
