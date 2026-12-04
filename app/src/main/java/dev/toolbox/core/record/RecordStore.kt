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

internal data class RecordingLimits(
    val rows: Long = 20_000_000,
    val bytes: Long = 200_000_000,
    val queueRows: Int = 1024,
    val flushMillis: Long = 1000,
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
    private val byId = mutableMapOf<String, RecordMeta>()
    private val active = mutableMapOf<String, ActiveRecording>()
    private val listing = MutableStateFlow<List<RecordMeta>>(emptyList())
    val records: StateFlow<List<RecordMeta>> = listing.asStateFlow()

    init {
        Files.createDirectories(csvDir.toPath())
        recover()
    }

    private fun sidecar(id: String) = File(rootDir, "$id.properties")
    private fun csv(id: String) = File(csvDir, "$id.csv")
    private fun deletion(id: String) = File(rootDir, "$id.deleting")

    /** 每个已开始的会话独占一个 CSV。返回前已经写下表头和初始元数据。 */
    @Synchronized
    fun start(tool: ToolId?, sourceKey: String?, title: String, columns: List<RecordColumn>): ActiveRecording {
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

        val meta = RecordMeta(id, tool, sourceKey, title, now, null, copy, 0, header.size.toLong(), false)
        // 先登记元数据。即使尚未来得及创建 CSV 进程就退出，恢复时也能重建空表。
        saveMeta(sidecar(id), meta)
        try {
            csv(id).writeBytes(header)
        } catch (error: Exception) {
            Files.deleteIfExists(csv(id).toPath())
            Files.deleteIfExists(sidecar(id).toPath())
            throw error
        }
        val recording = ActiveRecording(this, csv(id), meta, limits, writerDispatcher)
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
        Files.deleteIfExists(deletion(id).toPath())
    }

    @Synchronized
    fun csvFile(id: String): File = csv(get(id).id)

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
                "deleting" -> finishDeletion(id)
                "properties" -> {
                    val meta = try {
                        loadMeta(file)
                    } catch (_: IllegalArgumentException) {
                        // 保留无法识别的旁文件，其他记录仍应可见。
                        continue
                    }
                    if (meta.complete && !csv(id).isFile) continue
                    val actual = try {
                        if (meta.complete) meta else recoverCsv(csv(id), meta)
                    } catch (_: IllegalArgumentException) {
                        // 表头格式不匹配时保留原件，继续恢复其他记录。
                        continue
                    }
                    if (actual != meta) saveMeta(file, actual)
                    restored[id] = actual
                }
            }
        }
        byId.keys.retainAll(active.keys)
        byId.putAll(restored)
        publish()
    }

    @Synchronized
    internal fun progress(id: String, rows: Long, bytes: Long) {
        update(get(id).copy(rowCount = rows, fileBytes = bytes))
    }

    @Synchronized
    internal fun finish(id: String, rows: Long, bytes: Long, reason: RecordStopReason): RecordMeta {
        val meta = get(id).copy(
            rowCount = rows, fileBytes = bytes, endedAtEpochMillis = clock(), complete = true, stopReason = reason,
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

    /** 写入失败时以文件内容为准。即使元数据也无法写回，下次启动仍可使用最早的旁文件恢复。 */
    @Synchronized
    internal fun writeFailed(id: String) {
        val incomplete = get(id).copy(endedAtEpochMillis = null, complete = false, stopReason = RecordStopReason.WRITE_ERROR)
        try {
            update(incomplete)
            val actual = recoverCsv(csv(id), incomplete)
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
        private val idStamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS", Locale.ROOT).withZone(ZoneOffset.UTC)
        private var appStore: RecordStore? = null

        @Synchronized
        fun forApp(context: Context): RecordStore = appStore ?: RecordStore(
            File(context.applicationContext.filesDir, "records"),
        ).also { appStore = it }
    }
}
