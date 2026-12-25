package dev.toolbox.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak

/**
 * 浅灰小标签（原型 `.h`）：11 / 700、track 底、全圆角，只显示不可点。
 *
 * - 默认（内边距 10 / 4）：分类页分组标题旁边，「需要麦克风权限」「不需要权限」「原始读数」。
 *   [SectionTitle] 的 tag 参数就是它。
 * - [compact]（内边距 8 / 3）：工具卡第二行里的硬件要求，「需 ARCore」「机型少」。
 *
 * 文字太长时换行，不截断。和 `StatusChip(tone = ChipTone.Track)` 是同一个样子，新代码用这个。
 */
@Composable
fun Tag(text: String, modifier: Modifier = Modifier, compact: Boolean = false) {
    Text(
        text = text,
        style = ToolboxTheme.typography.tag.headingLineBreak(),
        color = ToolboxTheme.colors.ink,
        modifier = modifier
            .clip(ToolboxTheme.shapes.pill)
            .background(ToolboxTheme.colors.track)
            .padding(horizontal = if (compact) 8.dp else 10.dp, vertical = if (compact) 3.dp else 4.dp),
    )
}

/**
 * 白底小标签上写状态（「待做」「本机不支持」）：11 / 700 深字、白底全圆角、内边距 8 / 3。
 * 放在浅灰（track）底的不可点卡片、药丸、列表行里，和 [ToolTile] 的待做标签同一个样子。
 */
@Composable
internal fun StatusTag(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = ToolboxTheme.typography.tag.headingLineBreak(),
        color = ToolboxTheme.colors.ink,
        modifier = modifier
            .clip(ToolboxTheme.shapes.pill)
            .background(ToolboxTheme.colors.card)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/**
 * 数据源药丸（v2 分类页「背后的数据源」）：白底胶囊，8 dp 分类色圆点 + 名称（13 / 700），可点。
 * 看起来 40 高，可点击区域上下各补 4 dp 到 48；放进 [PillRow] 时行距已经算好了。
 *
 * 不可点（[enabled] = false，本机没有、这一轮不接的数据源）：浅灰（track）底、次要文字色、灰圆点，没有点击和按下反馈。
 * 稿里没画，按工具卡「待做」的语言补的。
 *
 * @param dotColor 所属分类的 `container`。圆点是装饰，读屏只念名称。不可点时圆点一律画成灰的。
 * @param disabledReason 不可点时读屏在名称后面念的原因（「待做」「本机没有」），从 strings.xml 取。
 */
@Composable
fun SourcePill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    dotColor: Color? = null,
    enabled: Boolean = true,
    disabledReason: String? = null,
) {
    val colors = ToolboxTheme.colors
    PillBase(
        text = text,
        onClick = onClick.takeIf { enabled },
        modifier = modifier,
        containerColor = if (enabled) colors.card else colors.track,
        textStyle = ToolboxTheme.typography.sectionLabel.copy(color = if (enabled) colors.ink else colors.inkSecondary),
        dotColor = if (enabled) dotColor else dotColor?.let { colors.barInactive },
        stateDescription = disabledReason.takeIf { !enabled },
    )
}

/**
 * 工具药丸（v2 数据源详情页「用到它的工具」）：工具所属分类色底、深字 13 / 800，可点。尺寸同 [SourcePill]。
 *
 * [statusLabel] 不为 null 时是「待做 / 本机不支持」的样子：浅灰（track）底、工具名后面跟一个白底小标签写明状态，
 * 不可点、没有按下反馈，[containerColor] 不用（和分类页工具卡的待做样式一致，不用半透明）。
 *
 * @param statusLabel 状态标签上的字（「待做」「本机不支持」），从 strings.xml 取；null 是普通可点的药丸。
 */
@Composable
fun ToolPill(
    text: String,
    containerColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    statusLabel: String? = null,
) {
    PillBase(
        text = text,
        onClick = onClick.takeIf { statusLabel == null },
        modifier = modifier,
        containerColor = if (statusLabel == null) containerColor else ToolboxTheme.colors.track,
        textStyle = ToolboxTheme.typography.pillButton.copy(color = ToolboxTheme.colors.ink),
        dotColor = null,
        trailing = statusLabel?.let { { StatusTag(it) } },
    )
}

