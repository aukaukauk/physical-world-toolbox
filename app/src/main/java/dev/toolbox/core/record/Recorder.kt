package dev.toolbox.core.record

import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.source.DisplayFrameClock
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 录制器对外的状态。界面（[dev.toolbox.ui.components.RecordingActionRow]）直接按它画按钮和提示。 */
sealed interface RecorderState {
    /** 没在录。 */
    data object Idle : RecorderState

    /** 点了录制，正在建文件（第一次还要读盘），很快就会变成 [Recording] 或 [Failed]。 */
    data object Starting : RecorderState

    /**
     * 正在录。[elapsedNanos] 从开始算起，约每 [Recorder.TICK_MILLIS] 更新一次；[rows] 是已经交给写盘的行数，
     * [bytes] 是已经写进文件的大小（写盘每秒冲刷一次，所以比行数慢一点）；[attachmentBytes] 是附件已经写完的大小
     * （没有附件为 0）。
     */
    data class Recording(
        val recordId: String,
        val elapsedNanos: Long,
        val rows: Long,
        val bytes: Long,
        val attachmentBytes: Long = 0,
    ) : RecorderState

    /** 停下了，正在把排队的行写完。 */
    data class Saving(val recordId: String) : RecorderState

    /**
     * 已保存。[reason] 是存储层记下的结束原因（用户停止 = `USER`；数据源断了、行数、大小上限、写盘积压是其余几种），
     * [cause] 是谁让它停的（用户、离开页面、数据源断了、到了上限）。[durationMillis] 按墙上时间算。
     */
    data class Saved(
        val recordId: String,
        val rows: Long,
        val bytes: Long,
        val durationMillis: Long,
        val reason: RecordStopReason,
        val cause: StopCause,
        val attachmentBytes: Long = 0,
    ) : RecorderState

    /** 出错。开始时就失败（[recordId] 为 null，什么也没留下）；写到一半出错时已经写下的完整行留在那条记录里。 */
    data class Failed(val recordId: String?, val error: RecorderError) : RecorderState
}

/** 一次录制的名字、数据源（`RecordMeta.sourceKey` 的写法）和点下按钮的时刻。 */
class RecordingLabel(val name: String, val sourceKey: String?, val startedAtEpochMillis: Long)

/** 是谁让录制停下的。 */
enum class StopCause {
    /** 用户点了停止。 */
    USER,

    /** 离开了不能在后台录的页面（[StopRecordingWhenHidden]），或者 ViewModel 清掉了。 */
    LEFT_SCREEN,

    /** 数据源断了（麦克风被占用、传感器出错……），工具自己判断后调用。 */
    SOURCE_LOST,

    /** 到了行数 / 文件大小上限，或写盘跟不上。原因见 [RecorderState.Saved.reason]。 */
    LIMIT,
}

enum class RecorderError {
    /** 建不了文件（存储满了、目录不可写）。 */
    START_FAILED,

    /** 写到一半出错。 */
    WRITE_FAILED,
}

/** 正在开始、正在录或正在保存：录制按钮这时是「停止」，会改变数据含义的设置这时要禁用。 */
val RecorderState.isActive: Boolean
    get() = this is RecorderState.Starting || this is RecorderState.Recording || this is RecorderState.Saving

