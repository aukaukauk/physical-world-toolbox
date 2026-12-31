package dev.toolbox.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.nav.Routes
import dev.toolbox.feature.datasource.DetailFormat
import dev.toolbox.feature.datasource.ExportNotice
import dev.toolbox.feature.datasource.SourceExportState
import dev.toolbox.ui.GaugeGlide
import dev.toolbox.ui.LiveGauge
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FadingNumber
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.motionItem
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.sharedCard

/** 「数据源」页签的正文：总数面板，下面两列小卡，最后是「导出清单」。 */
internal fun LazyListScope.sourcesTab(
    sources: HomeSourcesUi,
    live: () -> HomeLive,
    glide: GaugeGlide<SourceKey>,
    onSource: (SourceKey) -> Unit,
    export: SourceExportState,
    onExport: () -> Unit,
    onDismissExport: () -> Unit,
) {
    item(key = "sources-count") {
        CountPanel(sources, live, Modifier.padding(top = ToolboxDimens.HomeSectionGap, bottom = CountGap))
    }
    items(sources.rows.chunked(2), key = { "source-" + it.first().key.encode() }) { pair ->
        Row(
            Modifier
                .motionItem(this, ToolboxTheme.motion)
                .padding(bottom = CellGap),
            horizontalArrangement = Arrangement.spacedBy(CellGap),
        ) {
            pair.forEach { row -> SourceCell(row, live, glide, onClick = { onSource(row.key) }, Modifier.weight(1f)) }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
    // 没有传感器（模拟器、电视盒子）时没有可导出的
    if (sources.rows.any { it.kind == HomeSourceRow.Kind.SENSOR || it.kind == HomeSourceRow.Kind.VENDOR }) {
        item(key = "sources-export") { ExportRow(export, onExport, onDismissExport) }
    }
}

/** 「导出清单」：全部传感器和参数写成一个表格。失败的提示在按钮上方展开。 */
@Composable
private fun ExportRow(export: SourceExportState, onExport: () -> Unit, onDismiss: () -> Unit) {
    Column(Modifier.padding(top = CountGap - CellGap)) {
        AnimatedVisibility(
            visible = export == SourceExportState.Failed,
            enter = ToolboxTheme.motion.expandEnter(),
            exit = ToolboxTheme.motion.collapseExit(),
        ) {
            Box(Modifier.padding(bottom = CellGap)) { ExportNotice(SourceExportState.Failed, onDismiss) }
        }
        val working = export == SourceExportState.Working
        SecondaryActionButton(
            text = stringResource(if (working) R.string.datasource_exporting else R.string.sensorlist_export),
            onClick = onExport,
            modifier = Modifier.fillMaxWidth(),
            enabled = !working,
        )
    }
}

private val CellGap = 10.dp
private val CountGap = 12.dp

/** 本机一共几个传感器、现在读着几个，下面一条按各分类的个数分色。 */
@Composable
private fun CountPanel(sources: HomeSourcesUi, live: () -> HomeLive, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val reading by rememberStructure(live) { live().sources.size }
    val spoken = stringResource(R.string.home_sources_count_description, sources.total, reading)
    Column(
        modifier
            .fillMaxWidth()
            .background(colors.card, ToolboxTheme.shapes.tile)
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .clearAndSetSemantics { contentDescription = spoken },
    ) {
        Row {
            NumericText(sources.total.toString(), Modifier.alignByBaseline(), style = typography.readingLarge, color = colors.ink)
            Text(
                stringResource(R.string.home_sources_count_label),
                Modifier
                    .alignByBaseline()
                    .padding(start = 8.dp)
                    .weight(1f),
                style = typography.segment,
                color = colors.ink,
            )
            Text(
                stringResource(R.string.home_sources_reading, reading),
                Modifier.alignByBaseline(),
                style = typography.segment,
                color = colors.inkSecondary,
            )
        }
        val shares = sources.shares.map { it.category.color.container to it.count }
        Canvas(
            Modifier
                .padding(top = 8.dp, bottom = 2.dp)
                .fillMaxWidth()
                .height(12.dp),
        ) {
            val gap = 3.dp.toPx()
            val radius = CornerRadius(4.dp.toPx())
            val unit = (size.width - gap * (shares.size - 1)) / shares.sumOf { it.second }.coerceAtLeast(1)
            var x = 0f
            shares.forEach { (color, count) ->
                drawRoundRect(color, Offset(x, 0f), Size(unit * count, size.height), radius)
                x += unit * count + gap
            }
        }
    }
}

/** 一格：小仪表、名称、读数。读数变了只更新那几个字，小仪表只重画。 */
@Composable
private fun SourceCell(
    row: HomeSourceRow,
    live: () -> HomeLive,
    glide: GaugeGlide<SourceKey>,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val title = (row.title?.let { stringResource(HomeSourceRow.cellTitle(it)) } ?: row.rawTitle).let {
        if (row.ordinal > 1) stringResource(R.string.home_source_ordinal, it, row.ordinal) else it
    }
    Row(
        modifier = modifier
            .heightIn(min = 68.dp)
            .sharedCard(Routes.dataSource(row.key), ToolboxTheme.shapes.row, colors.card)
            .pressable(onClick = onClick)
            .background(colors.card, ToolboxTheme.shapes.row)
            .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LiveGauge(
            row.gauge,
            { glide.at(row.key)?.takeIf { row.main(it) != null } },
            disc = row.category.color.container,
            modifier = Modifier.size(42.dp),
            present = { glide.has(row.key) && live().sources[row.key]?.let(row::main) != null },
        )
        Column(Modifier.weight(1f)) {
            Text(title, style = typography.label, color = colors.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            CellReading(row, live)
        }
    }
}

@Composable
private fun CellReading(row: HomeSourceRow, live: () -> HomeLive) {
    val missing = stringResource(R.string.value_missing)
    val unit = row.unit?.let { stringResource(it) }
    // 「°」紧贴数字、和数字一样大；别的单位小一号，隔开一点
    val hugs = unit != null && DetailFormat.unitHugsNumber(unit)
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        FadingNumber(
            { row.text(live().sources[row.key])?.let { if (hugs) it + unit else it } ?: missing },
            Modifier
                .alignByBaseline()
                .weight(1f, fill = false),
            style = ToolboxTheme.typography.readingRow,
            color = ToolboxTheme.colors.ink,
        )
        if (unit != null && !hugs) {
            // 没有读数时不写单位
            val present by rememberStructure(row, live) { live().sources[row.key]?.let(row::main) != null }
            val shown = rememberPresence(present)
            if (present) {
                Text(
                    unit,
                    Modifier
                        .alignByBaseline()
                        .graphicsLayer { alpha = shown.value },
                    style = ToolboxTheme.typography.label,
                    color = ToolboxTheme.colors.inkSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}
