package dev.toolbox.feature.datasource

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.flowWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartLine
import dev.toolbox.ui.components.ChartLineSwatch
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PillRow
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReferenceScale
import dev.toolbox.ui.components.ScaleMark
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.TileGrid
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolPill
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.flow.Flow
import kotlin.math.log10

/*
 * 数据源页几种版式共用的部件。只在这个包里用；其中「宽项占整行的键值格」「不可点的待做药丸」
 * 「按任意分量取线的曲线缓冲」如果别的页面也要，应当挪进 ui/components（见交付说明）。
 */

/** 曲线缓冲最多存多少个点：10 秒 × 200 Hz，加上「变化时」传感器补的点也够。 */
internal const val CHART_CAPACITY = 4096

/** 只在页面可见（STARTED）时收集：退到后台时图表不再拉数据，数据源随之注销。 */
@Composable
internal fun <T> rememberVisibleFlow(flow: Flow<T>): Flow<T> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return remember(flow, lifecycle) { flow.flowWithLifecycle(lifecycle, Lifecycle.State.STARTED) }
}

/**
 * 用快照里的任意几个分量整段替换缓冲（`setFrom` 只会取前三个分量加合成值，四元数的 w、厂商数组的第 i 个分量要用这个）。
 * 缓冲的第 k 条线是 [axes] 里第 k 个分量；快照里没有的分量填 NaN。
 */
internal fun TimeSeriesBuffer.setAxes(snapshot: HistorySnapshot, axes: List<Int>) {
    replaceAll(
        count = snapshot.size,
        time = { snapshot.timeAt(it) / 1_000_000 },
        value = { line, i ->
            val a = axes.getOrElse(line) { -1 }
            if (a in 0 until snapshot.axes) snapshot.valueAt(i, a) else Float.NaN
        },
    )
}

/** [setAxes] 版的 `rememberHistoryBuffer`。[axes] 变了（换了通道）立即用当前快照重画。 */
@Composable
internal fun rememberAxesBuffer(history: Flow<HistorySnapshot>, axes: List<Int>): TimeSeriesBuffer {
    val buffer = remember(axes.size) { TimeSeriesBuffer(CHART_CAPACITY, axes.size) }
    LaunchedEffect(history, buffer, axes) {
        history.collect { buffer.setAxes(it, axes) }
    }
    return buffer
}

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
        ?.let { stringResource(R.string.datasource_blocked_permission, stringResource(it)) }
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
 * 深色说明卡（DataVendor 稿）：ink 底、圆角 28，上面 15 / 800 白色标题，下面 13 sp 次要白字。
 * 厂商私有和不认识的类型用它代替「参照」。
 */
@Composable
internal fun RawNoteCard(title: String, body: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(ToolboxTheme.colors.ink)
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
 * 硬件信息格（v2 稿的 `KeyValueGrid`）：白卡片、圆角 28、内边距 16，三列（大字体两列），行距 12、列距 10，
 * 项目名 11 / 600 次要文字，值 14 / 700。和 `KeyValueGrid` 不同的是太长的值（型号、厂商、字符串类型）
 * 各占一整行放在前面，不会在三分之一宽里折成好几行（见 [arrangeInfo]）。
 */
@Composable
internal fun InfoGrid(fields: List<InfoField>, modifier: Modifier = Modifier) {
    if (fields.isEmpty()) return
    val labels = fields.map { stringResource(it.kind.label) }
    val values = fields.map { it.value.text() }
    val columns = if (LocalDensity.current.fontScale >= LARGE_FONT_SCALE) 2 else 3
    val widths = remember(values) { values.map(::displayWidth) }
    val rows = remember(widths, columns) { arrangeInfo(widths, columns) }
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(colors.card)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        rows.forEach { row ->
            val wide = row.size == 1 && widths[row[0]] > WIDE_VALUE_CHARS
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { i ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .semantics(mergeDescendants = true) { },
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(labels[i], style = typography.labelSmall, color = colors.inkSecondary)
                        Text(values[i], style = typography.numericLabel, color = colors.ink)
                    }
                }
                if (!wide) repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** 字体放大到这个倍数以上，键值格、分量格少排一列。 */
internal const val LARGE_FONT_SCALE = 1.3f

// ── 用到它的工具 ──

/**
 * 「用到它的工具」一行（v2 稿）：做好了的工具是可点的分类色药丸；没做的、本机缺硬件的是浅灰药丸，
 * 后面跟白色小标签「待做」「本机不支持」，不可点（和分类页工具卡的待做样式一致）。没有工具时写一句话。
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
            val name = stringResource(tool.name)
            when (tool.state) {
                ToolState.READY -> ToolPill(name, tool.category.color.container, onClick = { onTool(tool.id) })
                ToolState.TODO -> InactiveToolPill(name, stringResource(R.string.datasource_tool_todo))
                ToolState.UNSUPPORTED -> InactiveToolPill(name, stringResource(R.string.datasource_tool_unsupported))
            }
        }
    }
}

@Composable
private fun InactiveToolPill(name: String, status: String) {
    val colors = ToolboxTheme.colors
    Box(
        modifier = Modifier
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .semantics(mergeDescendants = true) { },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .padding(vertical = 4.dp)
                .clip(ToolboxTheme.shapes.pill)
                .background(colors.track)
                .heightIn(min = 40.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(name, style = ToolboxTheme.typography.pillButton, color = colors.ink)
            Text(
                status,
                style = ToolboxTheme.typography.tag,
                color = colors.ink,
                modifier = Modifier
                    .clip(ToolboxTheme.shapes.pill)
                    .background(colors.card)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}

// ── 底部按钮 ──

/**
 * 录制 / 导出 CSV。这一版都不做，和各工具页一样：点了以后按钮文字换成「后续版本提供」约两秒。
 */
@Composable
internal fun LaterActionBar(hint: LaterAction?, onRecord: () -> Unit, onExport: () -> Unit) {
    val later = stringResource(R.string.datasource_later_version)
    ToolActionRow(
        primary = {
            PrimaryActionButton(
                text = if (hint == LaterAction.RECORD) later else stringResource(R.string.datasource_record),
                onClick = onRecord,
                modifier = Modifier.fillMaxWidth(),
                recordDot = true,
            )
        },
        secondary = {
            SecondaryActionButton(
                text = if (hint == LaterAction.EXPORT) later else stringResource(R.string.datasource_export_csv),
                onClick = onExport,
            )
        },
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
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
            .background(if (cell.selected) colors.ink else colors.card)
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
    Box(
        Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(ToolboxTheme.shapes.pill)
            .background(track),
    ) {
        if (fraction > 0f) {
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .clip(ToolboxTheme.shapes.pill)
                    .background(fill),
            )
        }
    }
}
