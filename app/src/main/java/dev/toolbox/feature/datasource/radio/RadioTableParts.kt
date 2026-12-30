package dev.toolbox.feature.datasource.radio

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecorderState
import dev.toolbox.feature.datasource.ToolChip
import dev.toolbox.feature.datasource.ToolState
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ColumnFontFit
import dev.toolbox.ui.components.LocalColumnFontFit
import dev.toolbox.ui.components.LocalFloatingActions
import dev.toolbox.ui.components.LocalTableColumn
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.StatusTag
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.columnFontFitWidth
import dev.toolbox.ui.components.floatingHalo
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/*
 * 蓝牙、GNSS 原始观测量两页共用的部件：信号表格、底部的「录制 + 相关工具」按钮行。只在这个包里用。
 */

/**
 * 表格的一列：按 [weight] 分宽度（大字体、窄屏时按比例一起缩），[alignEnd] 为 true 时靠右（数字列）。
 */
internal class TableColumn(val weight: Float, val alignEnd: Boolean)

/** 表头、行之间的竖向间距和列间距。 */
private val TableGap = 6.dp

/**
 * 信号表格（DataBt / DataGnss 稿）：白色大卡片，表头一行 11 sp 次要色，每行上面一条 2 dp 的底色分隔线，
 * 最后一行灰色小字说明显示了几条、怎么排的。没有行时（[rows] 为空）只有表头；读不到有原因的，用 [emptyText] 写在行的位置。
 *
 * 同一列的数字格（[NumberCell]）字号一致：哪一格放不下缩小了，下一帧整列跟着缩到同样大（[ColumnFontFit]）。
 * 整列字号只缩不放，直到表格宽度或字体设置变化。
 *
 * 表头对读屏隐藏：每行自己带「列名 值」的完整描述（见 [TableRow]）。
 */
@Composable
internal fun SignalTable(
    columns: List<TableColumn>,
    headers: List<String>,
    footer: String?,
    modifier: Modifier = Modifier,
    emptyText: String? = null,
    rows: @Composable ColumnScope.() -> Unit,
) {
    val colors = ToolboxTheme.colors
    val fit = remember(LocalDensity.current) { ColumnFontFit() }
    CompositionLocalProvider(LocalColumnFontFit provides fit) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                // 第一批行来了、行数变了，卡片平滑地变高，不把下面的一下顶开
                .animateContentSize(ToolboxTheme.motion.layoutChange(IntSize.VisibilityThreshold))
                .columnFontFitWidth(fit)
                .background(colors.card, ToolboxTheme.shapes.tile)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            CellRow(
                columns = columns,
                modifier = Modifier
                    .heightIn(min = 28.dp)
                    .clearAndSetSemantics { },
            ) { i ->
                Text(
                    text = headers[i],
                    style = ToolboxTheme.typography.labelSmall,
                    color = colors.inkSecondary,
                    textAlign = if (columns[i].alignEnd) TextAlign.End else TextAlign.Start,
                )
            }
            if (emptyText != null) {
                Divider()
                Text(
                    text = emptyText,
                    style = ToolboxTheme.typography.note,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(vertical = 10.dp),
                )
            } else {
                rows()
            }
            if (footer != null) {
                Text(
                    text = footer,
                    style = ToolboxTheme.typography.labelSmall,
                    color = colors.inkSecondary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

/**
 * 表格的一行：上面一条分隔线，最小高 36 dp。[description] 是读屏念的整行内容（「名称 手环，RSSI dBm −55」），
 * 各格的文字对读屏隐藏。
 */
@Composable
internal fun TableRow(
    columns: List<TableColumn>,
    description: String,
    cell: @Composable (Int) -> Unit,
) {
    val line = ToolboxTheme.colors.background
    CellRow(
        columns = columns,
        modifier = Modifier
            .heightIn(min = 36.dp)
            .drawBehind {
                val stroke = 2.dp.toPx()
                drawLine(line, Offset(0f, stroke / 2), Offset(size.width, stroke / 2), strokeWidth = stroke)
            }
            .padding(top = 2.dp)
            .clearAndSetSemantics { contentDescription = description },
        cell = cell,
    )
}

/**
 * 读屏念的整行：表头和值成对，「名称 手环，地址尾 …C1:07」。
 * 表头里控制折行的 U+2060（见 strings_source_gnss_raw.xml）在这里去掉。
 */
@Composable
internal fun rowDescription(headers: List<String>, values: List<String>): String {
    val separator = stringResource(R.string.radio_table_separator)
    return headers.zip(values)
        .map { (h, v) -> stringResource(R.string.radio_table_cell, h.replace(WORD_JOINER, ""), v) }
        .joinToString(separator)
}

private const val WORD_JOINER = "\u2060"

@Composable
private fun Divider() {
    val line = ToolboxTheme.colors.background
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 2.dp)
            .background(line),
    )
}

@Composable
private fun CellRow(columns: List<TableColumn>, modifier: Modifier, cell: @Composable (Int) -> Unit) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(TableGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        columns.forEachIndexed { i, column ->
            Box(
                modifier = Modifier.weight(column.weight),
                contentAlignment = if (column.alignEnd) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                // 数字格靠它知道自己在哪一列，和同一列的格子统一字号
                CompositionLocalProvider(LocalTableColumn provides i) { cell(i) }
            }
        }
    }
}

