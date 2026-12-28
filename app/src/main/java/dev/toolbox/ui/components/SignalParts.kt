package dev.toolbox.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/*
 * 几个射频页面共用的部分：大数字加一张图的主读数区、信号列表的一行。
 */

/**
 * 主读数区：大数字靠左，下面是一张图 [graphic]，贴着左右和底边（要留的边由图自己留）。
 *
 * @param value 已格式化好的读数；为 null 时先空着，等久了写「—」。由写数字的控件自己读，见 [LiveReading]。
 * @param description 读屏念的整句，图不单独念。读屏要用时才读。
 * @param sentence 不为 null 时不写读数，写这一句原因（「飞行模式」），占一样高。
 */
@Composable
fun GraphicPanel(
    containerColor: Color,
    value: () -> String?,
    unit: String,
    description: () -> String,
    sentence: String? = null,
    graphic: @Composable () -> Unit,
) {
    val padding = ToolboxDimens.PanelPadding
    InstrumentPanel(
        containerColor = containerColor,
        modifier = Modifier.clearAndSetSemantics { contentDescription = description() },
        contentPadding = PaddingValues(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FadingReading(
            value = value,
            unit = unit,
            style = ToolboxTheme.typography.readingHero,
            unitStyle = ToolboxTheme.typography.unitLarge,
            modifier = Modifier.padding(start = padding, top = padding, end = padding),
            sentence = sentence,
            sentenceScale = PANEL_SENTENCE_SCALE,
        )
        graphic()
    }
}

/** 同上，[value]、[description] 是固定的，或者一秒最多变几次。 */
@Composable
fun GraphicPanel(
    containerColor: Color,
    value: String?,
    unit: String,
    description: String,
    sentence: String? = null,
    graphic: @Composable () -> Unit,
) = GraphicPanel(containerColor, { value }, unit, { description }, sentence, graphic)

/** 主读数区里的一句原因：最长的「没有 SIM 卡」也放得下一行。 */
private const val PANEL_SENTENCE_SCALE = 0.36f

/** 装 [SignalRow] 的白卡片。 */
@Composable
fun SignalList(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.whiteTile().padding(vertical = 8.dp), content = content)
}

/**
 * 信号列表的一行：左边竖着的强度条，中间名称和一行说明，右边是信号的数字。
 *
 * @param level 强度条的高度，0–1；没有信号为 null，只画底槽。
 * @param side 数字左边的小字（信道号）；没有为 null。
 * @param description 读屏念的整句。
 * @param captionLines 说明最多几行。
 * @param onClick 不为 null 时整行可以点，[onClickLabel] 是读屏念的动作。
 */
@Composable
fun SignalRow(
    level: Float?,
    title: String,
    caption: String?,
    value: String,
    description: String,
    modifier: Modifier = Modifier,
    side: String? = null,
    captionLines: Int = 1,
    onClickLabel: String? = null,
    onClick: (() -> Unit)? = null,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        modifier = modifier
            .then(if (onClick != null) Modifier.pressable(onClickLabel = onClickLabel, onClick = onClick) else Modifier)
            .semantics { contentDescription = description }
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SignalLevel(level)
        Column(Modifier.weight(1f).clearAndSetSemantics { }, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = typography.cardTitle, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (caption != null) {
                Text(caption, style = typography.label, color = colors.inkSecondary, maxLines = captionLines, overflow = TextOverflow.Ellipsis)
            }
        }
        if (side != null) {
            NumericText(side, style = typography.numericLabel, color = colors.inkSecondary, autoShrink = false, modifier = Modifier.clearAndSetSemantics { })
        }
        NumericText(value, style = typography.readingStat, color = colors.ink, autoShrink = false, modifier = Modifier.clearAndSetSemantics { })
    }
}

/** 竖着的强度条。最弱也画成一个圆点；新的高度用很短的过渡接上，只重画。 */
@Composable
private fun SignalLevel(level: Float?) {
    val colors = ToolboxTheme.colors
    val shown = animateFloatAsState(level ?: 0f, ToolboxTheme.motion.readingSettle(), label = "signal-level")
    val presence = rememberPresence(level != null)
    LiveCanvas(Modifier.size(12.dp, 36.dp)) {
        val radius = CornerRadius(size.width / 2)
        val h = size.width + (size.height - size.width) * shown.value.coerceIn(0f, 1f)
        drawRoundRect(colors.track, cornerRadius = radius)
        drawRoundRect(colors.ink, Offset(0f, size.height - h), Size(size.width, h), radius, alpha = presence.value)
    }
}

@Preview(name = "信号列表", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun SignalListPreview() {
    ToolboxTheme(reducedMotion = true) {
        SignalList(Modifier.padding(20.dp)) {
            SignalRow(0.8f, "AirPods Pro", "左 90% · 右 90%", "−52", "")
            SignalRow(0.4f, "Home-5G", null, "−71", "", side = "149")
            SignalRow(0f, "一个名字很长很长很长很长的蓝牙键盘", "…3A:9F", "−98", "")
        }
    }
}
