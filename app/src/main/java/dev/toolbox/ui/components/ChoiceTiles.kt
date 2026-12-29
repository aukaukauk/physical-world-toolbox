package dev.toolbox.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.haptics.rememberSelectionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 几选一里的一块：平时白底，选中的深底白字，颜色平滑过渡。里面放什么由 [content] 画，参数是该用的前景色。
 * 一组方块外面要套 `Modifier.selectableGroup()`。
 */
@Composable
fun ChoiceTile(
    selected: Boolean,
    onClick: () -> Unit,
    height: Dp,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.(Color) -> Unit,
) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val interaction = remember { MutableInteractionSource() }
    val background by animateColorAsState(if (selected) colors.inkFill else colors.card, motion.controlColor(), label = "tile-bg")
    val foreground by animateColorAsState(if (selected) colors.onInk else colors.ink, motion.controlColor(), label = "tile-fg")
    Column(
        modifier = modifier
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            )
            .pressScale(interaction)
            .clip(ToolboxTheme.shapes.card)
            .background(background)
            .height(height),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        content(foreground)
    }
}

/**
 * 只有字的一组方块，每排 [columns] 块，全部看得见，不用横滑。字短的用 [textStyle] 默认的卡片标题字号；
 * 一排五块这种窄格子传小一号的字。
 */
@Composable
fun ChoiceTiles(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    columns: Int,
    modifier: Modifier = Modifier,
    tileHeight: Dp = 56.dp,
    textStyle: TextStyle = ToolboxTheme.typography.cardTitle,
) {
    val haptic = rememberSelectionHaptic(selectedIndex, "ChoiceTiles")
    Column(modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
        labels.indices.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                row.forEach { index ->
                    ChoiceTile(
                        selected = index == selectedIndex,
                        onClick = {
                            haptic.noteTap(index, selectedIndex)
                            onSelect(index)
                        },
                        height = tileHeight,
                        modifier = Modifier.weight(1f),
                    ) { color ->
                        Text(labels[index], style = textStyle, color = color, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

/**
 * 一排带小图的方块：图在上、字在下。[glyph] 画第几块的图，大小是 [glyphSize]，颜色跟着选中变。
 *
 * @param descriptions 读屏念的话；为 null 时念 [labels]。光看字分不清哪块是哪块时要给。
 */
@Composable
fun GlyphTiles(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    descriptions: List<String>? = null,
    glyphSize: DpSize = DpSize(28.dp, 28.dp),
    glyph: DrawScope.(index: Int, color: Color) -> Unit,
) {
    val haptic = rememberSelectionHaptic(selectedIndex, "GlyphTiles")
    Row(modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
        labels.forEachIndexed { index, label ->
            ChoiceTile(
                selected = index == selectedIndex,
                onClick = {
                    haptic.noteTap(index, selectedIndex)
                    onSelect(index)
                },
                height = 68.dp,
                modifier = Modifier.weight(1f).semantics { descriptions?.let { contentDescription = it[index] } },
            ) { color ->
                Canvas(Modifier.size(glyphSize)) { glyph(index, color) }
                Text(label, style = ToolboxTheme.typography.label, color = color, maxLines = 1, softWrap = false)
            }
        }
    }
}

/** 小图里的一条曲线：[f] 的横坐标 0..1，结果 −1..1。 */
fun DrawScope.curveGlyph(color: Color, f: (Double) -> Double) {
    val stroke = 2.5.dp.toPx()
    val path = Path()
    val steps = 120
    for (i in 0..steps) {
        val t = i.toDouble() / steps
        val x = stroke / 2 + (size.width - stroke) * t.toFloat()
        val y = center.y - size.height * 0.3f * f(t).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/**
 * 名称在左、选项在右的一行，放在 [OptionCard] 里。只有不写名称看不懂的开关才用它；看选项就明白的直接用
 * [OptionGroup]，不写名称、不垫白底，放在主读数区和下面的卡片之间。
 */
@Composable
fun OptionLine(
    label: String,
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
        OptionGroup(labels = labels, selectedIndex = selectedIndex, onSelect = onSelect, modifier = Modifier.padding(start = 20.dp).weight(1f))
    }
}

/** 垫在 [OptionLine] 下面的白卡，一行或者几行。 */
@Composable
fun OptionCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .background(ToolboxTheme.colors.card, ToolboxTheme.shapes.card)
            .padding(start = 18.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/**
 * 方块下面跟着的细分选项。
 *
 * @property key 是哪一组选项；同一组里换选中项时不变。
 * @property label 写在左边的名称；看选项就明白时为 null，这时不写名称也不垫白卡。
 */
data class SubOptions(val key: Any, val label: String?, val labels: List<String>, val selectedIndex: Int)

/**
 * 细分选项的一张白卡（[OptionLine]）。换了一组时旧的淡出、新的淡入；[options] 为 null（这一类没有细分）时
 * 连同下面的间距 [gap] 一起收起，所以要和下一块放在同一个 Column 里。
 */
@Composable
fun SubOptionCard(options: SubOptions?, gap: Dp, onSelect: (Int) -> Unit) {
    val motion = ToolboxTheme.motion
    val shown = rememberLastNonNull(options)
    AnimatedVisibility(visible = options != null, enter = motion.expandEnter(), exit = motion.collapseExit()) {
        if (shown != null) {
            Column(Modifier.fillMaxWidth()) {
                AnimatedContent(
                    targetState = shown,
                    modifier = if (shown.label == null) {
                        Modifier.fillMaxWidth()
                    } else {
                        Modifier
                            .fillMaxWidth()
                            .clip(ToolboxTheme.shapes.card)
                            .background(ToolboxTheme.colors.card)
                    },
                    transitionSpec = { motion.contentSwap() },
                    contentKey = { it.key },
                    label = "sub-options",
                ) { o ->
                    if (o.label == null) {
                        OptionGroup(labels = o.labels, selectedIndex = o.selectedIndex, onSelect = onSelect)
                    } else {
                        OptionLine(
                            label = o.label,
                            labels = o.labels,
                            selectedIndex = o.selectedIndex,
                            onSelect = onSelect,
                            modifier = Modifier.padding(start = 18.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                        )
                    }
                }
                Spacer(Modifier.height(gap))
            }
        }
    }
}
