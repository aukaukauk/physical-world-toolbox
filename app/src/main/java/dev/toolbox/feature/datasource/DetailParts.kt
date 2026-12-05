package dev.toolbox.feature.datasource

import androidx.annotation.StringRes
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecorderState
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartLine
import dev.toolbox.ui.components.ChartLineSwatch
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PillRow
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.ReferenceScale
import dev.toolbox.ui.components.ScaleMark
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.TileGrid
import dev.toolbox.ui.components.ToolPill
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.SmoothRoundRectPath
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.drawSmoothRoundRect
import kotlin.math.log10

/*
 * 数据源页几种版式共用的部件，只在这个包里用。曲线缓冲（`rememberHistoryBuffer`）、宽格子的键值格
 * （`KeyValueGrid`）、待做的工具药丸（`ToolPill(statusLabel = …)`）用的是 ui 里的公共版本。
 */

/** 图例：「粗线是合成值 · 纵轴 −4 到 12 m/s²」。没有纵轴（还没有数据）时只有前半句；两半都没有时为 null。 */
@Composable
internal fun legendText(@StringRes lead: Int?, span: ChartSpan?, unit: String?): String? {
    val leadText = lead?.let { stringResource(it) }
    val range = span?.let {
        val (lo, hi) = DetailFormat.axisEnds(it.lo, it.hi)
        if (unit != null && DetailFormat.unitHugsNumber(unit)) {
            stringResource(R.string.datasource_legend_range, lo, hi + unit)
        } else if (unit != null) {
            stringResource(R.string.datasource_legend_range_unit, lo, hi, unit)
        } else {
            stringResource(R.string.datasource_legend_range, lo, hi)
        }
    }
    return when {
        leadText != null && range != null -> stringResource(R.string.datasource_legend_join, leadText, range)
        else -> leadText ?: range
    }
}

// ── 读不到读数 ──

@Composable
internal fun blockerText(blocker: Blocker): String = when (blocker) {
    Blocker.Absent -> stringResource(R.string.datasource_blocked_absent)
    Blocker.TriggerOnly -> stringResource(R.string.datasource_blocked_trigger_only)
    is Blocker.NeedsPermission -> blocker.permission
        ?.let {
            stringResource(
                if (blocker.requested) R.string.datasource_blocked_permission_requested else R.string.datasource_blocked_permission,
                stringResource(it),
            )
        }
        ?: stringResource(R.string.datasource_blocked_permission_unknown)
    Blocker.RegisterFailed -> stringResource(R.string.datasource_blocked_register_failed)
}

/**
 * 主读数区的位置换成「读不到读数」和原因：白卡片、圆角 32，和 [dev.toolbox.ui.components.DataReadingPanel] 同一个框，
 * 一眼看得出这里本该是读数。
 */
@Composable
internal fun StatusPanel(title: String, text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.dataPanel)
            .background(ToolboxTheme.colors.card)
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary)
        Text(text, style = ToolboxTheme.typography.bodyStrong, color = ToolboxTheme.colors.ink)
        action?.invoke()
    }
}

/**
 * 深色说明卡（DataVendor 稿）：inkFill 底、圆角 28，上面 15 / 800 白色标题，下面 13 sp 次要白字。
 * 厂商私有和不认识的类型用它代替「参照」。
 */
@Composable
internal fun RawNoteCard(title: String, body: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(ToolboxTheme.colors.inkFill)
            .padding(horizontal = 18.dp, vertical = 16.dp)
            .semantics(mergeDescendants = true) { },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, style = ToolboxTheme.typography.secondaryButton, color = ToolboxTheme.colors.onInk)
        Text(body, style = ToolboxTheme.typography.note, color = ToolboxTheme.colors.onInkSecondary)
    }
}

// ── 硬件信息 ──

/** 数字带单位：「9.81 m/s²」「22 °C」中间空一格；角度的「°」紧跟数字（「360°」），见 [DetailFormat.unitHugsNumber]。 */
@Composable
internal fun quantityText(number: String, unit: String): String =
    if (DetailFormat.unitHugsNumber(unit)) number + unit else stringResource(R.string.datasource_quantity, number, unit)

