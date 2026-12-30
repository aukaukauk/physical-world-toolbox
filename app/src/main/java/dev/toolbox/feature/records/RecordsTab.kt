package dev.toolbox.feature.records

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.core.nav.Routes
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
import dev.toolbox.ui.components.EmptyState
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PillRow
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.SourceIcons
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.ToolSheet
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.controlColorState
import dev.toolbox.ui.components.leavingHidden
import dev.toolbox.ui.components.motionSwapItem
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.sharedCard
import dev.toolbox.ui.icon
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak

/**
 * 首页「记录」页签的内容：头部「N 条记录 · 占用 X」和「新录制」，下面按开始时间倒序一条一行，长按进入多选。
 * 由首页的懒加载列表调用。
 *
 * 加载中、失败、空、有记录几种状态之间，以及记录的增删，都是列表项的增删（[motionSwapItem]）：旧的先淡出、新的再淡入，
 * 其余项滑到新位置。录制中的那一条每秒更新内容，键不变，不会触发增删。
 *
 * @param tabMotion 首页切换页签时这一页正文的进出（首页给）。
 */
fun LazyListScope.recordsTab(ui: RecordsUi, actions: RecordsActions, tabMotion: Modifier = Modifier) {
    when (val state = ui.tab) {
        RecordsTabState.Loading -> item(key = "records-loading") {
            Text(
                stringResource(R.string.records_loading),
                style = ToolboxTheme.typography.sectionLabel,
                color = ToolboxTheme.colors.inkSecondary,
                modifier = Modifier
                    .motionSwapItem(this, ToolboxTheme.motion)
                    .then(tabMotion)
                    .padding(top = ToolboxDimens.HomeSectionGap),
            )
        }
        RecordsTabState.Failed -> item(key = "records-failed") {
            EmptyState(
                title = stringResource(R.string.records_load_failed),
                message = stringResource(R.string.records_empty_message),
                modifier = Modifier
                    .motionSwapItem(this, ToolboxTheme.motion)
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
                        .motionSwapItem(this, ToolboxTheme.motion)
                        .then(tabMotion)
                        .padding(top = ToolboxDimens.HomeSectionGap),
                    action = stringResource(R.string.records_new),
                    onAction = actions.onNew,
                )
            }
        } else {
            item(key = "records-header") {
                Header(
                    summary = stringResource(R.string.records_summary, state.items.size, state.totalBytesText),
                    selected = ui.selected.size,
                    recording = ui.recording,
                    actions = actions,
                    modifier = Modifier
                        .motionSwapItem(this, ToolboxTheme.motion)
                        .then(tabMotion)
                        .padding(top = HeaderGap, bottom = HeaderGap),
                )
            }
            items(state.items, key = { "record-" + it.id }) { item ->
                RecordEntry(
                    item = item,
                    actions = actions,
                    picked = if (ui.selecting) item.id in ui.selected else null,
                    deleteFailed = item.id in ui.failedDeletes,
                    modifier = tabMotion,
                )
            }
        }
    }
}

/** 进度每秒刷新。历史行只拿自己的内容和选择结果，避免所有点击回调都捕获新的一整份清单。 */
@Composable
private fun LazyItemScope.RecordEntry(
    item: RecordListItem,
    actions: RecordsActions,
    picked: Boolean?,
    deleteFailed: Boolean,
    modifier: Modifier = Modifier,
) {
    val id = item.id
    val selectable = item.selectable
    RecordListRow(
        item,
        onClick = {
            when {
                picked == null -> actions.onOpen(id)
                selectable -> actions.onToggle(id)
            }
        },
        picked = picked,
        deleteFailed = deleteFailed,
        onLongClick = { actions.onToggle(id) },
        onStop = { actions.onStop(id) },
        modifier = Modifier
            .motionSwapItem(this, ToolboxTheme.motion)
            .then(modifier)
            .padding(bottom = RowGap),
    )
}

/** 行间距 10（设计稿记录页 `gap: 10px`）。 */
private val RowGap = 10.dp
private val HeaderGap = 8.dp

