package dev.toolbox.ui.components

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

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
        style = ToolboxTheme.typography.tag,
        color = ToolboxTheme.colors.ink,
        modifier = modifier
            .clip(ToolboxTheme.shapes.pill)
            .background(ToolboxTheme.colors.track)
            .padding(horizontal = if (compact) 8.dp else 10.dp, vertical = if (compact) 3.dp else 4.dp),
    )
}

/**
 * 数据源药丸（v2 分类页「背后的数据源」）：白底胶囊，8 dp 分类色圆点 + 名称（13 / 700），可点。
 * 看起来 40 高，可点击区域上下各补 4 dp 到 48；放进 [PillRow] 时行距已经算好了。
 *
 * @param dotColor 所属分类的 `container`。圆点是装饰，读屏只念名称。
 */
@Composable
fun SourcePill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    dotColor: Color? = null,
) {
    PillBase(
        text = text,
        onClick = onClick,
        modifier = modifier,
        containerColor = ToolboxTheme.colors.card,
        textStyle = ToolboxTheme.typography.sectionLabel.copy(color = ToolboxTheme.colors.ink),
        dotColor = dotColor,
    )
}

/**
 * 工具药丸（v2 数据源详情页「用到它的工具」）：工具所属分类色底、深字 13 / 800，可点。尺寸同 [SourcePill]。
 */
@Composable
fun ToolPill(
    text: String,
    containerColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PillBase(
        text = text,
        onClick = onClick,
        modifier = modifier,
        containerColor = containerColor,
        textStyle = ToolboxTheme.typography.pillButton.copy(color = ToolboxTheme.colors.ink),
        dotColor = null,
    )
}

/**
 * 小号胶囊按钮（v2 记录页「全部导出 CSV」）：白底、44 高（可点击区域 48）、左右内边距 16、13 / 800。
 * 不可用时浅灰底、次要文字色。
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
    Box(
        modifier = modifier
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .pressable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = ToolboxTheme.typography.pillButton,
            color = if (enabled) colors.ink else colors.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(vertical = 2.dp)
                .clip(ToolboxTheme.shapes.pill)
                .background(if (enabled) containerColor else colors.track)
                .heightIn(min = 44.dp)
                .padding(horizontal = 16.dp, vertical = 13.dp),
        )
    }
}

@Composable
private fun PillBase(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier,
    containerColor: Color,
    textStyle: TextStyle,
    dotColor: Color?,
) {
    Box(
        // 可点击区域 48：上下各 4 dp 透明边
        modifier = modifier
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .pressable(onClick = onClick),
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
            Text(text, style = textStyle)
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
            Text(label, style = ToolboxTheme.typography.sectionLabel, color = ToolboxTheme.colors.inkSecondary)
        }
        content()
    }
}

@Preview(name = "标签和药丸", widthDp = 360, backgroundColor = 0xFFF2F4F7, showBackground = true)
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
                SourcePill("旋转向量", {}, dotColor = c.motion.container)
            }
            PillRow(label = "用到它的工具") {
                ToolPill("G 值仪表", c.motion.container, {})
                ToolPill("水平仪", c.size.container, {})
                ToolPill("振动频谱", c.motion.container, {})
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallPillButton("全部导出 CSV", {})
                SmallPillButton("全部导出 CSV", {}, enabled = false)
            }
        }
    }
}
