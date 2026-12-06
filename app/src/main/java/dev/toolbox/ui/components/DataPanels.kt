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
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlin.math.sin

/**
 * 键值格的一项：上面项目名，下面值。
 *
 * @property wide 占满一整行（型号、厂商、字符串类型这种长文字），不在 1/3 宽的格子里折成好几行。
 */
@Immutable
data class KeyValue(val label: String, val value: String, val wide: Boolean = false)

/**
 * 键值格（v2 数据源详情页的硬件信息：型号 / 量程 / 分辨率 / 实际采样率 / 功耗 / 类型）：
 * 白卡片、圆角 28、内边距 16，[columns] 列，行距 12、列距 10。
 * 项目名 11 / 600 次要文字，值 14 / 700（Space Grotesk，中文自动回落到系统字体）。值太长时换行，不截断。
 *
 * 项目名和值的行高固定为字号的 1.5 倍（和读数卡的标签一样，见 [LabelLineHeight]）：不固定时带中文的格子比旁边纯拉丁字母的
 * 整体低几个 dp，同一行看起来没对齐。
 *
 * 普通的值在词之间换行，各行长度平均（不剩一个字）；「/」后面紧跟字母或数字时不在斜杠后断（「km/h」「WPA2/WPA3」，
 * 见 [KeyValueText.glueSlashes]）。最长的一段不可断文字（「−78 dBm」「123456789」）比格子还宽时整格缩小字号，
 * 最小 10 sp（[WordFit]），缩到最小还放不下才在字母之间断，不裁字。
 *
 * [KeyValue.wide] 的项单独占一行、整行宽，值在「.」「_」「/」后面断行（同 [ToolTopBar] 标题）；其余按顺序每行 [columns] 个。宽项会让它前面没排满的那一行提前结束，
 * 所以一般把宽项放在最前面（数据源页就是这样排的）。排法见 [keyValueRows]。
 *
 * 和 [ReadingCard] 的分工：工具页「三连读数卡」（占空比 / 上限 / 周期、RGB / HSL / 亮度）是三张独立的卡片，
 * 用 [ReadingCardRow] + [ReadingCard]（RGB 这种长值用 `ReadingCardSize.Compact`）；
 * 一张卡片里排很多小项、值不需要大字的，用这个。
 *
 * @param columns 每行几项。默认按字体大小定：1.3 倍及以上两列，否则三列（[KeyValueLayout.defaultColumns]）；
 *   大字体下三列每格只有一百来 dp，带单位的值几乎都要折行。
 */
@Composable
fun KeyValueGrid(
    items: List<KeyValue>,
    modifier: Modifier = Modifier,
    columns: Int = KeyValueLayout.defaultColumns(LocalDensity.current.fontScale),
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val rows = remember(items, columns) { keyValueRows(items.map { it.wide }, columns) }
    val labelStyle = typography.labelSmall.copy(lineHeight = LabelLineHeight, lineHeightStyle = LabelLineStyle)
    val wideValueStyle = typography.numericLabel.copy(lineHeight = LabelLineHeight, lineHeightStyle = LabelLineStyle)
    val valueStyle = wideValueStyle.headingLineBreak()
    val valueFit = remember(valueStyle.fontSize) { WordFit(minFontSize = KeyValueMinFontSize, maxFontSize = valueStyle.fontSize) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(colors.card)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        rows.forEach { row ->
            val wideRow = row.size == 1 && items[row[0]].wide
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { i ->
                    val item = items[i]
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .semantics(mergeDescendants = true) { },
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(item.label, style = labelStyle, color = colors.inkSecondary)
                        if (item.wide) {
                            // 厂商传感器名这种没有空格的长串，在「.」「_」「/」后面断行，不从单词中间折断；读屏仍念原文
                            Text(
                                TitleFit.breakable(item.value),
                                style = wideValueStyle,
                                color = colors.ink,
                                modifier = Modifier.semantics { contentDescription = item.value },
                            )
                        } else {
                            val shown = KeyValueText.glueSlashes(item.value)
                            Text(
                                shown,
                                style = valueStyle,
                                color = colors.ink,
                                autoSize = valueFit,
                                // 插了词连接符时读屏念原文
                                modifier = if (shown !== item.value) Modifier.semantics { contentDescription = item.value } else Modifier,
                            )
                        }
                    }
                }
                if (!wideRow) repeat(columns - row.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
}

/** [KeyValueGrid] 的值整词放不下时最小缩到多大。 */
private val KeyValueMinFontSize = 10.sp

/** [KeyValueGrid] 默认几列。纯函数，单元测试覆盖。 */
internal object KeyValueLayout {
    /** 从这个字体倍数起算大字体，默认两列。 */
    const val LargeFontScale = 1.3f

    fun defaultColumns(fontScale: Float): Int = if (fontScale >= LargeFontScale) 2 else 3
}

/** [KeyValueGrid] 里值的文字处理。纯函数，单元测试覆盖。 */
internal object KeyValueText {
    private const val WORD_JOINER = '\u2060'

    /**
     * 「/」后面紧跟字母或数字时插一个 U+2060（词连接符），不在斜杠后面断行：「m/s²」「km/h」「WPA2/WPA3」整段换行。
     * 斜杠后面是空格的（「3 / 8」）照常可以断。没有要插的地方时返回原来的字符串对象。
     */
    fun glueSlashes(value: String): String {
        if (value.indexOf('/') < 0) return value
        var out: StringBuilder? = null
        for (i in value.indices) {
            val c = value[i]
            out?.append(c)
            if (c == '/' && i + 1 < value.length && value[i + 1].isLetterOrDigit()) {
                if (out == null) out = StringBuilder(value.length + 4).append(value, 0, i + 1)
                out.append(WORD_JOINER)
            }
        }
        return out?.toString() ?: value
    }
}

/**
 * [KeyValueGrid] 的排法：按顺序，宽项（[wide] 为 true）单独一行，其余每行最多 [columns] 个；
 * 遇到宽项时前面没排满的那一行先结束。返回的每一行是若干项的下标。纯函数，单元测试覆盖。
 */
internal fun keyValueRows(wide: List<Boolean>, columns: Int): List<List<Int>> {
    val perRow = columns.coerceAtLeast(1)
    val rows = mutableListOf<List<Int>>()
    var current = mutableListOf<Int>()
    fun endRow() {
        if (current.isNotEmpty()) rows.add(current)
        current = mutableListOf()
    }
    wide.forEachIndexed { i, isWide ->
        if (isWide) {
            endRow()
            rows.add(listOf(i))
        } else {
            current.add(i)
            if (current.size == perRow) endRow()
        }
    }
    endRow()
    return rows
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
            Text(label, style = ToolboxTheme.typography.label.headingLineBreak(), color = ToolboxTheme.colors.inkSecondary)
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
 * 各行的数值一栏一样宽：至少 56 dp，并且放得下出现过的最长的值（大字体下也是，按当前字号量）。
 * 这个宽度只增不减，数值位数变化时各行的轴名不跟着左右跳。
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
    val style = ToolboxTheme.typography.readingInline
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    // 见过的最长的值有多宽（像素）。字号或屏幕密度变了重新量
    val widest = remember(style, density) { IntArray(1) }
    // 读数每秒几十次，同一个字符串只量一次（量过的宽度记下来）
    val widths = remember(style, density, measurer) { TextWidthCache() }
    widest[0] = axisValueWidth(
        widest[0],
        v.map { value -> widths.width(value) { measurer.measure(it, style, maxLines = 1, softWrap = false).size.width } },
    )
    val valueWidth = with(density) { maxOf(56.dp, widest[0].toDp()) }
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
                    style = style,
                    textAlign = TextAlign.End,
                    autoShrink = false,
                    modifier = Modifier.width(valueWidth),
                )
            }
        }
    }
}

