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

enum class RecordStopReason {
    USER, ROW_LIMIT, SIZE_LIMIT, BUFFER_LIMIT, INTERRUPTED, WRITE_ERROR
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
)
