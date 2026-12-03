package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.sin

/** 键值格的一项：上面项目名，下面值。 */
@Immutable
data class KeyValue(val label: String, val value: String)

/**
 * 键值格（v2 数据源详情页的硬件信息：型号 / 量程 / 分辨率 / 实际采样率 / 功耗 / 类型）：
 * 白卡片、圆角 28、内边距 16，[columns] 列（默认 3），行距 12、列距 10。
 * 项目名 11 / 600 次要文字，值 14 / 700（Space Grotesk，中文自动回落到系统字体）。值太长时换行，不截断。
 *
 * 和 [ReadingCard] 的分工：工具页「三连读数卡」（占空比 / 上限 / 周期、RGB / HSL / 亮度）是三张独立的卡片，
 * 用 [ReadingCardRow] + [ReadingCard]（RGB 这种长值用 `ReadingCardSize.Compact`）；
 * 一张卡片里排很多小项、值不需要大字的，用这个。
 */
@Composable
fun KeyValueGrid(
    items: List<KeyValue>,
    modifier: Modifier = Modifier,
    columns: Int = 3,
) {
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
        items.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { item ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .semantics(mergeDescendants = true) { },
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(item.label, style = typography.labelSmall, color = colors.inkSecondary)
                        Text(item.value, style = typography.numericLabel, color = colors.ink)
                    }
                }
                repeat(columns - row.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * 数据源详情页的主读数区（v2 稿 Data*.dc.html）：白卡片、圆角 32、内边距 20 / 18。
 * 左边是小标签（「合成值 |a|」）和 64 sp 读数 + 18 sp 单位，右边 [trailing] 放多轴分量（[AxisValues]）。
 * 两边底部对齐；窄屏大字时右边换到下面。
 *
 * v0.0.1 的数据源页用分类色的 [InstrumentPanel]；v2 稿改成白底，分类色只留在列表圆点和药丸上。
 *
 * @param value lambda：读数每秒几十次，只重组读数那一块。
 */
@Composable
fun DataReadingPanel(
    label: String,
    value: () -> String,
    unit: String?,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.dataPanel)
            .background(ToolboxTheme.colors.card)
            .padding(horizontal = 20.dp, vertical = 18.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        itemVerticalAlignment = Alignment.Bottom,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary)
            PanelValue(value, unit)
        }
        trailing?.invoke()
    }
}

@Composable
private fun PanelValue(value: () -> String, unit: String?) {
    HeroReading(
        value = value(),
        unit = unit,
        style = ToolboxTheme.typography.readingLarge,
        unitStyle = ToolboxTheme.typography.unitMedium,
    )
}

/**
 * 多轴分量（数据源主读数区右边）：每行「线样 + 轴名」和右对齐的数值（16 / 700 等宽）。
 * 线样和 [TimeSeriesChart] 里对应的线一致，读者一眼对得上哪条线是哪个轴。
 *
 * @param values lambda，按 [labels] 的顺序返回已格式化的值（「+0.21」）；只重组这一块。
 */
@Composable
fun AxisValues(
    labels: List<String>,
    lines: List<ChartLine>,
    values: () -> List<String>,
    modifier: Modifier = Modifier,
) {
    val v = values()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.End) {
        labels.forEachIndexed { i, label ->
            Row(
                modifier = Modifier.semantics(mergeDescendants = true) { },
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChartLegend(label, line = lines.getOrNull(i))
                NumericText(
                    v.getOrElse(i) { "" },
                    style = ToolboxTheme.typography.readingInline,
                    textAlign = TextAlign.End,
                    autoShrink = false,
                    modifier = Modifier.widthIn(min = 56.dp),
                )
            }
        }
    }
}

/**
 * 「最近 10 秒」这种带标题的白卡片：圆角 28、内边距 16、块间距 10，标题 15 / 800，右边放图例。
 * 里面一般是一个 [TimeSeriesChart]。
 */
@Composable
fun ChartCard(
    title: String,
    modifier: Modifier = Modifier,
    legend: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(ToolboxTheme.colors.card)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                style = ToolboxTheme.typography.secondaryButton,
                color = ToolboxTheme.colors.ink,
                modifier = Modifier.semantics { heading() },
            )
            legend?.invoke()
        }
        content()
    }
}

@Preview(name = "数据源页部件", widthDp = 390, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Preview(name = "数据源页部件 · 窄屏大字", widthDp = 360, fontScale = 1.5f, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Composable
private fun DataPanelsPreview() {
    ToolboxTheme(reducedMotion = true) {
        val lines = ChartLines.threeAxisWithMagnitude
        val n = 81
        val buffer = remember {
            TimeSeriesBuffer.of(
                10_000,
                List(n) { 0.21f + 0.4f * sin(it * 0.3f) },
                List(n) { 0.08f + 0.2f * sin(it * 0.2f) },
                List(n) { 9.8f + 0.1f * sin(it * 0.5f) },
                List(n) { 9.82f + 0.1f * sin(it * 0.5f) },
            )
        }
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            DataReadingPanel("合成值 |a|", { "9.82" }, "m/s²") {
                AxisValues(listOf("X", "Y", "Z"), lines, { listOf("+0.21", "+0.08", "+9.80") })
            }
            ChartCard("最近 10 秒", legend = { ChartLegend("粗线是合成值 · 纵轴 −4 到 12 m/s²", line = lines[3]) }) {
                TimeSeriesChart(buffer, lines, "加速度计最近十秒的曲线", range = ChartRange.Fixed(-4f, 12f), referenceLines = listOf(0f))
            }
            KeyValueGrid(
                listOf(
                    KeyValue("型号", "LSM6DSO"), KeyValue("量程", "±78.5 m/s²"), KeyValue("分辨率", "0.0024 m/s²"),
                    KeyValue("实际采样率", "200 Hz"), KeyValue("功耗", "0.17 mA"), KeyValue("类型", "硬件传感器"),
                ),
            )
        }
    }
}
