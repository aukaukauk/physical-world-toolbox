package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.toolbox.ui.theme.LocalReducedMotion
import dev.toolbox.ui.theme.LocalToolboxMotion
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import dev.toolbox.ui.theme.sharedCard

/** 读数卡里数字的大小，对应原型里的三种用法。 */
enum class ReadingCardSize {
    /** 18 sp：值比较长的读数，例如色彩侦测的「RGB 94 107 140」「HSL」。 */
    Compact,

    /** 24 sp：最小 / 平均 / 最大统计格；v2 新工具页的三连读数（占空比、调制深度……）。 */
    Small,

    /** 28 sp：指南针、天空图的三格读数，首页常用读数。 */
    Medium,

    /** 30 sp：水平仪的三格读数。 */
    Large,
}

/**
 * 读数卡：上面一行小标签，下面一个读数，可选再加一行说明（例如单位）。
 * 白底是普通读数；深底（[dark] = true）用来突出一组里最主要的那一格，例如水平仪的「倾角」。
 *
 * 读数放不下时自动缩小（窄屏三格并排时常见）；标签和说明可以换行。
 * 一排多格时放进 [ReadingCardRow]，它负责等宽、等高和间距。
 *
 * @param value 已格式化好的读数文字，例如「+1.2°」。
 * @param numeric 读数是数字时用 Space Grotesk；为 false 时用系统字体（例如「良好」这种文字状态）。
 * @param caption 读数下面的一行说明，例如首页常用读数的单位「lux」。
 * @param onClick 不为 null 时整张卡可点，带按下缩放。
 * @param onClickLabel 可点时读屏念的「点了做什么」，例如「复制 RGB 格式的颜色值」；为 null 时只念「点按两次即可激活」。
 * @param sharedKey 可点时点开的页面的路由：页面从这张卡展开、关闭时收回来（[sharedCard]）。
 */
@Composable
fun ReadingCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    dark: Boolean = false,
    size: ReadingCardSize = ReadingCardSize.Medium,
    numeric: Boolean = true,
    caption: String? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    sharedKey: String? = null,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val container = if (dark) colors.inkFill else colors.card
    val primary = if (dark) colors.onInk else colors.ink
    val secondary = if (dark) colors.onInkSecondary else colors.inkSecondary
    val valueStyle: TextStyle = when (size) {
        ReadingCardSize.Compact -> typography.readingRow
        ReadingCardSize.Small -> typography.readingStat
        ReadingCardSize.Medium -> typography.readingCard
        ReadingCardSize.Large -> typography.readingCardLarge
    }
    val labelStyle = typography.label.copy(lineHeight = LabelLineHeight, lineHeightStyle = LabelLineStyle).headingLineBreak()
    Column(
        modifier = modifier
            .then(if (onClick != null) Modifier.sharedCard(sharedKey, ToolboxTheme.shapes.card).pressable(onClickLabel = onClickLabel, onClick = onClick) else Modifier)
            .clip(ToolboxTheme.shapes.card)
            .background(container)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(text = label, style = labelStyle, color = secondary)
        if (numeric) {
            NumericText(text = value, style = valueStyle, color = primary, modifier = Modifier.fillMaxWidth())
        } else {
            // 原型「校准状态 · 良好」：系统字体 800，比数字小 6 sp，行高 1.4，和旁边的数字格大致等高
            Text(
                text = value,
                style = typography.pageTitle.copy(
                    fontSize = (valueStyle.fontSize.value - 6).sp,
                    lineHeight = (valueStyle.fontSize.value * 1.1).sp,
                ),
                color = primary,
            )
        }
        if (caption != null) {
            Text(text = caption, style = labelStyle, color = secondary)
        }
    }
}