// ── 单元格 ──

/**
 * 数字格：14 / 700 等宽数字，放不下时自动缩小。在 [SignalTable] 里时按所在列的统一比例排，
 * 排完把自己缩到多小报给这一列（[ColumnFontFit]）；新来一个更长的值时它先自己缩，下一帧整列跟上。
 */
@Composable
internal fun NumberCell(text: String, color: Color = Color.Unspecified) {
    val base = ToolboxTheme.typography.numericLabel
    val resolvedColor = color.takeOrElse { ToolboxTheme.colors.ink }
    val fit = LocalColumnFontFit.current
    val column = LocalTableColumn.current
    if (fit == null || column < 0) {
        NumericText(text = text, style = base, color = resolvedColor)
        return
    }
    val density = LocalDensity.current
    val style = fit.style(base, column)
    NumericText(
        text = text,
        style = style,
        color = resolvedColor,
        onFontSizeResolved = { size -> fit.report(column, base, style, size, density) },
    )
}

/** 文字格（设备名）：14 / 700 系统字体，一行，放不下时省略号。 */
@Composable
internal fun TextCell(text: String, color: Color = Color.Unspecified) {
    Text(
        text = text,
        style = ToolboxTheme.typography.bodyStrong,
        color = color.takeOrElse { ToolboxTheme.colors.ink },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** 小字格（地址尾、载波相位状态）：12 sp，一行。 */
@Composable
internal fun SmallCell(text: String, color: Color = Color.Unspecified, numeric: Boolean = false) {
    if (numeric) {
        NumericText(text = text, style = ToolboxTheme.typography.numericCaption, color = color.takeOrElse { ToolboxTheme.colors.ink })
    } else {
        Text(
            text = text,
            style = ToolboxTheme.typography.label,
            color = color.takeOrElse { ToolboxTheme.colors.ink },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 浅灰小标签格（「BLE」「L1」「B2a」）。标签不折行：大字体下格子比标签窄时，标签向右伸进列间距，
 * 不把「B1C」拆成两行。
 */
@Composable
internal fun TagCell(text: String) {
    Tag(text, compact = true, modifier = Modifier.wrapContentWidth(align = Alignment.Start, unbounded = true))
}

// ── 底部按钮 ──

/**
 * 底部按钮行：左边录制按钮（[RecordingActionRow]：空闲「● 录制」，录制中「停止 01:23」，上面一条录制状态），
 * 右边链到相关工具的按钮（分类色胶囊，见 [ToolLinkButton]）。
 *
 * @param enabled 能不能开始录（扫描、观测量正在进行）。在录时总能停。
 */
@Composable
internal fun RadioActionBar(
    recording: RecorderState,
    onRecord: () -> Unit,
    onOpenRecord: (String) -> Unit,
    onDismissRecording: () -> Unit,
    enabled: Boolean,
    tool: ToolChip?,
    onTool: (ToolId) -> Unit,
) {
    RecordingActionRow(
        state = recording,
        onToggle = onRecord,
        onOpenRecord = onOpenRecord,
        onDismiss = onDismissRecording,
        enabled = enabled,
        secondary = tool?.let { { ToolLinkButton(it, onTool) } },
    )
}

/**
 * 链到工具的按钮（稿里「蓝牙扫描」「卫星天空图」）：工具所属分类色的胶囊，高 60，15 / 800 深字。
 * 工具还没做或本机不支持时是浅灰底、不可点，后面跟白色小标签「待做」「本机不支持」
 * （和「用到它的工具」药丸、分类页工具卡的待做样式一致）。浮在内容上方时和旁边的主按钮一样四周带一圈淡阴影。
 */
@Composable
internal fun ToolLinkButton(tool: ToolChip, onTool: (ToolId) -> Unit, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val ready = tool.state == ToolState.READY
    val shape = ToolboxTheme.shapes.pill
    Row(
        modifier = modifier
            .heightIn(min = ToolboxDimens.ActionButtonHeight)
            .pressable(enabled = ready) { onTool(tool.id) }
            .floatingHalo(shape, colors.ink, LocalFloatingActions.current)
            .background(if (ready) tool.category.color.container else colors.track, shape)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(tool.name),
            style = ToolboxTheme.typography.secondaryButton,
            color = colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f, fill = false),
        )
        when (tool.state) {
            ToolState.READY -> Unit
            ToolState.TODO -> StatusTag(stringResource(R.string.datasource_tool_todo))
            ToolState.UNSUPPORTED -> StatusTag(stringResource(R.string.datasource_tool_unsupported))
        }
    }
}