/** 平时是总数和「新录制」（正在后台录时收起），多选时是选了几条和能做的事。 */
@Composable
private fun Header(summary: String, selected: Int, recording: Boolean, actions: RecordsActions, modifier: Modifier = Modifier) {
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = selected > 0,
        modifier = modifier.fillMaxWidth(),
        transitionSpec = { motion.contentSwap() },
        label = "records-header",
    ) { selecting ->
        // 退出多选时旧的一份还在淡出：不写成「已选 0」
        val count = remember { intArrayOf(1) }
        if (selected > 0) count[0] = selected
        FlowRow(
            modifier = Modifier
                .leavingHidden(this)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            // 和按钮一样高：按钮收起以后文字还在原来的高度上
            Box(Modifier.heightIn(min = ToolboxDimens.MinTouchTarget), contentAlignment = Alignment.CenterStart) {
                Text(
                    if (selecting) stringResource(R.string.records_selected, count[0]) else summary,
                    style = ToolboxTheme.typography.sectionLabel.headingLineBreak(),
                    color = ToolboxTheme.colors.inkSecondary,
                    modifier = Modifier.semantics { heading() },
                )
            }
            if (selecting) {
                PillRow {
                    SmallPillButton(stringResource(R.string.records_share_selected), actions.onShareSelected)
                    SmallPillButton(stringResource(R.string.records_delete_confirm), actions.onDeleteSelected)
                    SmallPillButton(stringResource(R.string.records_delete_cancel), actions.onCancelSelection)
                }
            } else {
                AnimatedVisibility(!recording, enter = motion.fadeEnter(), exit = motion.fadeExit()) { NewButton(actions.onNew) }
            }
        }
    }
}

/** 白色小胶囊，前面一个红点。 */
@Composable
private fun NewButton(onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    Box(
        Modifier
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .pressable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .background(colors.card, ToolboxTheme.shapes.pill)
                .heightIn(min = 44.dp)
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RedDot(10.dp)
            Text(stringResource(R.string.records_new), style = ToolboxTheme.typography.pillButton, color = colors.ink)
        }
    }
}

@Composable
private fun RedDot(size: Dp) = Box(
    Modifier
        .size(size)
        .background(ToolboxTheme.colors.alert, ToolboxTheme.shapes.pill),
)

/**
 * 记录列表的一行（设计稿 HomeD 记录页）：白底、圆角 22、内边距 12 / 14；左边 44 dp 分类色方块（里面是图标），
 * 中间名字和「开始时间 · 大小」，右边时长。正在录制的第二行是红点和「录制中」，在后台录的右边多一个停止按钮；
 * 没正常结束、写入出错、到了上限、数据源断了的有浅灰小标签。
 *
 * @param picked 多选时选没选中；不在多选为 null。
 */
@Composable
internal fun RecordListRow(
    item: RecordListItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    picked: Boolean? = null,
    deleteFailed: Boolean = false,
    onLongClick: () -> Unit = {},
    onStop: () -> Unit = {},
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val recording = !item.selectable
    val outline by controlColorState(
        if (picked == true) colors.inkFill else colors.inkFill.copy(alpha = 0f), ToolboxTheme.motion.controlColor(), label = "record-picked",
    )
    val openLabel = if (picked == null) stringResource(R.string.records_open_description, item.title) else null
    Row(
        modifier = modifier
            .fillMaxWidth()
            .sharedCard(Routes.record(item.id), ToolboxTheme.shapes.card, colors.card)
            .pressable(
                onClickLabel = openLabel,
                onLongClickLabel = stringResource(R.string.records_select),
                onLongClick = onLongClick.takeIf { item.selectable },
                onClick = onClick,
            )
            .background(colors.card, ToolboxTheme.shapes.card)
            // 没选中时描边是全透明的，干脆不挂：挂着的话每一行都要先画一张和行一样大的蒙版，打开、滑动列表时一行行现画
            .then(if (outline.alpha > 0f) Modifier.border(2.5.dp, outline, ToolboxTheme.shapes.card) else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) { if (picked != null) selected = picked },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolSwatch(item.category, 44.dp, originIcon(item.origin, item.category))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(remember(item.name) { RecordDetails.keepWordsTogether(item.name) }, style = typography.secondaryButton.headingLineBreak(), color = colors.ink)
            if (recording) {
                RecordingMark()
            } else {
                Text(
                    // 时间和大小各自不拆开（大字时「963 / B」「今天 / 02:47」）
                    stringResource(R.string.records_row_subtitle, recordTimeShown(item.time), RecordDetails.noBreak(item.sizeText)),
                    style = typography.label,
                    color = colors.inkSecondary,
                )
                StatusTags(item.status, item.attachmentKind, deleteFailed, Modifier.padding(top = 2.dp))
            }
        }
        NumericText(
            item.durationText ?: stringResource(R.string.value_missing),
            style = if (recording) typography.readingRow else typography.readingInline,
            color = colors.ink,
            autoShrink = false,
        )
        if (item.stoppable) StopButton(onStop)
    }
}

