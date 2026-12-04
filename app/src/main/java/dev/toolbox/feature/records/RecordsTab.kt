package dev.toolbox.feature.records

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordAttachmentKinds
import dev.toolbox.core.record.RecordStatus
import dev.toolbox.core.record.RecordTime
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.EmptyState
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.RecordsHeader
import dev.toolbox.ui.components.SourceIcons
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.icon
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxDurations
import dev.toolbox.ui.theme.ToolboxEasing
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak

/**
 * 首页「记录」页签的内容（设计稿 HomeD 的记录页）：头部「N 条记录 · 占用 X」，下面按开始时间倒序一条一行。
 * 没有记录时是空状态，写明去工具页点「录制」。由首页的懒加载列表调用。
 *
 * 加载中、失败、空、有记录几种状态之间，以及记录的增删，都是列表项的增删（[recordsItem]）：旧的先淡出、新的再淡入，
 * 其余项滑到新位置。录制中的那一条每秒更新内容，键不变，不会触发增删。
 *
 * @param tabMotion 首页切换页签时这一页正文的进出（首页给）。
 */
fun LazyListScope.recordsTab(state: RecordsTabState, onOpen: (String) -> Unit, tabMotion: Modifier = Modifier) {
    when (state) {
        RecordsTabState.Loading -> item(key = "records-loading") {
            Text(
                stringResource(R.string.records_loading),
                style = ToolboxTheme.typography.sectionLabel,
                color = ToolboxTheme.colors.inkSecondary,
                modifier = Modifier
                    .recordsItem(this)
                    .then(tabMotion)
                    .padding(top = ToolboxDimens.HomeSectionGap),
            )
        }
        RecordsTabState.Failed -> item(key = "records-failed") {
            EmptyState(
                title = stringResource(R.string.records_load_failed),
                message = stringResource(R.string.records_empty_message),
                modifier = Modifier
                    .recordsItem(this)
                    .then(tabMotion)
                    .padding(top = ToolboxDimens.HomeSectionGap),
            )
        }
        is RecordsTabState.Ready -> if (state.items.isEmpty()) {
            item(key = "records-empty") {
                EmptyState(
                    title = stringResource(R.string.records_empty_title),
                    message = stringResource(R.string.records_empty_message),
                    modifier = Modifier
                        .recordsItem(this)
                        .then(tabMotion)
                        .padding(top = ToolboxDimens.HomeSectionGap),
                )
            }
        } else {
            item(key = "records-header") {
                RecordsHeader(
                    summary = stringResource(R.string.records_summary, state.items.size, state.totalBytesText),
                    modifier = Modifier
                        .recordsItem(this)
                        .then(tabMotion)
                        .padding(top = ToolboxDimens.HomeSectionGap, bottom = RowGap),
                )
            }
            items(state.items, key = { "record-" + it.id }) { item ->
                RecordListRow(
                    item,
                    onClick = { onOpen(item.id) },
                    modifier = Modifier
                        .recordsItem(this)
                        .then(tabMotion)
                        .padding(bottom = RowGap),
                )
            }
        }
    }
}

/**
 * 记录列表一项的增删和补位：和 [dev.toolbox.ui.theme.motionItem] 同一个补位弹簧，淡入淡出用 contentSwap 的节奏（旧的 90 ms 淡出，
 * 新的等它淡完再用 180 ms 淡入）。空状态换成第一条记录、加载中换成列表时，旧的一块和新的一块在同一个位置，
 * 同时淡入淡出会叠在一起；错开以后不重叠。新记录出现在最上面时，下面的先让开，它再淡进来。
 * 「减少动态效果」打开时什么也不做。
 */
