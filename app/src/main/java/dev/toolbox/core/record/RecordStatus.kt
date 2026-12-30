package dev.toolbox.core.record

/**
 * 一条记录现在是什么状态（列表的标记、详情页能不能导出 / 删除都看它）。
 *
 * 存储层的约定：正在写的那条 `complete = false` 且还没有 `stopReason`（只有持有它的 [ActiveRecording] 会把它收尾）；
 * 上次进程被杀、没来得及收尾的，下次启动恢复时标成 `INTERRUPTED`；写盘出错的是 `WRITE_ERROR`，两者都是 `complete = false`。
 */
enum class RecordStatus {
    /** 正在录制：某个工具页手里的 [ActiveRecording] 还在写。 */
    RECORDING,

    /** 用户点了停止（或离开页面时自动停止），正常收尾。 */
    COMPLETE,

    /** 达到行数 / 文件大小 / 附件大小上限、或写盘积压，自动停止；文件是完整的。 */
    LIMITED,

    /** 数据源断了，自动停止；断之前的都在，文件是完整的。 */
    SOURCE_LOST,

    /** 上次没来得及收尾（进程被结束）。已经写下的完整行都在，可以查看和导出。 */
    INTERRUPTED,

    /** 写盘出错停下（CSV 或附件）。已经写下的完整行、附件里已经写完的部分都在。 */
    WRITE_FAILED,

    /** 已正常收尾，但重开时发现 CSV 长度和登记不一致。 */
    FILE_CHANGED,
}

val RecordMeta.status: RecordStatus
    get() = when {
        csvChange != null -> RecordStatus.FILE_CHANGED
        complete -> when (stopReason) {
            RecordStopReason.ROW_LIMIT, RecordStopReason.SIZE_LIMIT, RecordStopReason.BUFFER_LIMIT,
            RecordStopReason.ATTACHMENT_LIMIT,
            -> RecordStatus.LIMITED
            // 附件写盘出错时 CSV 是正常收尾的，但这条记录不完整
            RecordStopReason.WRITE_ERROR -> RecordStatus.WRITE_FAILED
            RecordStopReason.SOURCE_LOST -> RecordStatus.SOURCE_LOST
            else -> RecordStatus.COMPLETE
        }
        stopReason == RecordStopReason.WRITE_ERROR -> RecordStatus.WRITE_FAILED
        stopReason == null -> RecordStatus.RECORDING
        else -> RecordStatus.INTERRUPTED
    }

/** 录完的时长（毫秒）。正在录、或没有正常收尾（不知道结束时间）时为 null。 */
val RecordMeta.durationMillis: Long?
    get() = endedAtEpochMillis?.let { (it - startedAtEpochMillis).coerceAtLeast(0) }