/**
 * 读数卡标签和说明的行高：固定为字号的 1.5 倍，字形按字体上下的比例放进这一行。
 *
 * 不固定时，一行有多高、基线在哪取决于用到的字体：「RGB」「lux」这种拉丁字母用 Roboto，「亮度」「倾角」用中文字体，
 * 后者上下都高一截。同一排卡片里，拉丁字母的标签和下面的数字会比中文的高出几个像素，看起来没对齐。
 * 固定行高、按比例放置（[LineHeightStyle.Alignment.Proportional]）以后，两种字体的基线位置只差零点几个像素。
 */
private val LabelLineHeight = 1.5.em
private val LabelLineStyle = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Proportional,
    trim = LineHeightStyle.Trim.None,
)

/**
 * 一排等宽等高的卡片，间距 10 dp。原型里的三格读数都是这样排的。
 * 子项不用加 weight 或 fillMaxHeight；每格的宽度是均分的，高度取最高的那格。
 *
 * 高度按每格 **实际测量** 的结果取最高值，不用固有高度：`FlowRow`、自动缩小的文字报的固有高度
 * 会偏小，换行后的内容会被裁掉。做法是把内容组合两份，一份只用来量高度（不放置、不绘制，
 * 里面的循环动画按「减少动态效果」处理，不白跑），一份按统一高度放置。
 */
@Composable
fun ReadingCardRow(
    modifier: Modifier = Modifier,
    spacing: Dp = ToolboxDimens.GridGap,
    content: @Composable () -> Unit,
) {
    SubcomposeLayout(modifier) { constraints ->
        val gap = spacing.roundToPx()
        val totalWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
        val probes = subcompose(RowSlot.Measure) { MeasureOnly(content) }
        if (probes.isEmpty()) return@SubcomposeLayout layout(0, 0) {}
        val cellWidth = ((totalWidth - gap * (probes.size - 1)) / probes.size).coerceAtLeast(0)
        val height = probes.maxOf { it.measure(Constraints(minWidth = cellWidth, maxWidth = cellWidth)).height }
            .coerceIn(constraints.minHeight, if (constraints.hasBoundedHeight) constraints.maxHeight else Int.MAX_VALUE)
        val placeables = subcompose(RowSlot.Place, content).map { it.measure(Constraints.fixed(cellWidth, height)) }
        layout(totalWidth, height) {
            var x = 0
            placeables.forEach {
                it.placeRelative(x, 0)
                x += cellWidth + gap
            }
        }
    }
}

private enum class RowSlot { Measure, Place }

/** 只用来量尺寸的那份内容：关掉动画，免得看不见的副本也在每帧跑。 */
@Composable
private fun MeasureOnly(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalReducedMotion provides true,
        LocalToolboxMotion provides ToolboxMotion(reduced = true),
        content = content,
    )
}

@Preview(name = "读数卡", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun ReadingCardPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ReadingCardRow {
                ReadingCard("倾角", "1.2°", dark = true, size = ReadingCardSize.Large)
                ReadingCard("左右 X", "+0.8°", size = ReadingCardSize.Large)
                ReadingCard("前后 Y", "−12.9°", size = ReadingCardSize.Large)
            }
            ReadingCardRow {
                ReadingCard("磁场 μT", "47.3", dark = true)
                ReadingCard("磁偏角", "−5.8°")
                ReadingCard("校准状态", "良好", numeric = false)
            }
            ReadingCardRow {
                ReadingCard("最小", "41.2", size = ReadingCardSize.Small)
                ReadingCard("平均", "46.0", size = ReadingCardSize.Small)
                ReadingCard("最大", "73.9", size = ReadingCardSize.Small)
            }
            ReadingCardRow {
                ReadingCard("RGB", "94 107 140", size = ReadingCardSize.Compact)
                ReadingCard("HSL", "222 19 46", size = ReadingCardSize.Compact)
                ReadingCard("亮度", "42%", size = ReadingCardSize.Compact)
            }
            ReadingCardRow {
                ReadingCard("测光表", "318", caption = "lx", onClick = {})
                ReadingCard("水平仪", "0.6°", caption = "倾角", onClick = {})
                ReadingCard("指南针", "247°", caption = "西南", onClick = {})
            }
        }
    }
}
