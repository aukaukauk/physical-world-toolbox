package dev.toolbox.core.record

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

class ActiveRecording internal constructor(
    private val store: RecordStore,
    private val csv: File,
    initial: RecordMeta,
    private val limits: RecordingLimits,
    private val writerDispatcher: CoroutineDispatcher,
    private val attachmentFile: File? = null,
) {
    private data class Row(val nanos: Long, val values: DoubleArray)

    private val id = initial.id
    private val width = initial.columns.size
    private val current = MutableStateFlow(initial)
    val meta: StateFlow<RecordMeta> = current.asStateFlow()
    private val input = Channel<Row>(limits.queueRows)
    private val attachmentInput: Channel<(AttachmentSink) -> Unit>? =
        attachmentFile?.let { Channel(limits.attachmentQueue) }
    private val closing = AtomicReference<RecordStopReason?>()
    private val attachmentStop = AtomicReference<RecordStopReason?>()
    private val finished = CompletableDeferred<RecordMeta>()

    /** 复制调用方可能复用的数组并立即入队。关闭后忽略新样本；积压满时自动收尾并注明原因。 */
    fun append(elapsedNanos: Long, values: DoubleArray) {
        if (closing.get() != null) return
        require(elapsedNanos >= 0) { "采样时间不能为负数" }
        require(values.size == width) { "数值数量与列数不符" }
        val sent = input.trySend(Row(elapsedNanos, values.copyOf()))
        if (sent.isFailure && !sent.isClosed) requestClose(RecordStopReason.BUFFER_LIMIT)
    }

    /**
     * 往附件里写一个完整单元：[block] 排队后在写盘协程上执行（不阻塞调用方，按调用顺序一个接一个）。
     * 没有附件、已经关闭时忽略；积压满时和 [append] 一样自动收尾（`BUFFER_LIMIT`）。见 [AttachmentSink]。
     */
    fun appendAttachment(block: (AttachmentSink) -> Unit) {
        val channel = attachmentInput ?: return
        if (closing.get() != null) return
        val sent = channel.trySend(block)
        if (sent.isFailure && !sent.isClosed) requestClose(RecordStopReason.BUFFER_LIMIT)
    }

    private fun requestClose(reason: RecordStopReason) {
        if (closing.compareAndSet(null, reason)) {
            input.close()
            attachmentInput?.close()
        }
    }

    /** 写完已经入队的样本。多个调用方可同时等待同一个结果。[reason] 写进元数据；已经在收尾的不改。 */
    suspend fun stop(reason: RecordStopReason = RecordStopReason.USER): RecordMeta {
        requestClose(reason)
        return finished.await()
    }

    internal fun setGaps(gaps: List<RecordGap>) = store.setGaps(id, gaps)

    /** 结束并删除。发起删除后，即使所在页面的协程被取消也会完成清理。 */
    suspend fun discard() = withContext(NonCancellable + Dispatchers.IO) {
        try {
            stop()
        } finally {
            store.delete(id)
        }
    }

    internal fun updateMeta(value: RecordMeta) {
        current.value = value
    }

    internal fun launchWriter() {
        // 一条记录只由一个协程顺序写 CSV；附件另有一个协程顺序写，两者都结束后才收尾。
        CoroutineScope(writerDispatcher).launch {
            val attachment: Deferred<Long>? = attachmentFile?.let { file -> async { writeAttachment(file) } }
            try {
                val (rows, bytes, reason) = writeRows()
                // CSV 先停（到了上限）时也要让附件停下，再等它把排队的写完
                requestClose(reason)
                val attachmentBytes = attachment?.await()
                // 附件出的问题（到了上限、写盘出错）优先于 CSV 这边的原因
                finished.complete(store.finish(id, rows, bytes, attachmentStop.get() ?: reason, attachmentBytes))
            } catch (failure: Exception) {
                requestClose(RecordStopReason.WRITE_ERROR)
                try {
                    attachment?.await()
                    store.writeFailed(id)
                } catch (cleanupFailure: Exception) {
                    failure.addSuppressed(cleanupFailure)
                }
                finished.completeExceptionally(failure)
            } finally {
                requestClose(RecordStopReason.WRITE_ERROR)
                input.cancel()
                attachmentInput?.cancel()
            }
        }
    }

    /**
     * 附件的写盘协程：逐个执行排队的代码块，每块结束后登记长度（旁文件最多每 [RecordingLimits.flushMillis] 写一次），
     * 返回最后的长度。块失败时截回块开始时的长度：到了上限按 `ATTACHMENT_LIMIT` 收尾，其余错误按 `WRITE_ERROR`。
     */
    private suspend fun writeAttachment(file: File): Long {
        val channel = requireNotNull(attachmentInput)
        val interval = TimeUnit.MILLISECONDS.toNanos(limits.flushMillis)
        var committed = 0L
        // 不往外抛：抛出去会连带取消写 CSV 的协程。出错时记下原因、让整条录制收尾
        fun fail(reason: RecordStopReason) {
            attachmentStop.compareAndSet(null, reason)
            requestClose(reason)
        }
        try {
            RandomAccessFile(file, "rw").use { raf ->
                val sink = FileAttachmentSink(raf, limits.attachmentBytes)
                committed = sink.size
                var savedAt = System.nanoTime()
                for (block in channel) {
                    val before = sink.size
                    val error: RecordStopReason? = try {
                        block(sink)
                        null
                    } catch (_: AttachmentLimitException) {
                        RecordStopReason.ATTACHMENT_LIMIT
                    } catch (_: Exception) {
                        RecordStopReason.WRITE_ERROR
                    }
                    if (error != null) {
                        runCatching { sink.truncate(before) }
                        fail(error)
                        break
                    }
                    if (sink.size != before) {
                        committed = sink.size
                        val now = System.nanoTime()
                        val persist = now - savedAt >= interval
                        if (persist) savedAt = now
                        store.attachmentProgress(id, committed, persist)
                    }
                }
            }
        } catch (_: Exception) {
            fail(RecordStopReason.WRITE_ERROR)
        }
        return committed
    }

    private data class RowsResult(val rows: Long, val bytes: Long, val reason: RecordStopReason)

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun writeRows(): RowsResult {
        var rows = 0L
        var bytes = current.value.fileBytes
        var publishedRows = 0L
        val interval = TimeUnit.MILLISECONDS.toNanos(limits.flushMillis)
        var deadline = System.nanoTime() + interval
        var reason: RecordStopReason? = if (bytes >= limits.bytes) RecordStopReason.SIZE_LIMIT else null
        val encoder = CsvRowEncoder(width)
        FileOutputStream(csv, true).buffered().use { output ->
            while (reason == null) {
                val remaining = deadline - System.nanoTime()
                if (rows != publishedRows && remaining <= 0) {
                    output.flush()
                    store.progress(id, rows, bytes)
                    publishedRows = rows
                    deadline = System.nanoTime() + interval
                }
                var next = input.tryReceive()
                if (next.isFailure && !next.isClosed) {
                    next = if (rows == publishedRows) {
                        input.receiveCatching()
                    } else {
                        // 即使最后一个样本之后没有任何输入，也会按到期时间冲刷缓冲区。
                        val waitMillis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).coerceAtLeast(1)
                        select<ChannelResult<Row>?> {
                            input.onReceiveCatching { it }
                            onTimeout(waitMillis) { null }
                        } ?: continue
                    }
                }
                val row = next.getOrNull() ?: break
                val size = encoder.encode(row.nanos, row.values)
                if (size > limits.bytes - bytes) {
                    reason = RecordStopReason.SIZE_LIMIT
                } else {
                    if (rows == publishedRows) deadline = System.nanoTime() + interval
                    output.write(encoder.bytes, 0, size)
                    rows++
                    bytes += size
                    reason = when {
                        rows == limits.rows -> RecordStopReason.ROW_LIMIT
                        bytes == limits.bytes -> RecordStopReason.SIZE_LIMIT
                        else -> null
                    }
                }
            }
            reason?.let(::requestClose)
        }
        return RowsResult(rows, bytes, reason ?: closing.get() ?: RecordStopReason.USER)
    }
}
