package dev.toolbox.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 分类色的主读数区（照度计、声级计、数据源详情页），圆角 36，内边距 22，内容竖排，间距 10。
 * 底色变化（例如进入警示状态）用状态反馈动效过渡。
 *
 * 色块上的文字：主文字用 ink，次要文字用该分类的 [dev.toolbox.ui.theme.CategoryColor.onContainerSecondary]。
 */
@Composable
fun InstrumentPanel(
    containerColor: Color,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(ToolboxDimens.PanelPadding),
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(10.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val bg by animateColorAsState(containerColor, ToolboxTheme.motion.stateChange(), label = "panel-bg")
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.panel)
            .background(bg)
            .padding(contentPadding),
        verticalArrangement = verticalArrangement,
        content = content,
    )
}

/**
 * 正方形的仪表区（水平仪、指南针、天空图），圆角 44，宽度撑满，内容居中叠放，超出部分裁掉。
 * 仪表图形自己用 Canvas 画；位置和角度在绘制阶段读取，避免整屏重组。
 * 底色变化（水平仪调平后反色）用状态反馈动效过渡。
 */
@Composable
fun InstrumentStage(
    containerColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val bg by animateColorAsState(containerColor, ToolboxTheme.motion.stateChange(), label = "stage-bg")
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(ToolboxTheme.shapes.stage)
            .background(bg),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/**
 * 主读数：大号数字加单位，两者按基线对齐，间距 8。
 * 数字放不下时自动缩小，单位保持原大小。读数缩小时仍占原字号的高度（缩小的数字贴底），
 * 主读数区不随位数变矮，读数在「99.9」「100.0」之间来回时下面的内容不上下跳。
 *
 * 角度的度、分、秒（「°」「′」「″」，见 [ReadingUnits.attachesToNumber]）不是这样的单位：它们紧贴数字，
 * 和数字同一个字号写在一起（「12.3°」，和表盘上的「247°」一样），不留间距。「°C」「m/s²」「lux」照常带间距。
 *
 * 还没有读数（[value] 是「—」）时先空着，位置照占；来了读数连单位一起淡入，等久了还没有才写「—」（[rememberReadingSwap]）。
 * 有读数以后数字怎么跳都直接换。
 *
 * @param value 已格式化好的读数，例如「318」「46.2」。
 * @param unit 单位，例如「lux」「dB」；为 null 时只显示数字。
 * @param style 数字的样式，默认 104 sp；指南针表盘用 [dev.toolbox.ui.theme.ToolboxTypography.readingDial]。
 * @param keepHeight 为 false 时读数缩小，这一行跟着变矮（[NumericText] 的 `keepLineHeight`）。
 */
@Composable
fun HeroReading(
    value: String,
    unit: String?,
    modifier: Modifier = Modifier,
    style: TextStyle = ToolboxTheme.typography.readingHero,
    color: Color = Color.Unspecified,
    unitStyle: TextStyle = ToolboxTheme.typography.unitLarge,
    keepHeight: Boolean = true,
) {
    val absent = isMissingReading(value)
    val swap = rememberReadingSwap(absent, value to unit.takeUnless { absent }, "" to null)
    val (shown, shownUnit) = swap.shown
    PlainHeroReading(shown, shownUnit, modifier.graphicsLayer { alpha = swap.alpha() }, style, color, unitStyle, keepHeight)
}

/**
 * 主读数，或者没有读数的原因：[reason] 不为 null 时写在数字的位置上，不另占一行，读数区高度不变。
 * 原因是一句话时用小一号的 [reasonStyle]，免得折行。参数同 [HeroReading]。
 */
@Composable
fun HeroReadingOrReason(
    value: String,
    unit: String?,
    reason: String?,
    modifier: Modifier = Modifier,
    style: TextStyle = ToolboxTheme.typography.readingHero,
    reasonStyle: TextStyle = ToolboxTheme.typography.bodyStrong,
) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        HeroReading(
            value = value,
            unit = unit,
            style = style,
            modifier = Modifier.graphicsLayer { alpha = if (reason == null) 1f else 0f },
        )
        FadingText(text = reason, style = reasonStyle)
    }
}

/** 只排版、不管过渡的 [HeroReading]，给自己处理「没有读数」的 [FadingReading] 用。 */
@Composable
internal fun PlainHeroReading(
    value: String,
    unit: String?,
    modifier: Modifier,
    style: TextStyle,
    color: Color,
    unitStyle: TextStyle,
    keepHeight: Boolean = true,
) {
    val resolved = color.takeOrElse { ToolboxTheme.colors.ink }
    val attached = unit != null && ReadingUnits.attachesToNumber(unit)
    Row(modifier = modifier) {
        NumericText(
            text = if (attached) value + unit else value,
            style = style,
            color = resolved,
            modifier = Modifier
                .weight(1f, fill = false)
                .alignByBaseline(),
            keepLineHeight = keepHeight,
        )
        if (unit != null && !attached) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = unit,
                style = unitStyle,
                color = resolved,
                maxLines = 1,
                modifier = Modifier.alignByBaseline(),
            )
        }
    }
}

/** 读数后面的单位怎么排。纯函数，单元测试覆盖。 */
internal object ReadingUnits {
    private val ATTACHED = setOf("°", "′", "″")

    /** 紧贴数字、中间不留空的单位：角度的度、分、秒。温度「°C」不在内，数字和它之间照常留空。 */
    fun attachesToNumber(unit: String): Boolean = unit.trim() in ATTACHED
}

@Preview(name = "主读数区", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun InstrumentPanelPreview() {
    ToolboxTheme(reducedMotion = true) {
        val sound = ToolboxTheme.categories.sound
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            InstrumentPanel(sound.container) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    StatusChip("未校准 · 相对值")
                    Text("≈ 安静的办公室", style = ToolboxTheme.typography.sectionLabel, color = sound.onContainerSecondary)
                }
                HeroReading("46.2", "dB")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                HeroReading("12.3", "°", style = ToolboxTheme.typography.readingLarge, unitStyle = ToolboxTheme.typography.unitMedium)
                HeroReading("9.81", "m/s²", style = ToolboxTheme.typography.readingLarge, unitStyle = ToolboxTheme.typography.unitMedium)
            }
            InstrumentStage(ToolboxTheme.categories.position.container, Modifier.width(200.dp)) {
                HeroReading("247°", null, style = ToolboxTheme.typography.readingDial)
            }
        }
    }
}

// 下面那张的读数放不下、自动缩小，两张主读数区仍一样高，缩小的数字贴底
@Preview(name = "主读数 · 缩小时不变矮", widthDp = 390, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun HeroReadingShrinkPreview() {
    ToolboxTheme(reducedMotion = true) {
        val sound = ToolboxTheme.categories.sound
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            InstrumentPanel(sound.container) { HeroReading("46.2", "dB") }
            InstrumentPanel(sound.container) { HeroReading("104.6", "dB") }
        }
    }
}