@Composable
internal fun InfoValue.text(): String = when (this) {
    is InfoValue.Text -> text
    is InfoValue.Res -> stringResource(id)
    is InfoValue.ResList -> ids.map { stringResource(it) }.joinToString(stringResource(R.string.datasource_list_separator))
    is InfoValue.Quantity -> {
        val n = when (style) {
            RangeStyle.SYMMETRIC -> stringResource(R.string.datasource_range_symmetric, number)
            RangeStyle.FROM_ZERO -> stringResource(R.string.datasource_range_from_zero, number)
            RangeStyle.PLAIN -> number
        }
        unit?.let { quantityText(n, stringResource(it)) } ?: n
    }
    is InfoValue.Count -> stringResource(format, count)
    InfoValue.Missing -> stringResource(R.string.value_missing)
}

/**
 * 硬件信息格（v2 稿的键值格，用 [KeyValueGrid]）：三列，大字体两列。太长的值（型号、厂商、字符串类型）
 * 是宽格子，各占一整行放在前面，不会在三分之一宽里折成好几行（见 [isWideValue]、[infoOrder]）。
 */
@Composable
internal fun InfoGrid(fields: List<InfoField>, modifier: Modifier = Modifier) {
    if (fields.isEmpty()) return
    val labels = fields.map { stringResource(it.kind.label) }
    val values = fields.map { it.value.text() }
    val columns = if (LocalDensity.current.fontScale >= LARGE_FONT_SCALE) 2 else 3
    val items = remember(labels, values) {
        val widths = values.map(::displayWidth)
        infoOrder(widths).map { i -> KeyValue(labels[i], values[i], wide = isWideValue(widths[i])) }
    }
    KeyValueGrid(items, modifier, columns = columns)
}

/** 字体放大到这个倍数以上，键值格、分量格少排一列。 */
internal const val LARGE_FONT_SCALE = 1.3f

// ── 用到它的工具 ──

/**
 * 「用到它的工具」一行（v2 稿）：做好了的工具是可点的分类色药丸；没做的、本机缺硬件的是浅灰药丸，
 * 后面跟白色小标签「待做」「本机不支持」，不可点（`ToolPill` 的 statusLabel，和分类页工具卡的待做样式一致）。
 * 没有工具时写一句话。
 */
@Composable
internal fun UsedByRow(tools: List<ToolChip>, onTool: (ToolId) -> Unit, modifier: Modifier = Modifier) {
    PillRow(modifier = modifier, label = stringResource(R.string.datasource_used_by)) {
        if (tools.isEmpty()) {
            Text(
                stringResource(R.string.datasource_used_by_none),
                style = ToolboxTheme.typography.note,
                color = ToolboxTheme.colors.inkSecondary,
            )
        }
        tools.forEach { tool ->
            ToolPill(
                text = stringResource(tool.name),
                containerColor = tool.category.color.container,
                onClick = { onTool(tool.id) },
                statusLabel = when (tool.state) {
                    ToolState.READY -> null
                    ToolState.TODO -> stringResource(R.string.datasource_tool_todo)
                    ToolState.UNSUPPORTED -> stringResource(R.string.datasource_tool_unsupported)
                },
            )
        }
    }
}

// ── 底部按钮 ──

/** 底部按钮行的回调。预览里用 [Noop]。 */
class SourceBarActions(
    /** 没在录 → 开始；在录 → 停止。 */
    val onRecord: () -> Unit,
    /** 录制状态条上的「查看」：打开记录详情。 */
    val onOpenRecord: (String) -> Unit,
    /** 关掉「已保存」「出错」的提示。 */
    val onDismissRecording: () -> Unit,
    /** 「导出 CSV」。 */
    val onExport: () -> Unit,
    /** 关掉导出的提示。 */
    val onDismissExport: () -> Unit = {},
) {
    companion object {
        val Noop = SourceBarActions({}, {}, {}, {})
    }
}

