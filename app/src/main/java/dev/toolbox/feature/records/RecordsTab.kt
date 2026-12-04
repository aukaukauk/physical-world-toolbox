package dev.toolbox.feature.records

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordStatus
import dev.toolbox.core.record.RecordTime
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.EmptyState
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.RecordsHeader
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.icon
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak

/**
 * 首页「记录」页签的内容（设计稿 HomeD 的记录页）：头部「N 条记录 · 占用 X」，下面按开始时间倒序一条一行。
 * 没有记录时是空状态，写明去工具页点「录制」。由首页的懒加载列表调用。
 */
fun LazyListScope.recordsTab(state: RecordsTabState, onOpen: (String) -> Unit) {
    when (state) {
        RecordsTabState.Loading -> item(key = "records-loading") {
            Text(
                stringResource(R.string.records_loading),
                style = ToolboxTheme.typography.sectionLabel,
                color = ToolboxTheme.colors.inkSecondary,
                modifier = Modifier.padding(top = ToolboxDimens.HomeSectionGap),
            )
        }
        RecordsTabState.Failed -> item(key = "records-failed") {
            EmptyState(
                title = stringResource(R.string.records_load_failed),
                message = stringResource(R.string.records_empty_message),
                modifier = Modifier.padding(top = ToolboxDimens.HomeSectionGap),
            )
        }
        is RecordsTabState.Ready -> if (state.items.isEmpty()) {
            item(key = "records-empty") {
                EmptyState(
                    title = stringResource(R.string.records_empty_title),
                    message = stringResource(R.string.records_empty_message),
                    modifier = Modifier.padding(top = ToolboxDimens.HomeSectionGap),
                )
            }
        } else {
            item(key = "records-header") {
                RecordsHeader(
                    summary = stringResource(R.string.records_summary, state.items.size, state.totalBytesText),
                    modifier = Modifier.padding(top = ToolboxDimens.HomeSectionGap, bottom = RowGap),
                )
            }
            items(state.items, key = { "record-" + it.id }) { item ->
                RecordListRow(item, onClick = { onOpen(item.id) }, modifier = Modifier.padding(bottom = RowGap))
            }
        }
    }
}

/** 行间距 10（设计稿记录页 `gap: 10px`）。 */
private val RowGap = 10.dp

/**
 * 记录列表的一行（设计稿 HomeD 记录页）：白底、圆角 22、内边距 12 / 14；左边 44 dp 分类色方块（里面是分类图标），
 * 中间标题和「工具 · 开始时间 · 大小」，右边时长。正在录制的标题下面有红色「录制中」，
 * 没正常结束、写入出错、到了上限的有浅灰小标签。和 ui 里的 `RecordRow` 同一个样子，多了状态和图标。
 */
@Composable
internal fun RecordListRow(item: RecordListItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val toolName = item.tool?.let { stringResource(ToolCatalog[it].name) } ?: stringResource(R.string.records_tool_unknown)
    val subtitle = stringResource(R.string.records_row_subtitle, toolName, recordTimeText(item.time), item.sizeText)
    val openLabel = stringResource(R.string.records_open_description, item.title)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .pressable(onClickLabel = openLabel, onClick = onClick)
            .clip(ToolboxTheme.shapes.card)
            .background(colors.card)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolSwatch(item.category, 44.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(item.title, style = typography.secondaryButton.headingLineBreak(), color = colors.ink)
            Text(subtitle, style = typography.label, color = colors.inkSecondary)
            StatusMark(item.status, Modifier.padding(top = 2.dp))
        }
        NumericText(
            item.durationText ?: stringResource(R.string.value_missing),
            style = typography.readingInline,
            color = colors.ink,
            autoShrink = false,
        )
    }
}

/** 状态标记：录制中是红色标签，几种非正常结束是浅灰小标签，正常结束的没有。 */
@Composable
internal fun StatusMark(status: RecordStatus, modifier: Modifier = Modifier) {
    when (status) {
        RecordStatus.RECORDING -> StatusChip(stringResource(R.string.records_status_recording), modifier, tone = ChipTone.Alert)
        RecordStatus.INTERRUPTED -> Tag(stringResource(R.string.records_status_interrupted), modifier, compact = true)
        RecordStatus.WRITE_FAILED -> Tag(stringResource(R.string.records_status_failed), modifier, compact = true)
        RecordStatus.LIMITED -> Tag(stringResource(R.string.records_status_limited), modifier, compact = true)
        RecordStatus.COMPLETE -> Unit
    }
}

/** 分类色圆角方块，中间一个分类图标（装饰，读屏跳过）。不知道工具时是浅灰底、记录图标。 */
@Composable
internal fun ToolSwatch(category: Category?, size: Dp) {
    Box(
        Modifier
            .size(size)
            .clip(ToolboxTheme.shapes.swatch)
            .background(category?.color?.container ?: ToolboxTheme.colors.track),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = category?.icon ?: ToolboxIcons.NavRecords,
            contentDescription = null,
            tint = ToolboxTheme.colors.ink,
            modifier = Modifier.size(size * 0.55f),
        )
    }
}

/** 「今天 14:20」「昨天 09:05」「11月30日 14:20」「2025年11月30日 14:20」。 */
@Composable
internal fun recordTimeText(time: RecordTime): String = when (time.kind) {
    RecordTime.Kind.TODAY -> stringResource(R.string.records_time_today, time.clock)
    RecordTime.Kind.YESTERDAY -> stringResource(R.string.records_time_yesterday, time.clock)
    RecordTime.Kind.THIS_YEAR -> stringResource(R.string.records_time_this_year, time.month, time.day, time.clock)
    RecordTime.Kind.EARLIER -> stringResource(R.string.records_time_earlier, time.year, time.month, time.day, time.clock)
}

// ── 预览 ──

internal fun previewItem(
    id: String,
    title: String,
    tool: ToolId?,
    status: RecordStatus,
    kind: RecordTime.Kind,
    duration: String?,
) = RecordListItem(
    id = id,
    title = title,
    tool = tool,
    category = tool?.let { ToolCatalog[it].category },
    status = status,
    time = RecordTime(kind, 2026, 11, 30, "14:20"),
    durationText = duration,
    sizeText = "125 KB",
    rowsText = "6,650",
)

@Preview(name = "记录行", widthDp = 360, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Preview(name = "记录行 · 窄屏大字", widthDp = 360, fontScale = 1.5f, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Composable
private fun RecordRowsPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow { RecordsHeader("4 条记录 · 占用 3.4 MB") }
            RecordListRow(previewItem("a", "声级计 12月3日 14:20", ToolId.SOUND_LEVEL, RecordStatus.RECORDING, RecordTime.Kind.TODAY, "0:42"), {})
            RecordListRow(previewItem("b", "声级计 12月2日 09:05", ToolId.SOUND_LEVEL, RecordStatus.COMPLETE, RecordTime.Kind.YESTERDAY, "2:13"), {})
            RecordListRow(previewItem("c", "楼下的车流", ToolId.SOUND_LEVEL, RecordStatus.INTERRUPTED, RecordTime.Kind.THIS_YEAR, null), {})
            RecordListRow(previewItem("d", "气压 11月30日 06:00", ToolId.ALTITUDE_PRESSURE, RecordStatus.LIMITED, RecordTime.Kind.EARLIER, "6:02:00"), {})
        }
    }
}