/**
 * 各工具共用的录制器，放在工具的 ViewModel 里（每个页面一个）。ViewModel 实现 [RecordingPage]、用 [recordingViewModel] 取，
 * 离开页面、锁屏都接着录。录制约定见 `AGENTS.md`，样板见 `feature/sound`：
 *
 * ```
 * val recorder = Recorder(store = { container.records }, scope = viewModelScope, finishScope = container.appScope)
 * recorder.start(ToolId.SOUND_LEVEL, toolName, columns)     // 点「录制」
 * recorder.append(doubleArrayOf(level, offset))             // 每来一个读数，任何线程，不阻塞
 * recorder.stop()                                           // 点「停止」
 * override fun onCleared() = recorder.close()               // 在录时不会清掉，这里只是兜底
 * ```
 *
 * - 时间戳用单调时钟（[clock]，默认 `System.nanoTime`）的纳秒差，第一列是从开始录制算起的秒数。
 *   读数自带时间戳（传感器、麦克风帧是 `elapsedRealtimeNanos`）时，构造时把 [clock] 换成同一个时钟，
 *   再用 `append(values, timestampNanos)` 传进来；开始之前的读数（重放的旧帧）丢掉。
 * - [append] 只是入队（[ActiveRecording.append] 的 `trySend`），不碰文件，读数线程上直接调。
 *   写盘跟不上（队列满）时存储层自动收尾，状态变成 [RecorderState.Saved]，原因 `BUFFER_LIMIT`。
 * - 停止在 [finishScope]（进程级作用域，`container.appScope`）里完成：ViewModel 清掉了也会把排队的行写完、收尾。
 *
 * 线程：[start]、[stop]、[dismiss]、[close] 可以在任何线程调；状态在 [scope] 和 [finishScope] 里更新。
 *
 * @param store 取存储。第一次取会读盘，所以在 [io] 上调用。
 * @param whenVisible app 不在前台时挂起，回到前台才返回；[RecorderState.Recording] 里的时长按它停和走，录制本身不受影响。
 */