/**
 * 数据源页底部的「● 录制」+「导出 CSV」（v2 稿 Data*：深色主按钮、白色次要按钮），五个数据源页共用。
 *
 * - 录制用工具页同一套 [RecordingActionRow]：录制中、已保存、出错的状态条在按钮上面。
 * - 「导出 CSV」放在 `secondary`，导出最近 10 秒的读数；写文件时文字换成「正在导出…」。
 *   导出完（分享面板弹出来以后）、没有读数、失败时，在按钮上面短暂写一句（[ExportNotice]）。
 *
 * @param canRecord 能不能开始录制（权限、数据源、读数都到位）。在录时总能停。
 * @param canExport 能不能导出（有读数）。
 */
@Composable
internal fun SourceActionBar(
    recording: RecorderState,
    export: SourceExportState,
    canRecord: Boolean,
    canExport: Boolean,
    actions: SourceBarActions,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ExportNotice(export, actions.onDismissExport)
        val working = export == SourceExportState.Working
        RecordingActionRow(
            state = recording,
            onToggle = actions.onRecord,
            onOpenRecord = actions.onOpenRecord,
            onDismiss = actions.onDismissRecording,
            enabled = canRecord,
            secondary = {
                SecondaryActionButton(
                    text = stringResource(if (working) R.string.datasource_exporting else R.string.datasource_export_csv),
                    onClick = actions.onExport,
                    enabled = canExport && !working,
                )
            },
        )
    }
}

/** 底部按钮行要不要出现：页面能读数时；读不到了但录制还没收尾、提示还没看时也留着（停止按钮、「已保存」不能消失）。 */
internal fun showSourceBar(readable: Boolean, recording: RecorderState): Boolean =
    readable || recording != RecorderState.Idle

/** 导出后的一句话：导出了最近 10 秒的几行（深色）、没有读数（深色）、失败（警示红）。点一下关掉。 */
@Composable
private fun ExportNotice(state: SourceExportState, onDismiss: () -> Unit) {
    val text = when (state) {
        is SourceExportState.Done -> stringResource(R.string.datasource_export_done, state.rows)
        SourceExportState.Empty -> stringResource(R.string.datasource_export_empty)
        SourceExportState.Failed -> stringResource(R.string.datasource_export_failed)
        else -> return
    }
    val colors = ToolboxTheme.colors
    val failed = state == SourceExportState.Failed
    Text(
        text = text,
        style = ToolboxTheme.typography.label,
        color = if (failed) colors.onAlert else colors.onInk,
        modifier = Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.card)
            .background(if (failed) colors.alert else colors.inkFill)
            .pressable(onClickLabel = stringResource(R.string.datasource_export_dismiss), onClick = onDismiss)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

// ── 参照刻度 ──

/** 「参照」下面的刻度条。[value] 在绘制阶段读。 */
@Composable
internal fun ScaleFor(kind: ScaleKind, value: () -> Float?) {
    val (band, marks) = when (kind) {
        ScaleKind.ACCELERATION -> (0.465f..0.515f) to listOf(
            ScaleMark(0f, "0"), ScaleMark(SensorLayouts.GRAVITY / 20f, "9.81"), ScaleMark(1f, "20"),
        )
        ScaleKind.MAGNETIC -> (25f / 120f..65f / 120f) to listOf(
            ScaleMark(0f, "0"), ScaleMark(25f / 120f, "25"), ScaleMark(65f / 120f, "65"), ScaleMark(1f, "120"),
        )
        ScaleKind.LIGHT -> (0.4f..0.6f) to listOf(
            ScaleMark(0f, "1"),
            ScaleMark(log10(300f) / 5f, "300"),
            ScaleMark(0.8f, stringResource(R.string.datasource_scale_light_10k)),
            ScaleMark(1f, stringResource(R.string.datasource_scale_light_100k)),
        )
    }
    ReferenceScale(
        position = { value()?.let { scalePosition(kind, it) } },
        band = band,
        marks = marks,
    )
}

// ── 原始数组的格子 ──

/**
 * 分量格（DataVendor 稿）：两列（宽屏三列、大字体两列），格间距 8，圆角 22、内边距 10 / 14。
 * 上面 `values[i]`（或分量含义），下面 18 / 700 的数值；通道版式下面还有一条 6 dp 的相对大小条。
 * 选中的格子是深色底、白字，曲线画的就是它。超过 [COLLAPSED_CELLS] 个时折叠，下面一个「展开全部」。
 *
 * @param lines 非通道版式里，第 k 条曲线的线样（格子上画同样的线样，对得上是哪条线）。
 */
@Composable
internal fun ValueCellGrid(
    cells: List<ValueCell>,
    total: Int,
    expanded: Boolean,
    lines: List<ChartLine>,
    onSelect: (Int) -> Unit,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val largeFont = LocalDensity.current.fontScale >= LARGE_FONT_SCALE
    // 展开 / 收起全部分量时格子区高度平滑过渡，下面的曲线、说明跟着让位
    Column(
        modifier
            .fillMaxWidth()
            .animateContentSize(ToolboxTheme.motion.layoutChange(IntSize.VisibilityThreshold)),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = if (maxWidth >= 480.dp && !largeFont) 3 else 2
            TileGrid(itemCount = cells.size, columns = columns, spacing = 8.dp) { i ->
                val cell = cells[i]
                ValueCellTile(cell, cell.line?.let { lines.getOrNull(it) }, onSelect)
            }
        }
        if (total > COLLAPSED_CELLS) {
            SmallPillButton(
                text = if (expanded) {
                    stringResource(R.string.datasource_cells_collapse)
                } else {
                    stringResource(R.string.datasource_cells_expand, total)
                },
                onClick = onToggle,
            )
        }
    }
}