@Composable
private fun Modifier.recordsItem(scope: LazyItemScope): Modifier {
    val motion = ToolboxTheme.motion
    if (motion.reduced) return this
    return with(scope) {
        this@recordsItem.animateItem(
            fadeInSpec = tween(
                ToolboxDurations.ContentFadeIn,
                delayMillis = ToolboxDurations.ContentFadeOut,
                easing = ToolboxEasing.EaseOut,
            ),
            placementSpec = motion.itemPlacement(),
            fadeOutSpec = tween(ToolboxDurations.ContentFadeOut, easing = ToolboxEasing.Ease),
        )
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
    val toolName = originName(item.origin)
    // 时间和大小各自不拆开（大字时「963 / B」「今天 / 02:47」）
    val subtitle = stringResource(
        R.string.records_row_subtitle,
        toolName,
        RecordDetails.noBreak(recordTimeText(item.time)),
        RecordDetails.noBreak(item.sizeText),
    )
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
        ToolSwatch(item.category, 44.dp, originIcon(item.origin, item.category))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(remember(item.title) { RecordDetails.keepWordsTogether(item.title) }, style = typography.secondaryButton.headingLineBreak(), color = colors.ink)
            Text(subtitle, style = typography.label, color = colors.inkSecondary)
            OriginAndStatus(item.origin, item.status, Modifier.padding(top = 2.dp), item.attachmentKind)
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

/**
 * 数据源录的记录在状态标记前面加一个「数据源」小标签（和搜索结果行的「工具 / 数据源」标签同一个样子）；
 * 带附件的再加一个附件标签（RINEX 观测文件是「RINEX」，别的是「附件」）。工具录、没附件的照旧只有状态标记。
 */
@Composable
internal fun OriginAndStatus(
    origin: RecordOrigin,
    status: RecordStatus,
    modifier: Modifier = Modifier,
    attachmentKind: String? = null,
) {
    if (origin !is RecordOrigin.Source && attachmentKind == null) {
        StatusMark(status, modifier)
        return
    }
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (origin is RecordOrigin.Source) Tag(stringResource(R.string.records_kind_source), compact = true)
        if (attachmentKind != null) Tag(attachmentTag(attachmentKind), compact = true)
        StatusMark(status)
    }
}

/** 附件小标签的字。 */
@Composable
internal fun attachmentTag(kind: String): String = stringResource(
    if (kind == RecordAttachmentKinds.RINEX_OBS) R.string.records_tag_rinex else R.string.records_tag_attachment,
)

/** 记录来源的名称：工具名、数据源名（厂商私有的用系统给的名称），都不知道时「未知工具」。 */
@Composable
internal fun originName(origin: RecordOrigin): String = when (origin) {
    is RecordOrigin.Tool -> stringResource(ToolCatalog[origin.id].name)
    is RecordOrigin.Source -> when (val name = RecordOrigins.sourceName(origin.key)) {
        is SourceName.Res -> stringResource(name.id)
        is SourceName.Raw -> name.text
        is SourceName.Unnamed -> stringResource(R.string.records_source_unnamed, name.type)
    }
    RecordOrigin.Unknown -> stringResource(R.string.records_tool_unknown)
}

/** 方块里的图标：工具用分类图标；数据源用它自己的图标（首页数据源页签、搜索页同一套）；不知道来源用记录图标。 */
internal fun originIcon(origin: RecordOrigin, category: Category?): ImageVector = when (origin) {
    is RecordOrigin.Tool -> category?.icon ?: ToolboxIcons.NavRecords
    is RecordOrigin.Source -> RecordOrigins.iconSource(origin.key)?.icon ?: SourceIcons.Sensor
    RecordOrigin.Unknown -> ToolboxIcons.NavRecords
}

/** 分类色圆角方块，中间一个图标（装饰，读屏跳过）。不知道来源时是浅灰底、记录图标。 */
@Composable
internal fun ToolSwatch(category: Category?, size: Dp, icon: ImageVector = category?.icon ?: ToolboxIcons.NavRecords) {
    Box(
        Modifier
            .size(size)
            .clip(ToolboxTheme.shapes.swatch)
            .background(category?.color?.container ?: ToolboxTheme.colors.track),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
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
    source: SourceKey? = null,
) = RecordListItem(
    id = id,
    title = title,
    tool = tool,
    origin = when {
        tool != null -> RecordOrigin.Tool(tool)
        source != null -> RecordOrigin.Source(source)
        else -> RecordOrigin.Unknown
    },
    category = when {
        tool != null -> RecordOrigins.category(RecordOrigin.Tool(tool))
        source != null -> RecordOrigins.category(RecordOrigin.Source(source))
        else -> null
    },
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
            RecordListRow(
                previewItem(
                    "e", "GNSS 原始观测量 11月30日 08:00", null, RecordStatus.COMPLETE, RecordTime.Kind.EARLIER, "12:00",
                    source = SourceKey.Builtin(DataSourceId.GNSS_MEASUREMENTS),
                ).copy(attachmentKind = RecordAttachmentKinds.RINEX_OBS),
                {},
            )
        }
    }
}

@Preview(name = "记录行 · 数据源", widthDp = 360, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Preview(name = "记录行 · 数据源 · 大字", widthDp = 360, fontScale = 1.5f, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Composable
private fun SourceRecordRowsPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val vendor = SourceKey.Sensor(65_601, "qti.sensor.amd_lite", "Qualcomm", wakeUp = false)
            val gameRotation = SourceKey.Sensor(15, "Game Rotation Vector", "AOSP", wakeUp = false)
            RecordListRow(
                previewItem("e", "加速度计 12月3日 14:20", null, RecordStatus.COMPLETE, RecordTime.Kind.TODAY, "0:42", SourceKey.Builtin(DataSourceId.ACCELEROMETER)),
                {},
            )
            RecordListRow(previewItem("f", "气压计 12月3日 09:05", null, RecordStatus.INTERRUPTED, RecordTime.Kind.TODAY, null, SourceKey.Builtin(DataSourceId.PRESSURE)), {})
            RecordListRow(previewItem("g", "qti.sensor.amd_lite 12月2日 21:10", null, RecordStatus.COMPLETE, RecordTime.Kind.YESTERDAY, "5:13", vendor), {})
            RecordListRow(previewItem("h", "游戏旋转向量 11月30日 08:00", null, RecordStatus.COMPLETE, RecordTime.Kind.THIS_YEAR, "1:00", gameRotation), {})
            RecordListRow(previewItem("i", "来源解析不了的旧记录", null, RecordStatus.COMPLETE, RecordTime.Kind.EARLIER, "0:10"), {})
        }
    }
}
