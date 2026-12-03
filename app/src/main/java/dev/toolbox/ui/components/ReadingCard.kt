package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 读数卡里数字的大小，对应原型里的三种用法。 */
enum class ReadingCardSize {
    /** 24 sp：最小 / 平均 / 最大统计格。 */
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
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val container = if (dark) colors.ink else colors.card
    val primary = if (dark) colors.onInk else colors.ink
    val secondary = if (dark) colors.onInkSecondary else colors.inkSecondary
    val valueStyle: TextStyle = when (size) {
        ReadingCardSize.Small -> typography.readingStat
        ReadingCardSize.Medium -> typography.readingCard
        ReadingCardSize.Large -> typography.readingCardLarge
    }
    Column(
        modifier = modifier
            .then(if (onClick != null) Modifier.pressable(onClick = onClick) else Modifier)
            .clip(ToolboxTheme.shapes.card)
            .background(container)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(text = label, style = typography.label, color = secondary)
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
            Text(text = caption, style = typography.label, color = secondary)
        }
    }
}

/**
 * 一排等宽等高的卡片，间距 10 dp。原型里的三格读数都是这样排的。
 * 子项不用加 weight 或 fillMaxHeight；每格的宽度是均分的，高度取最高的那格。
 */
@Composable
fun ReadingCardRow(
    modifier: Modifier = Modifier,
    spacing: Dp = ToolboxDimens.GridGap,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        if (measurables.isEmpty()) return@Layout layout(0, 0) {}
        val gap = spacing.roundToPx()
        val totalWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.minWidth
        val cellWidth = ((totalWidth - gap * (measurables.size - 1)) / measurables.size).coerceAtLeast(0)
        // 先问每格在这个宽度下需要多高，取最高的，再统一按这个高度测量
        val height = measurables.maxOf { it.maxIntrinsicHeight(cellWidth) }
            .coerceIn(constraints.minHeight, if (constraints.hasBoundedHeight) constraints.maxHeight else Int.MAX_VALUE)
        val placeables = measurables.map { it.measure(Constraints.fixed(cellWidth, height)) }
        layout(totalWidth, height) {
            var x = 0
            placeables.forEach {
                it.placeRelative(x, 0)
                x += cellWidth + gap
            }
        }
    }
}

@Preview(name = "读数卡", widthDp = 360, backgroundColor = 0xFFF2F4F7, showBackground = true)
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
                ReadingCard("测光表", "318", caption = "lux", onClick = {})
                ReadingCard("水平仪", "0.6°", caption = "倾角", onClick = {})
                ReadingCard("指南针", "247°", caption = "西南", onClick = {})
            }
        }
    }
}
