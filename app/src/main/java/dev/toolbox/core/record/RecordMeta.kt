package dev.toolbox.core.record

import dev.toolbox.core.catalog.ToolId

/** [key] 是稳定的列标识，[label] 和可选的 [unit] 用于 CSV 表头。 */
data class RecordColumn(val key: String, val label: String, val unit: String?) {
    init {
        require(KEY.matches(key)) { "列标识只能包含小写字母、数字和下划线" }
    }

    private companion object {
        val KEY = Regex("[a-z0-9_]+")
    }
}

/**
 * [ATTACHMENT_LIMIT]：附件达到大小上限（[RecordingLimits.attachmentBytes]），自动停止。
 * 附件写盘出错时整条记录按 [WRITE_ERROR] 收尾。
 */
enum class RecordStopReason {
    USER, ROW_LIMIT, SIZE_LIMIT, BUFFER_LIMIT, INTERRUPTED, WRITE_ERROR, ATTACHMENT_LIMIT
}

/**
 * 一条记录附带的一个文件（例如 GNSS 原始观测量的 RINEX 观测文件），和 CSV 放在一起、一起删。
 * 开始录制时传给 `Recorder.start(attachment = …)`（[bytes] 传 0），录制中往里写见 `Recorder.appendAttachment`。
 *
 * @property kind 稳定的类型标识（小写字母、数字、下划线），界面据此显示小标签，例如 `rinex_obs`。
 * @property extension 文件名后缀，不带点（小写字母、数字，最多 8 个），例如 `obs`。
 * @property displayName 给人看的名字，例如「RINEX 观测文件」。
 * @property mimeType 分享、另存时的 MIME 类型。
 * @property bytes 已经写下的完整部分有多大。
 */
data class RecordAttachment(
    val kind: String,
    val extension: String,
    val displayName: String,
    val mimeType: String,
    val bytes: Long = 0,
) {
    init {
        require(KIND.matches(kind)) { "附件类型只能包含小写字母、数字和下划线" }
        require(EXTENSION.matches(extension)) { "附件后缀只能是 1 到 8 个小写字母或数字" }
        require(bytes >= 0) { "附件大小不能为负数" }
    }

    private companion object {
        val KIND = Regex("[a-z0-9_]+")
        val EXTENSION = Regex("[a-z0-9]{1,8}")
    }
}

/** 已知的附件类型（[RecordAttachment.kind]），记录页按它显示小标签、说明。 */
object RecordAttachmentKinds {
    /** RINEX 观测文件（GNSS 原始观测量页）。 */
    const val RINEX_OBS = "rinex_obs"
}

data class RecordMeta(
    val id: String,
    val tool: ToolId?,
    val sourceKey: String?,
    val title: String,
    val startedAtEpochMillis: Long,
    val endedAtEpochMillis: Long?,
    val columns: List<RecordColumn>,
    val rowCount: Long,
    val fileBytes: Long,
    val complete: Boolean,
    val stopReason: RecordStopReason? = null,
    /** 附件；没有附件（以前的记录都没有）为 null。 */
    val attachment: RecordAttachment? = null,
)

/** 这条记录一共占多少空间：CSV 加附件。 */
val RecordMeta.totalBytes: Long get() = fileBytes + (attachment?.bytes ?: 0L)