/** [AxisValues] 数值一栏的宽度：之前的宽度和这次各个值的宽度取最大，只增不减。 */
internal fun axisValueWidth(previous: Int, valueWidths: List<Int>): Int = maxOf(previous, valueWidths.maxOrNull() ?: 0)

/**
 * 量过的文字宽度（像素），按字符串记。读数在一小撮值之间来回跳（噪声），记下来以后大多不用再量。
 * 记满 [capacity] 个就清空重来，不会无限增长。只在主线程用。
 */
internal class TextWidthCache(private val capacity: Int = 256) {
    private val widths = HashMap<String, Int>()

    /** [text] 的宽度；没量过时用 [measure] 量一次并记下。 */
    fun width(text: String, measure: (String) -> Int): Int {
        widths[text]?.let { return it }
        if (widths.size >= capacity) widths.clear()
        return measure(text).also { widths[text] = it }
    }
}

/**
 * 「最近 10 秒」这种带标题的白卡片：圆角 28、内边距 16、块间距 10，标题 15 / 800，右边放图例。
 * 标题和图例之间至少隔 8；一行放不下时图例折到标题下面。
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
                style = ToolboxTheme.typography.secondaryButton.headingLineBreak(),
                color = ToolboxTheme.colors.ink,
                // SpaceBetween 在两项正好占满一行时没有余量可分，标题和图例会贴在一起；尾部留白保证并排时至少隔 8，
                // 放不下时图例折到下一行，这段留白在行尾看不见。不取更大：有的卡片在常见手机宽度下本来只隔 10 dp 左右并排，留白再大图例就被挤到下一行
                modifier = Modifier.padding(end = 8.dp).semantics { heading() },
            )
            legend?.invoke()
        }
        content()
    }
}

@Preview(name = "数据源页部件", widthDp = 390, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "数据源页部件 · 窄屏大字", widthDp = 360, fontScale = 1.5f, backgroundColor = 0xFFF4F2EE, showBackground = true)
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
                    KeyValue("型号", "LSM6DSO Accelerometer Non-wakeup", wide = true),
                    KeyValue("厂商", "STMicroelectronics", wide = true),
                    KeyValue("量程", "±78.5\u00A0m/s²"), KeyValue("分辨率", "0.0024\u00A0m/s²"),
                    KeyValue("实际采样率", "200\u00A0Hz"), KeyValue("功耗", "0.17\u00A0mA"),
                    // 和真实数据一样只在「硬件」和「传感器」之间能断
                    KeyValue("类型", "硬\u2060件传\u2060感\u2060器"),
                ),
            )
        }
    }
}