/** 红点和「录制中」。 */
@Composable
internal fun RecordingMark() = Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
    RedDot(8.dp)
    Text(stringResource(R.string.records_status_recording), style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary)
}

/** 红色圆按钮，中间一个白色圆角方块。 */
@Composable
private fun StopButton(onStop: () -> Unit) {
    val colors = ToolboxTheme.colors
    val description = stringResource(R.string.records_stop)
    Box(
        Modifier
            .size(ToolboxDimens.MinTouchTarget)
            .pressable(onClick = onStop)
            .semantics { contentDescription = description }
            .drawBehind {
                drawCircle(colors.alert, 22.dp.toPx())
                val side = 15.dp.toPx()
                drawRoundRect(colors.onAlert, center - Offset(side / 2, side / 2), Size(side, side), CornerRadius(4.dp.toPx()))
            },
    )
}

/** 浅灰小标签：带的附件（RINEX 观测文件是「RINEX」，别的是「附件」），几种没正常录完的。都没有时不占地方。 */
@Composable
private fun StatusTags(status: RecordStatus, attachmentKind: String?, deleteFailed: Boolean, modifier: Modifier = Modifier) {
    val ended = when (status) {
        RecordStatus.INTERRUPTED -> R.string.records_status_interrupted
        RecordStatus.FILE_CHANGED -> R.string.records_status_file_changed
        RecordStatus.WRITE_FAILED -> R.string.records_status_failed
        RecordStatus.LIMITED -> R.string.records_status_limited
        RecordStatus.SOURCE_LOST -> R.string.records_status_source_lost
        RecordStatus.RECORDING, RecordStatus.COMPLETE -> null
    }
    if (ended == null && attachmentKind == null && !deleteFailed) return
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (attachmentKind != null) Tag(attachmentTag(attachmentKind), compact = true)
        if (ended != null) Tag(stringResource(ended), compact = true)
        if (deleteFailed) {
            Tag(stringResource(R.string.records_delete_failed), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, compact = true)
        }
    }
}

/** 附件小标签的字。 */
@Composable
internal fun attachmentTag(kind: String): String = stringResource(
    if (kind == RecordAttachmentKinds.RINEX_OBS) R.string.records_tag_rinex else R.string.records_tag_attachment,
)

/** 记录来源的名称：工具名、数据源名（厂商私有的用系统给的名称，几个就连起来），都不知道时「未知工具」。 */
@Composable
internal fun originName(origin: RecordOrigin): String = when (origin) {
    is RecordOrigin.Tool -> stringResource(ToolCatalog[origin.id].name)
    is RecordOrigin.Source -> {
        val names = origin.keys.mapIndexed { i, key -> origin.tools.getOrNull(i)?.let { stringResource(ToolCatalog[it].name) } ?: sourceNameText(key) }
        NewRecording.name(names, stringResource(R.string.records_many))
    }
    RecordOrigin.Unknown -> stringResource(R.string.records_tool_unknown)
}

@Composable
internal fun sourceNameText(key: SourceKey): String = when (val name = RecordOrigins.sourceName(key)) {
    is SourceName.Res -> stringResource(name.id)
    is SourceName.Raw -> name.text
    is SourceName.Unnamed -> stringResource(R.string.records_source_unnamed, name.type)
}

/** 方块里的图标：工具用分类图标；数据源用它自己的图标（首页数据源页签、搜索页同一套）；不知道来源用记录图标。 */
internal fun originIcon(origin: RecordOrigin, category: Category?): ImageVector = when (origin) {
    is RecordOrigin.Tool -> category?.icon ?: ToolboxIcons.NavRecords
    is RecordOrigin.Source ->
        category?.icon?.takeIf { origin.tools.firstOrNull() != null } ?: RecordOrigins.iconSource(origin.key)?.icon ?: SourceIcons.Sensor
    RecordOrigin.Unknown -> ToolboxIcons.NavRecords
}