@Composable
private fun ValueCellTile(cell: ValueCell, line: ChartLine?, onSelect: (Int) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val fg = if (cell.selected) colors.onInk else colors.ink
    val fg2 = if (cell.selected) colors.onInkSecondary else colors.inkSecondary
    val index = stringResource(R.string.datasource_value_index, cell.index)
    val meaning = cell.meaning?.let { stringResource(it) }
    val selectLabel = stringResource(R.string.datasource_cell_select)
    val selectedLabel = stringResource(R.string.datasource_cell_selected)
    val interaction = if (cell.selectable) {
        Modifier
            .pressable(role = Role.Tab, onClickLabel = selectLabel) { onSelect(cell.index) }
            .semantics {
                selected = cell.selected
                // 读屏：选中的格子多念一句「曲线正在显示这个通道」
                if (cell.selected) stateDescription = selectedLabel
            }
    } else {
        Modifier.semantics(mergeDescendants = true) { }
    }
    Column(
        modifier = interaction
            .fillMaxHeight()
            .clip(ToolboxTheme.shapes.card)
            .background(if (cell.selected) colors.inkFill else colors.card)
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (line != null) ChartLineSwatch(line)
            if (cell.bar != null || meaning == null) {
                // 通道版式（或不知道含义）：先写下标，含义放在下面一行
                Text(index, style = typography.numericCaption, color = fg2)
            } else {
                Text(meaning, style = typography.label, color = fg2)
            }
        }
        if (cell.bar != null && meaning != null) {
            Text(meaning, style = typography.labelSmall, color = fg2)
        }
        NumericText(
            text = DetailFormat.smart(cell.value) ?: stringResource(R.string.value_missing),
            style = typography.readingRow,
            color = fg,
        )
        if (cell.bar != null) {
            ValueBar(
                fraction = cell.bar,
                track = if (cell.selected) colors.trackOnInk else colors.track,
                fill = fg,
            )
        }
    }
}

@Composable
private fun ValueBar(fraction: Float, track: Color, fill: Color) {
    // 读数按帧更新，填充的宽度跟着每帧变。不用带裁切的子布局：那样每变一次宽度都要重新测量、重建一条裁切路径。
    // 这里在底槽里画，复用同一条路径，只重画；底槽尺寸不变，它的裁切轮廓只建一次，填充很窄时伸出底槽端头的部分由它裁掉
    val fillPath = remember { SmoothRoundRectPath() }
    Box(
        Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(ToolboxTheme.shapes.pill)
            .background(track)
            .drawBehind {
                if (fraction > 0f) {
                    val w = size.width * fraction
                    // 从起始边长出来：RTL 时从右边
                    val left = if (layoutDirection == LayoutDirection.Rtl) size.width - w else 0f
                    drawSmoothRoundRect(fillPath, fill, Offset(left, 0f), Size(w, size.height), cornerRadius = size.height / 2f)
                }
            },
    )
}