class Recorder(
    private val store: () -> RecordStore,
    private val scope: CoroutineScope,
    private val finishScope: CoroutineScope,
    private val clock: () -> Long = System::nanoTime,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val tickMillis: Long = TICK_MILLIS,
    private val whenVisible: suspend () -> Unit = DisplayFrameClock::awaitForeground,
) {
    private class Session(val recording: ActiveRecording, val startNanos: Long) {
        val id: String = recording.meta.value.id
        val rows = AtomicLong()
        var watcher: Job? = null

        fun write(elapsed: Long, values: DoubleArray) {
            recording.append(elapsed, values)
            rows.incrementAndGet()
        }
    }

    private val lock = Any()
    private val mutable = MutableStateFlow<RecorderState>(RecorderState.Idle)
    val state: StateFlow<RecorderState> = mutable.asStateFlow()

    @Volatile
    private var session: Session? = null

    // 下面两个只在 lock 里读写
    private var starting = false
    private var pendingStop: StopCause? = null

    /** 这一次（或上一次）录的是什么：后台的通知、开着哪个数据源用它。 */
    @Volatile
    var label: RecordingLabel? = null
        private set

    /** 正在录（[append] 会被收下）。 */
    val isRecording: Boolean get() = session != null

    /** 后台订阅在处理第一帧之前过滤重放，和 [append] 的起点一致。 */
    internal val startedAtNanos: Long? get() = session?.startNanos

    /**
     * 开始录制。已经在开始、在录时什么也不做。
     *
     * @param toolName 工具名（`stringResource(tool.name)` 由页面传进 ViewModel），用来拼默认标题。
     * @param columns 各列的标识、名称、单位，顺序就是 [append] 里数值的顺序。
     * @param sourceKey 可选，数据来自哪个数据源（`SourceKey.encode()`）。
     * @param attachment 可选，这条记录除了 CSV 还带一个附件（例如 RINEX 观测文件），录制中用 [appendAttachment] 往里写。
     */
    fun start(
        tool: ToolId?,
        toolName: String,
        columns: List<RecordColumn>,
        sourceKey: String? = null,
        title: String = RecordTitles.default(toolName, wallClock()),
        attachment: RecordAttachment? = null,
    ) {
        synchronized(lock) {
            if (starting || session != null) return
            starting = true
            pendingStop = null
            label = RecordingLabel(toolName, sourceKey, wallClock())
            mutable.value = RecorderState.Starting
        }
        // 建文件放在进程级作用域里，不随页面取消：建好了却没人收尾，那条记录就会一直挂着「正在录制」
        finishScope.launch {
            val recording = try {
                withContext(io) { store().start(tool, sourceKey, title, columns, attachment) }
            } catch (_: Exception) {
                synchronized(lock) {
                    starting = false
                    pendingStop = null
                    mutable.value = RecorderState.Failed(null, RecorderError.START_FAILED)
                }
                return@launch
            }
            val s = Session(recording, clock())
            val stopNow = synchronized(lock) {
                starting = false
                session = s
                mutable.value = RecorderState.Recording(s.id, 0, 0, recording.meta.value.fileBytes)
                pendingStop.also { pendingStop = null }
            }
            // 建文件期间点了停止、或页面已经没了（ViewModel 清掉，scope 取消）：马上收尾
            if (stopNow != null || !scope.isActive) {
                finish(stopNow ?: StopCause.LEFT_SCREEN)
                return@launch
            }
            s.watcher = scope.launch { watch(s) }
        }
    }

    /**
     * 追加一行，[values] 按列的顺序，没有读数的格子传 `Double.NaN`（CSV 里是空格子）。不在录时忽略。
     * 不阻塞、不碰文件；数组会被复制，调用方可以复用。
     *
     * @param timestampNanos 这一行的时刻，和构造时的 [clock] 同一个时钟；默认取现在。
     */
    fun append(values: DoubleArray, timestampNanos: Long = clock()) {
        val s = session ?: return
        appendAccepted(s, values, timestampNanos)
    }

    /** 一个历元的 CSV 与附件要经过同一个起点判断。与停止互斥的部分只入队，写盘仍在各自的协程上。 */
    internal fun appendWithAttachment(values: DoubleArray, timestampNanos: Long, block: (AttachmentSink) -> Unit) {
        synchronized(lock) {
            val s = session ?: return
            if (appendAccepted(s, values, timestampNanos)) s.recording.appendAttachment(block)
        }
    }

    /** 只表示通过了时间检查。队列满或写盘失败时仍由各写出器收尾并报告。 */
    private fun appendAccepted(s: Session, values: DoubleArray, timestampNanos: Long): Boolean {
        val elapsed = timestampNanos - s.startNanos
        if (elapsed < 0) return false
        // 只在第一行可能与补行竞争。读数既已合格，不管谁先到都要收下这份真实样本。
        if (s.rows.get() == 0L) synchronized(s) { s.write(elapsed, values) } else s.write(elapsed, values)
        return true
    }

    /**
     * 「变了才报」的页面收到录制开始通知时，若还没记过读数，补一行当前状态。
     * 过期回调既不计数也不取消补行。通知可能迟到，不能把上一段的初值记到新文件。
     */
    internal fun seedIfEmpty(recordId: String, values: DoubleArray) {
        val s = session ?: return
        if (s.id != recordId) return
        synchronized(s) {
            if (s.rows.get() != 0L) return
            val elapsed = clock() - s.startNanos
            if (elapsed >= 0L) s.write(elapsed, values)
        }
    }

    /**
     * 往附件里写一个完整单元（见 [AttachmentSink]）：[block] 排队，在写盘协程上按调用顺序执行，不阻塞调用方，
     * 可以在读数线程上直接调。不在录、这次录制没有附件时忽略（[block] 不会执行）。
     * [block] 里用到的状态只在写盘协程上碰（例如一个 RINEX 写出器），不要和别的线程共享。
     */
    fun appendAttachment(block: (AttachmentSink) -> Unit) {
        val s = session ?: return
        s.recording.appendAttachment(block)
    }

    /**
     * 录制还在继续，其中第 [source] 个数据源（顺序同 [start] 的 `sourceKey`）从 [timestampNanos] 起断了，或者又好了：
     * 记进元数据，详情页据此说明、曲线在那一段断开。不在录时忽略。只在一条协程里调。
     */
    suspend fun markGap(source: Int, lost: Boolean, timestampNanos: Long = clock()) {
        val s = session ?: return
        val at = ((timestampNanos - s.startNanos) / NANOS_PER_MILLI).coerceAtLeast(0)
        val before = s.recording.meta.value.gaps
        val gaps = if (lost) RecordGaps.lost(before, source, at) else RecordGaps.back(before, source, at)
        if (gaps == before) return
        withContext(io) {
            try {
                s.recording.setGaps(gaps)
            } catch (_: Exception) {
                // 旁文件这次没写成（存储满了）：内存里已经记下，停止时会再写一遍
            }
        }
    }

    /** 停止并保存。[cause] 默认是用户点了停止；离开页面、数据源断了时传对应的原因，数据源断了会写进记录。 */
    fun stop(cause: StopCause = StopCause.USER) = finish(cause)

    /** 已保存 / 出错的提示看过了（点了关闭或提示到时间）：回到空闲。在录时什么也不做。 */
    fun dismiss() {
        synchronized(lock) {
            val current = mutable.value
            if (current is RecorderState.Saved || current is RecorderState.Failed) mutable.value = RecorderState.Idle
        }
    }

    /** ViewModel 清掉时调用（`onCleared`）：在录就停止并保存，不丢弃。 */
    fun close() = finish(StopCause.LEFT_SCREEN)

    private suspend fun watch(s: Session) = coroutineScope {
        // 存储层自己收尾（上限、积压）或写盘出错时，元数据先变；这里看到后走同一条收尾路径
        val ending = launch {
            s.recording.meta.collect { m ->
                if (m.complete || m.stopReason == RecordStopReason.WRITE_ERROR) finish(StopCause.LIMIT)
            }
        }
        while (isActive) {
            val current = synchronized(lock) {
                (session === s).also { mine ->
                    if (mine) {
                        val m = s.recording.meta.value
                        mutable.value = RecorderState.Recording(
                            s.id, clock() - s.startNanos, s.rows.get(), m.fileBytes, m.attachment?.bytes ?: 0,
                        )
                    }
                }
            }
            if (!current) break
            delay(tickMillis)
            // 切走、锁屏后没人看时长（通知上的由系统自己走），整夜录制时不用每秒醒四次；回到前台马上接着更新
            whenVisible()
        }
        ending.cancel()
    }

    private fun finish(cause: StopCause) {
        val s = synchronized(lock) {
            if (starting) {
                if (pendingStop == null) pendingStop = cause
                return
            }
            val current = session ?: return
            session = null
            mutable.value = RecorderState.Saving(current.id)
            current
        }
        s.watcher?.cancel()
        finishScope.launch {
            val result = try {
                val meta = s.recording.stop(if (cause == StopCause.SOURCE_LOST) RecordStopReason.SOURCE_LOST else RecordStopReason.USER)
                val reason = meta.stopReason ?: RecordStopReason.USER
                val limited = reason != RecordStopReason.USER && reason != RecordStopReason.SOURCE_LOST
                if (reason == RecordStopReason.WRITE_ERROR) {
                    // 附件写盘出错：CSV 正常收尾了，但这条记录不完整，按出错报告
                    RecorderState.Failed(meta.id, RecorderError.WRITE_FAILED)
                } else {
                    RecorderState.Saved(
                        recordId = meta.id,
                        rows = meta.rowCount,
                        bytes = meta.fileBytes,
                        durationMillis = meta.durationMillis ?: 0L,
                        reason = reason,
                        cause = if (limited) StopCause.LIMIT else cause,
                        attachmentBytes = meta.attachment?.bytes ?: 0,
                    )
                }
            } catch (_: Exception) {
                RecorderState.Failed(s.id, RecorderError.WRITE_FAILED)
            }
            synchronized(lock) {
                // 这期间又开始了新的一次（保存很快，一般不会）：不要盖掉新的状态
                if (session == null && !starting) mutable.value = result
            }
        }
    }

    companion object {
        /** 录制中的时长、行数多久刷新一次。 */
        const val TICK_MILLIS = 250L

        private const val NANOS_PER_MILLI = 1_000_000L
    }
}
