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
 * [SOURCE_LOST]：数据源断了（麦克风被占用、传感器打不开），自动停止；断之前的都写下了。
 */
enum class RecordStopReason {
    USER, ROW_LIMIT, SIZE_LIMIT, BUFFER_LIMIT, INTERRUPTED, WRITE_ERROR, ATTACHMENT_LIMIT, SOURCE_LOST
}

/**
 * 录制还在继续、其中一个数据源断开的一段，从开始录制算起。
 *
 * @property source 第几个数据源，从 0 数，顺序同 [RecordMeta.sourceKey]。
 * @property toMillis 什么时候好的；到录制结束都没好的为 null。
 */
data class RecordGap(val source: Int, val fromMillis: Long, val toMillis: Long? = null)

/** 一条记录里断开过的几段怎么记。纯计算，单元测试覆盖。 */
object RecordGaps {
    /** 最多记这么多段：断断续续一整夜也不会把元数据撑大，再多的不记。 */
    const val MAX = 200

    private val GAP = Regex("(\\d{1,4}):(\\d{1,15})-(\\d{0,15})")

    /** 第 [source] 个数据源从 [atMillis] 起断了。已经断着的不重复记。 */
    fun lost(gaps: List<RecordGap>, source: Int, atMillis: Long): List<RecordGap> =
        if (gaps.size >= MAX || gaps.any { it.source == source && it.toMillis == null }) gaps else gaps + RecordGap(source, atMillis)

    /** 第 [source] 个数据源在 [atMillis] 好了。 */
    fun back(gaps: List<RecordGap>, source: Int, atMillis: Long): List<RecordGap> =
        gaps.map { if (it.source == source && it.toMillis == null) it.copy(toMillis = maxOf(atMillis, it.fromMillis)) else it }

    /** 「0:1200-5300,1:90-」：第几个数据源、从哪到哪（毫秒），没好的后面空着。 */
    fun encode(gaps: List<RecordGap>): String = gaps.joinToString(",") { "${it.source}:${it.fromMillis}-${it.toMillis ?: ""}" }

    /** 解析不了的略过。 */
    fun decode(text: String?): List<RecordGap> = text.orEmpty().split(',').mapNotNull { part ->
        GAP.matchEntire(part)?.destructured?.let { (source, from, to) -> RecordGap(source.toInt(), from.toLong(), to.toLongOrNull()) }
    }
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

/** 正常收尾后 CSV 长度有变。只在内存里记下原来登记的大小和当前可画图的边界，不改动原件。 */
data class CsvChange(val originalBytes: Long, val originalRows: Long, val previewBytes: Long)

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
    /** 录制中哪个数据源断开过、什么时候。 */
    val gaps: List<RecordGap> = emptyList(),
    val csvChange: CsvChange? = null,
    /** 用户改过名字，标题末尾像日期的字也是名字的一部分。旧旁文件没有这个标志。 */
    val customTitle: Boolean = false,
)

/** 改名或更新附件时保留收尾时登记的数字，不能把损坏后的长度默认为正确值。 */
internal fun RecordMeta.forStorage(): RecordMeta = csvChange?.let {
    copy(rowCount = it.originalRows, fileBytes = it.originalBytes, csvChange = null)
} ?: this

/** 这条记录一共占多少空间：CSV 加附件。 */
val RecordMeta.totalBytes: Long get() = fileBytes + (attachment?.bytes ?: 0L)
