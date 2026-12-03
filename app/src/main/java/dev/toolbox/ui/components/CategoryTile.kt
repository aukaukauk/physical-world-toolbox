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
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
 * v0.0.1 首页用的版本（右下角是循环小图形）。v2 首页改用下面带 `icon: ImageVector` 的重载；
 * 旧首页换完以后，这个重载和 `CategoryGlyphs.kt` 可以一起删。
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

/** v2 首页色块的最低高度（HomeD.dc.html）：100。 */
private val TileMinHeightV2 = 100.dp

/**
 * v2 首页的分类色块（HomeD.dc.html）：和上面那个一样的版式，右下角换成静态线条图标 [icon]（36 dp；
 * [wide] 的设备本体矮色块是 28 dp、垂直居中），最低 100 高；副标题变短，只写「9 个工具」。
 * 图标是装饰，读屏念分类名和副标题。
 *
 * ```
 * CategoryTile(stringResource(category.title), "9 个工具", category.color, category.icon, onClick = …)
 * ```
 */
@Composable
fun CategoryTile(
    title: String,
    subtitle: String,
    color: CategoryColor,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    wide: Boolean = false,
) {
    val typography = ToolboxTheme.typography
    val base = modifier
        .pressable(onClick = onClick)
        .clip(ToolboxTheme.shapes.tile)
        .background(color.container)
        .padding(16.dp)
    if (wide) {
        Row(modifier = base.heightIn(min = 68.dp - 32.dp), verticalAlignment = Alignment.CenterVertically) {
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, style = typography.tileTitle, color = color.content)
                Text(subtitle, style = typography.label, color = color.onContainerSecondary)
            }
            Icon(icon, null, tint = color.content, modifier = Modifier.padding(start = 8.dp).size(28.dp))
        }
    } else {
        Row(modifier = base.heightIn(min = TileMinHeightV2 - 32.dp), verticalAlignment = Alignment.Bottom) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = TileMinHeightV2 - 32.dp)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(title, style = typography.tileTitle, color = color.content)
                Text(subtitle, style = typography.label, color = color.onContainerSecondary)
            }
            Icon(icon, null, tint = color.content, modifier = Modifier.padding(start = 8.dp).size(36.dp))
        }
    }
}

/**
 * 分类页头部（v2 Cat*.dc.html）：分类色块、圆角 36、内边距 22 / 20，左边分类名（34 / 800）和
 * 「9 个工具 · 6 个测量，3 个发出」（13 / 600，次要文字色），右下角 52 dp 的分类图标。
 * v0.0.1 的分类页头部右边是声音的跳动竖条（[EqualizerBarsGlyph] 大号），v2 稿统一换成静态图标。
 */
@Composable
fun CategoryBanner(
    title: String,
    subtitle: String,
    color: CategoryColor,
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    val typography = ToolboxTheme.typography
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.panel)
            .background(color.container)
            .padding(horizontal = 22.dp, vertical = 20.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = typography.displayTitle, color = color.content, modifier = Modifier.semantics { heading() })
            Text(subtitle, style = typography.sectionLabel.copy(fontWeight = typography.label.fontWeight), color = color.onContainerSecondary)
        }
        Icon(icon, null, tint = color.content, modifier = Modifier.padding(start = 8.dp).size(52.dp))
    }
}

@Preview(name = "分类色块 v2", widthDp = 390, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Composable
private fun CategoryTileV2Preview() {
    ToolboxTheme(reducedMotion = true) {
        val c = ToolboxTheme.categories
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ReadingCardRow {
                CategoryTile("光与色", "9 个工具", c.light, CategoryIcons.Light, {})
                CategoryTile("声音", "10 个工具", c.sound, CategoryIcons.Sound, {})
            }
            ReadingCardRow {
                CategoryTile("位置与导航", "7 个工具", c.position, CategoryIcons.Position, {})
                CategoryTile("无线信号", "6 个工具", c.wireless, CategoryIcons.Wireless, {})
            }
            CategoryTile("设备本体", "3 个工具", c.device, CategoryIcons.Device, {}, Modifier.fillMaxWidth(), wide = true)
            CategoryBanner("光与色", "9 个工具 · 6 个测量，3 个发出", c.light, CategoryIcons.Light)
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
