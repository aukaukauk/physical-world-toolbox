package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.CategoryColor
import dev.toolbox.ui.theme.ToolboxTheme

/** 普通色块的最低高度：首页方案 A（原型 HomeA.dc.html）是 92，比最初的 100 矮，给底部的记录卡片腾位置。 */
private val TileMinHeight = 92.dp

/**
 * 首页的分类色块：圆角 28，内边距 16，左上分类名、左下副标题，右下角放循环小图形。
 * 普通色块最低 92 dp 高，两列排布；[wide] 为 true 时是最后一行横跨两列的矮色块（设备本体，68 dp），
 * 分类名和副标题横排，小图形垂直居中。大字体下色块随文字长高。
 *
 * @param subtitle 例如「9 个工具 · 测 / 发」，用该分类的次要文字色。
 * @param glyph 对应分类的小图形，例如 `{ PulseDotGlyph() }`。
 */
@Composable
fun CategoryTile(
    title: String,
    subtitle: String,
    color: CategoryColor,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    wide: Boolean = false,
    glyph: @Composable () -> Unit,
) {
    val typography = ToolboxTheme.typography
    val base = modifier
        .pressable(onClick = onClick)
        .clip(ToolboxTheme.shapes.tile)
        .background(color.container)
        .padding(16.dp)
    if (wide) {
        Row(
            modifier = base.heightIn(min = 68.dp - 32.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, style = typography.tileTitle, color = color.content)
                Text(subtitle, style = typography.label, color = color.onContainerSecondary)
            }
            Box(Modifier.padding(start = 8.dp)) { glyph() }
        }
    } else {
        Row(
            modifier = base.heightIn(min = TileMinHeight - 32.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = TileMinHeight - 32.dp)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(title, style = typography.tileTitle, color = color.content)
                Text(subtitle, style = typography.label, color = color.onContainerSecondary)
            }
            Box(Modifier.padding(start = 8.dp)) { glyph() }
        }
    }
}

@Preview(name = "分类色块", widthDp = 390, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Composable
private fun CategoryTilePreview() {
    ToolboxTheme(reducedMotion = true) {
        val c = ToolboxTheme.categories
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CategoryTile("光与色", "9 个工具 · 测 / 发", c.light, {}, Modifier.weight(1f)) { PulseDotGlyph() }
                CategoryTile("声音", "10 个工具 · 测 / 发", c.sound, {}, Modifier.weight(1f)) { EqualizerBarsGlyph() }
            }
            CategoryTile("设备本体", "3 个工具 · 电池、USB、全部传感器", c.device, {}, Modifier.fillMaxWidth(), wide = true) {
                SpinningSquareGlyph()
            }
        }
    }
}