/**
 * 小号胶囊按钮（v2 记录页「全部导出 CSV」）：白底、44 高（可点击区域 48）、左右内边距 16、13 / 800。
 * 不可用时浅灰底、次要文字色，之间颜色过渡。
 * 换文字（「复制」↔「已复制」）时旧的淡出、新的淡入，宽度平滑过渡；读屏只念现在的文字。
 */
@Composable
fun SmallPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = ToolboxTheme.colors.card,
) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    // 底色在绘制阶段读
    val container = animateColorAsState(if (enabled) containerColor else colors.track, motion.controlColor(), label = "small-pill-bg")
    val content by animateColorAsState(if (enabled) colors.ink else colors.inkSecondary, motion.controlColor(), label = "small-pill-fg")
    // 只有数字变了（计数、进度）直接换，不过渡
    val label = rememberValueSwap(text.filterNot(Char::isDigit), text)
    val spoken = AnnotatedString(text)
    Box(
        modifier = modifier
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .pressable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label.shown,
            style = ToolboxTheme.typography.pillButton,
            color = content,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(vertical = 2.dp)
                .clip(ToolboxTheme.shapes.pill)
                .drawBehind { drawRect(container.value) }
                .animateContentSize(motion.layoutChange(IntSize.VisibilityThreshold))
                .heightIn(min = 44.dp)
                .padding(horizontal = 16.dp, vertical = 13.dp)
                .graphicsLayer { alpha = label.alpha() }
                .clearAndSetSemantics { this.text = spoken },
        )
    }
}

/**
 * @param onClick null 时不可点：没有点击和按下反馈，读屏把整颗药丸（含 [trailing]）合成一项念，
 *   后面跟 [stateDescription]。
 */
@Composable
private fun PillBase(
    text: String,
    onClick: (() -> Unit)?,
    modifier: Modifier,
    containerColor: Color,
    textStyle: TextStyle,
    dotColor: Color?,
    stateDescription: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val interaction = if (onClick != null) {
        Modifier.pressable(onClick = onClick)
    } else {
        Modifier.semantics(mergeDescendants = true) {
            if (stateDescription != null) this.stateDescription = stateDescription
        }
    }
    Box(
        // 可点击区域 48：上下各 4 dp 透明边
        modifier = modifier
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .then(interaction),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .padding(vertical = 4.dp)
                .clip(ToolboxTheme.shapes.pill)
                .background(containerColor)
                .heightIn(min = 40.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (dotColor != null) Box(Modifier.size(8.dp).clip(CircleShape).background(dotColor))
            Text(text, style = textStyle.headingLineBreak())
            trailing?.invoke()
        }
    }
}

/**
 * 一组药丸，自动换行。横向间距 8；纵向不加间距，因为每个药丸自己带了 4 dp 的透明触控边，
 * 看起来的行距正好是 8（和原型 `gap: 8px` 一致）。
 *
 * @param label 前面的说明文字（「用到它的工具」），13 / 700 次要文字色，和药丸垂直居中。
 */
@Composable
fun PillRow(
    modifier: Modifier = Modifier,
    label: String? = null,
    content: @Composable () -> Unit,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.TileGap),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (label != null) {
            Text(label, style = ToolboxTheme.typography.sectionLabel.headingLineBreak(), color = ToolboxTheme.colors.inkSecondary)
        }
        content()
    }
}

@Preview(name = "标签和药丸", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun PillsPreview() {
    ToolboxTheme(reducedMotion = true) {
        val c = ToolboxTheme.categories
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionTitle("测量", tag = "需要麦克风权限")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tag("原始读数")
                Tag("需 ARCore", compact = true)
            }
            PillRow {
                SourcePill("加速度计", {}, dotColor = c.motion.container)
                SourcePill("线性加速度", {}, dotColor = c.motion.container)
                SourcePill("陀螺仪", {}, dotColor = c.motion.container)
                SourcePill("气压计", {}, dotColor = c.position.container, enabled = false, disabledReason = "本机没有")
                SourcePill("GNSS 原始观测量", {}, dotColor = c.position.container, enabled = false, disabledReason = "待做")
            }
            PillRow(label = "用到它的工具") {
                ToolPill("G 值仪表", c.motion.container, {}, statusLabel = "待做")
                ToolPill("水平仪", c.motion.container, {})
                ToolPill("AR 测量", c.other.container, {}, statusLabel = "本机不支持")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallPillButton("全部导出 CSV", {})
                SmallPillButton("全部导出 CSV", {}, enabled = false)
            }
        }
    }
}