/** 分类色圆角方块，中间一个图标（装饰，读屏跳过）。不知道来源时是浅灰底、记录图标。 */
@Composable
internal fun ToolSwatch(category: Category?, size: Dp, icon: ImageVector = category?.icon ?: ToolboxIcons.NavRecords) {
    Box(
        Modifier
            .size(size)
            .background(category?.color?.container ?: ToolboxTheme.colors.track, ToolboxTheme.shapes.swatch),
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

/**
 * 列表行和详情页上写的开始时间，整串不拆开（[RecordDetails.noBreak]）。
 * 往年的「2026年11月30日 14:20」整串比大字体下的列宽还长，日期和钟点之间留一个普通空格作断点，其余的整串不断。
 */
@Composable
internal fun recordTimeShown(time: RecordTime): String =
    RecordDetails.noBreak(recordTimeText(time), breakBetweenParts = time.kind == RecordTime.Kind.EARLIER)

/** 删除前再问一次：列表多选、详情页右上角的删除共用。放在铺满整屏的容器里。 */
@Composable
internal fun DeleteSheet(visible: Boolean, count: Int, onDelete: () -> Unit, onDismiss: () -> Unit) {
    // 卡片落下去的途中选择已经清空了：还写着刚才那个数
    val shown = remember { intArrayOf(1) }
    if (visible) shown[0] = count
    ToolSheet(
        visible = visible,
        onDismiss = onDismiss,
        accentColor = ToolboxTheme.colors.track,
        title = if (shown[0] == 1) stringResource(R.string.records_delete_confirm_question) else stringResource(R.string.records_delete_many, shown[0]),
        closeContentDescription = stringResource(R.string.records_delete_cancel),
    ) {
        PrimaryActionButton(stringResource(R.string.records_delete_confirm), onDelete, Modifier.fillMaxWidth(), active = true)
    }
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

private val previewItems = listOf(
    previewItem("a", "气压计、光线 12月3日 14:20", null, RecordStatus.RECORDING, RecordTime.Kind.TODAY, "42:10", SourceKey.Builtin(DataSourceId.PRESSURE)).copy(stoppable = true),
    previewItem("b", "声级计 12月2日 09:05", ToolId.SOUND_LEVEL, RecordStatus.COMPLETE, RecordTime.Kind.TODAY, "2:13"),
    previewItem("c", "加速度计 12月2日 09:05", null, RecordStatus.COMPLETE, RecordTime.Kind.YESTERDAY, "0:42", SourceKey.Builtin(DataSourceId.ACCELEROMETER)),
    previewItem("d", "楼下的车流", ToolId.SOUND_LEVEL, RecordStatus.INTERRUPTED, RecordTime.Kind.THIS_YEAR, null),
    previewItem("e", "GNSS 原始观测量 11月30日 08:00", null, RecordStatus.COMPLETE, RecordTime.Kind.EARLIER, "12:00", SourceKey.Builtin(DataSourceId.GNSS_MEASUREMENTS))
        .copy(attachmentKind = RecordAttachmentKinds.RINEX_OBS),
)

@Composable
private fun TabPreview(ui: RecordsUi) = ToolboxTheme(reducedMotion = true) {
    LazyColumn(Modifier.background(ToolboxTheme.colors.background), contentPadding = PaddingValues(horizontal = 20.dp)) {
        recordsTab(ui, RecordsActions())
    }
}

@Preview(name = "记录", widthDp = 390, heightDp = 560)
@Composable
private fun RecordsTabPreview() = TabPreview(RecordsUi(RecordsTabState.Ready(previewItems.drop(1), "3.4 MB")))

@Preview(name = "记录 · 正在后台录", widthDp = 390, heightDp = 560)
@Composable
private fun RecordsLivePreview() = TabPreview(RecordsUi(RecordsTabState.Ready(previewItems, "3.4 MB"), recording = true))

@Preview(name = "记录 · 多选", widthDp = 390, heightDp = 560)
@Composable
private fun RecordsPickingPreview() = TabPreview(RecordsUi(RecordsTabState.Ready(previewItems.drop(1), "3.4 MB"), setOf("b", "c")))

@Preview(name = "记录 · 空", widthDp = 390, heightDp = 400)
@Composable
private fun RecordsEmptyPreview() = TabPreview(RecordsUi(RecordsTabState.Ready(emptyList(), "0 B")))

@Preview(name = "记录 · 窄屏大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun RecordsLargeFontPreview() = TabPreview(RecordsUi(RecordsTabState.Ready(previewItems, "3.4 MB"), setOf("b")))
