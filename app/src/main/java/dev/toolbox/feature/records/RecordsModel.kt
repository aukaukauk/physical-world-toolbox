package dev.toolbox.feature.records

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordFormat
import dev.toolbox.core.record.RecordMeta
import dev.toolbox.core.record.RecordStatus
import dev.toolbox.core.record.RecordTime
import dev.toolbox.core.record.RecordTitles
import dev.toolbox.core.record.durationMillis
import dev.toolbox.core.record.status
import dev.toolbox.core.record.totalBytes
import java.time.ZoneId

/**
 * 「记录」页签的一行（纯数据，[RecordsModel.items] 生成）。
 *
 * @property origin 从哪里录的：工具、数据源，或者不知道（显示「未知工具」）。
 * @property category 分类色；不知道来源时为 null（浅灰底）。
 * @property durationText 录完的时长；正在录时是到现在的时长；没正常结束的不知道结束时间，为 null（显示「—」）。
 * @property sizeText CSV 加附件的大小。
 * @property attachmentKind 附件类型（`rinex_obs`），列表上打小标签；没有附件为 null。
 * @property stoppable 正在后台录的那一条：行里有停止按钮。工具页自己录的离开页面就停，这里不给。
 */
data class RecordListItem(
    val id: String,
    val title: String,
    val tool: ToolId?,
    val origin: RecordOrigin,
    val category: Category?,
    val status: RecordStatus,
    val time: RecordTime,
    val durationText: String?,
    val sizeText: String,
    val rowsText: String,
    val attachmentKind: String? = null,
    val stoppable: Boolean = false,
) {
    /** 行上写的名字：时间在下一行，默认标题里的时间不重复写。 */
    val name: String get() = RecordTitles.withoutTime(title)

    /** 能选中（分享、删除）：录完了的。 */
    val selectable: Boolean get() = status != RecordStatus.RECORDING
}

/** 「记录」页签的状态。 */
sealed interface RecordsTabState {
    /** 第一次取存储（读盘）还没完。 */
    data object Loading : RecordsTabState

    /** 读不了记录目录。 */
    data object Failed : RecordsTabState

    /** 记录按开始时间倒序（新的在前，存储层排好的）；[totalBytesText] 是全部记录（CSV 和附件）的大小。 */
    data class Ready(val items: List<RecordListItem>, val totalBytesText: String) : RecordsTabState
}

/**
 * 「记录」页签的全部内容。
 *
 * @property selected 长按选中的记录；不为空时在多选。
 * @property recording 正在后台录：不能再开始一次。
 */
data class RecordsUi(
    val tab: RecordsTabState = RecordsTabState.Loading,
    val selected: Set<String> = emptySet(),
    val recording: Boolean = false,
) {
    val selecting: Boolean get() = selected.isNotEmpty()
}

/** 「记录」页签能做的事。 */
class RecordsActions(
    val onOpen: (String) -> Unit = {},
    val onToggle: (String) -> Unit = {},
    val onCancelSelection: () -> Unit = {},
    val onShareSelected: () -> Unit = {},
    val onDeleteSelected: () -> Unit = {},
    val onNew: () -> Unit = {},
    val onStop: () -> Unit = {},
)

/** 存储里的元数据 → 列表行。纯函数，单元测试覆盖。 */
object RecordsModel {

    /** @param backgroundId 正在后台录的那一条的 id。 */
    fun tab(metas: List<RecordMeta>, nowMillis: Long, zone: ZoneId, backgroundId: String? = null): RecordsTabState.Ready {
        val items = items(metas, nowMillis, zone).map { if (it.id == backgroundId && !it.selectable) it.copy(stoppable = true) else it }
        return RecordsTabState.Ready(items, RecordFormat.bytes(metas.sumOf { it.totalBytes }))
    }

    fun items(metas: List<RecordMeta>, nowMillis: Long, zone: ZoneId): List<RecordListItem> = metas.map { item(it, nowMillis, zone) }

    fun item(meta: RecordMeta, nowMillis: Long, zone: ZoneId): RecordListItem {
        val status = meta.status
        val duration = when (status) {
            RecordStatus.RECORDING -> nowMillis - meta.startedAtEpochMillis
            else -> meta.durationMillis
        }
        val origin = RecordOrigins.of(meta)
        return RecordListItem(
            id = meta.id,
            title = meta.title,
            tool = meta.tool,
            origin = origin,
            category = RecordOrigins.category(origin),
            status = status,
            time = RecordTime.of(meta.startedAtEpochMillis, nowMillis, zone),
            durationText = duration?.let(RecordFormat::duration),
            sizeText = RecordFormat.bytes(meta.totalBytes),
            rowsText = RecordFormat.rows(meta.rowCount),
            attachmentKind = meta.attachment?.kind,
        )
    }
}
