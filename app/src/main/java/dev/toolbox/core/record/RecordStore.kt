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
 * @property checkpointBytes 已冲刷的数据每跨过多少字节就保存一次行数和偏移，只影响异常退出后的重读量。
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
    val checkpointBytes: Long = 16L * 1024 * 1024,
)

/** 最新一条更新时共享其余行，旧清单仍能独立读取。历史部分必须只读，不串起历次更新。 */
internal class LatestAndHistory<T>(val latest: T, val history: List<T>) : AbstractList<T>(), RandomAccess {
    override val size: Int get() = history.size + 1
    override fun get(index: Int): T = if (index == 0) latest else history[index - 1]

    // 同一份只读历史，第一条也没变时 StateFlow 不必逐行比较。
    override fun equals(other: Any?): Boolean =
        if (other is LatestAndHistory<*> && history === other.history) latest == other.latest else super.equals(other)

    override fun hashCode(): Int = super.hashCode()
}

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
    private var pendingFinish = false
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
        val prefix = "$stamp-"
        val serial = byId.keys.asSequence().filter { it.startsWith(prefix) }
            .mapNotNull { it.removePrefix(prefix).substringBefore('-').toLongOrNull(36) }.maxOrNull() ?: -1L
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
        if (deletion(id).exists()) throw IOException("记录尚未删完，不能改名")
        val updated = current.copy(title = title, customTitle = true)
        saveMeta(sidecar(id), updated)
        update(updated)
    }

    /** 删除已经关闭的记录，重复删除无副作用。正在录制时使用 ActiveRecording.discard。 */
    @Synchronized
    fun delete(id: String) {
        if (id !in byId) return
        check(id !in active) { "请先停止或放弃正在进行的录制" }
        val files = attachmentsFor(setOf(id))
        removeClosed(id, files[id].orEmpty())
        publish(onlyRemoved = true)
    }

    /**
     * 多选只读一次附件目录。每组最多处理 [DELETE_BATCH] 条，发布一次清单后交还锁，
     * 给录制进度和刚写完的记录留机会。失败的 id 交给列表页提示，其余的照删。
     */
    internal fun deleteSelected(ids: Set<String>): Set<String> {
        if (ids.isEmpty()) return emptySet()
        // 目标都是已关闭的记录，一个 id 不会再交给新会话。每组仍在锁内核实状态。
        val files = tryStorage { attachmentsFor(ids) } ?: return ids
        val failed = mutableSetOf<String>()
        for (batch in ids.chunked(DELETE_BATCH)) {
            synchronized(this) {
                val previous = byId.size
                try {
                    for (id in batch) {
                        if (id !in byId) continue
                        if (id in active || tryStorage { removeClosed(id, files[id].orEmpty()) } == null) {
                            failed.add(id)
                        }
                    }
                } finally {
                    if (byId.size != previous) publish(onlyRemoved = true)
                }
            }
        }
        return failed
    }

    /** 多选和启动恢复按条继续。只处理文件系统错误，其他异常仍向外传。 */
    private inline fun <T : Any> tryStorage(block: () -> T): T? = try {
        block()
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    /** 目录读不到时先不移动旁文件。把空目录和读取失败分开，不能丢下附件就算成功。 */
    private fun attachmentsFor(ids: Set<String>): Map<String, List<File>> {
        val names = attachDir.list() ?: throw IOException("无法读取录制附件目录")
        if (ids.size == 1) {
            val id = ids.first()
            val prefix = "$id."
            val matches = names.filter { it.startsWith(prefix) }.map { File(attachDir, it) }
            return mapOf(id to matches)
        }
        val files = mutableMapOf<String, MutableList<File>>()
        for (name in names) {
            // 与原来逐个 startsWith("$id.") 相同，保留多段后缀及旧 id 中带点的情况。
            var dot = name.indexOf('.')
            while (dot >= 0) {
                val id = name.substring(0, dot)
                if (id in ids) files.getOrPut(id) { mutableListOf() }.add(File(attachDir, name))
                dot = name.indexOf('.', dot + 1)
            }
        }
        return files
    }

    /** 只在持有锁且确认记录已关闭时调用。逐条保留原来的原子删除标记。 */
    private fun removeClosed(id: String, files: List<File>) {
        if (!deletion(id).exists()) {
            Files.move(sidecar(id).toPath(), deletion(id).toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
        finishDeletion(id, files)
        byId.remove(id)
    }

    private fun finishDeletion(id: String, files: List<File>) {
        // 附件没删掉时尽量保留主数据，留下删除标记，允许重试。
        files.forEach { Files.deleteIfExists(it.toPath()) }
        Files.deleteIfExists(csv(id).toPath())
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
        val deleting = mutableSetOf<String>()
        for (file in files) {
            val id = file.nameWithoutExtension
            if (id in active) continue
            when (file.extension) {
                "deleting" -> deleting.add(id)
                "properties" -> restore(id, file)?.let { restored[id] = it }
            }
        }
        if (deleting.isNotEmpty()) finishPending(deleting)
        byId.keys.retainAll(active.keys)
        byId.putAll(restored)
        publish()
    }

    /** 上次中断的删除共用一次扫描。附件目录不可读时保留整个标记，下次启动再试。 */
    private fun finishPending(ids: Set<String>) {
        val files = tryStorage { attachmentsFor(ids) } ?: return
        ids.forEach { id -> tryStorage { finishDeletion(id, files[id].orEmpty()) } }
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
        val data = csv(id)
        if (meta.complete && !data.isFile) return null
        val checked = if (meta.complete) checkClosedCsv(data, meta) else meta
        val actual = try {
            val rows = if (meta.complete || isRecovered(data, meta)) checked else recoverCsv(data, meta, checkpoint = true)
            rows.attachment?.let { recoverAttachment(attachment(id, it.extension), rows) } ?: rows
        } catch (_: IllegalArgumentException) {
            // 表头和登记的对不上
            return null
        } catch (_: IOException) {
            // 读写不了，例如存储满了：没录完的照样列出来，好让人删掉它腾地方
            if (meta.complete) return checked
            return meta.copy(fileBytes = data.length(), stopReason = meta.stopReason ?: RecordStopReason.INTERRUPTED)
        }
        if (actual.forStorage() != meta) {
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
     * 刚被中断、还没收拾的没有 stopReason，即使最后一次冲刷的长度正好和文件一样也会检查尾部。
     */
    private fun isRecovered(csv: File, meta: RecordMeta): Boolean =
        meta.stopReason != null && csv.isFile && csv.length() == meta.fileBytes

    @Synchronized
    internal fun progress(id: String, rows: Long, bytes: Long) {
        val before = get(id)
        val current = before.copy(rowCount = rows, fileBytes = bytes)
        // 只在 CSV 已冲刷且跨过设定的字节边界后保存进度。下次进程启动只需数尾部的行。
        // 旁文件写不进时保留旧的进度：恢复会多读一些，不能因此停录。
        if (bytes / limits.checkpointBytes > before.fileBytes / limits.checkpointBytes) {
            try {
                saveProgress(sidecar(id), current)
            } catch (_: IOException) {
                // 下一次跨过边界时再试
            }
        }
        update(current)
    }

    /** 数据源断了、又好了：记进元数据。马上写旁文件，进程突然没了也还在。 */
    @Synchronized
    internal fun setGaps(id: String, gaps: List<RecordGap>) {
        if (id !in active) return
        val updated = get(id).copy(gaps = gaps)
        // 写完再通知：观察者可能当场改名，不能在它返回后用旧标题覆盖。写入失败也保留缺口，收尾时再写。
        try {
            saveMeta(sidecar(id), updated)
        } finally {
            update(updated)
        }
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
        closeAndPublish(meta)
        return meta
    }

    private fun closeAndPublish(meta: RecordMeta) {
        val id = meta.id
        // Unconfined 观察者可能在赋值处立即重入并删除或改名。先提交内部状态，
        // 再通知两个流，最后从最新的索引发布清单，保留观察者刚完成的更改。
        val recording = active.remove(id)
        byId[id] = meta
        pendingFinish = true
        recording?.updateMeta(meta)
        publish()
    }

    /**
     * 写入失败时以文件内容为准。上次登记的（[progress]）都已经写进去了，从那里往后看：拿着锁，不能把整个文件重读一遍。
     * 即使元数据也无法写回，下次启动仍可使用最早的旁文件恢复。
     */
    @Synchronized
    internal fun writeFailed(id: String) {
        val incomplete = get(id).copy(endedAtEpochMillis = null, complete = false, stopReason = RecordStopReason.WRITE_ERROR)
        var actual = incomplete
        try {
            actual = recoverCsv(csv(id), incomplete, written = true)
            saveMeta(sidecar(id), actual)
        } finally {
            // 收尾失败也只发一次终态，观察者此时便能改名或删除。连 CSV 也读不出时保留最后一次冲刷的数值。
            closeAndPublish(actual)
        }
    }

    private fun update(meta: RecordMeta) {
        byId[meta.id] = meta
        // 改进度或标题不改开始时间。只有第一条变了，后面的顺序和内容都不用动。
        // finish 的同步观察者可能重入，此时还有一条终态没发布，须重建整份清单。
        val old = listing.value
        val changed = when {
            pendingFinish -> null
            old is LatestAndHistory && old.latest.id == meta.id -> LatestAndHistory(meta, old.history)
            old is ActiveRows -> old.replace(meta) { it.id == meta.id }
            else -> null
        }
        if (changed == null) publish() else listing.value = changed
        byId[meta.id]?.let { latest -> active[meta.id]?.updateMeta(latest) }
    }

    private fun publish(onlyRemoved: Boolean = false) {
        // 删除不改变余下记录的相对顺序。若 finish 的回调重入，仍以 byId 中未发布的终态为准。
        val sorted = Collections.unmodifiableList(
            if (onlyRemoved && !pendingFinish) listing.value.filterTo(ArrayList(byId.size)) { it.id in byId }
            else byId.values.sortedWith(compareByDescending<RecordMeta> { it.startedAtEpochMillis }.thenByDescending { it.id }),
        )
        pendingFinish = false
        listing.value = when {
            sorted.isEmpty() -> sorted
            // 第一次录制还没有历史。和有历史时共用进度更新路径，避免每秒重排和包装单行清单。
            sorted.size == 1 -> LatestAndHistory(sorted.first(), emptyList())
            active.isNotEmpty() && (active.size > 1 || sorted.first().id !in active) ->
                ActiveRows.of(sorted) { it.id in active } ?: sorted
            else -> LatestAndHistory(sorted.first(), sorted.subList(1, sorted.size))
        }
    }

    companion object {
        /** 附件放在记录目录下的这个子目录（FileProvider 的路径配置 `res/xml/record_paths.xml` 里登记了）。 */
        const val ATTACH_DIR = "attach"

        private const val DELETE_BATCH = 16
        private val idStamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT).withZone(ZoneOffset.UTC)
        private var appStore: RecordStore? = null

        @Synchronized
        fun forApp(context: Context): RecordStore = appStore ?: RecordStore(
            File(context.applicationContext.filesDir, "records"),
        ).also { appStore = it }
    }
}
