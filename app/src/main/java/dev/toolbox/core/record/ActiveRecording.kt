package dev.toolbox.core.record

import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
) {
    private data class Row(val nanos: Long, val values: DoubleArray)

    private val id = initial.id
    private val width = initial.columns.size
    private val current = MutableStateFlow(initial)
    val meta: StateFlow<RecordMeta> = current.asStateFlow()
    private val input = Channel<Row>(limits.queueRows)
    private val closing = AtomicReference<RecordStopReason?>()
    private val finished = CompletableDeferred<RecordMeta>()

    /** 复制调用方可能复用的数组并立即入队。关闭后忽略新样本；积压满时自动收尾并注明原因。 */
    fun append(elapsedNanos: Long, values: DoubleArray) {
        if (closing.get() != null) return
        require(elapsedNanos >= 0) { "采样时间不能为负数" }
        require(values.size == width) { "数值数量与列数不符" }
        val sent = input.trySend(Row(elapsedNanos, values.copyOf()))
        if (sent.isFailure && !sent.isClosed) requestClose(RecordStopReason.BUFFER_LIMIT)
    }

    private fun requestClose(reason: RecordStopReason) {
        if (closing.compareAndSet(null, reason)) input.close()
    }

    /** 写完已经入队的样本。多个调用方可同时等待同一个结果。 */
    suspend fun stop(): RecordMeta {
        requestClose(RecordStopReason.USER)
        return finished.await()
    }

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
        // 一条记录只由一个协程顺序写文件；IO 调度器可复用线程，也允许其他记录独立运行。
        CoroutineScope(writerDispatcher).launch {
            try {
                finished.complete(writeRows())
            } catch (failure: Exception) {
                try {
                    store.writeFailed(id)
                } catch (cleanupFailure: Exception) {
                    failure.addSuppressed(cleanupFailure)
                }
                finished.completeExceptionally(failure)
            } finally {
                requestClose(RecordStopReason.WRITE_ERROR)
                input.cancel()
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun writeRows(): RecordMeta {
        var rows = 0L
        var bytes = current.value.fileBytes
        var publishedRows = 0L
        val interval = TimeUnit.MILLISECONDS.toNanos(limits.flushMillis)
        var deadline = System.nanoTime() + interval
        var reason: RecordStopReason? = if (bytes >= limits.bytes) RecordStopReason.SIZE_LIMIT else null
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
                val data = csvRow(row.nanos, row.values)
                if (data.size > limits.bytes - bytes) {
                    reason = RecordStopReason.SIZE_LIMIT
                } else {
                    if (rows == publishedRows) deadline = System.nanoTime() + interval
                    output.write(data)
                    rows++
                    bytes += data.size
                    reason = when {
                        rows == limits.rows -> RecordStopReason.ROW_LIMIT
                        bytes == limits.bytes -> RecordStopReason.SIZE_LIMIT
                        else -> null
                    }
                }
            }
            if (reason != null) requestClose(reason)
        }
        return store.finish(id, rows, bytes, reason ?: closing.get() ?: RecordStopReason.USER)
    }
}
