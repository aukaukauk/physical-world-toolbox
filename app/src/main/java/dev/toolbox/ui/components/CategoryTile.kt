package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import dev.toolbox.ui.theme.headingLineBreak
import dev.toolbox.ui.theme.sharedCard

/** 首页色块的最低高度。原稿（HomeD.dc.html）是 100，去掉分段切换和读数标签以后加高，把空出来的高度补上。 */
private val TileMinHeightV2 = 110.dp

/** 横跨两列的矮色块（设备本体）最低多高。 */
private val WideTileMinHeight = 74.dp

/**
 * v2 首页的分类色块（HomeD.dc.html）：圆角 28，内边距 16，左上分类名、左下副标题（「9 个工具」），
 * 右下角静态线条图标 [icon]（36 dp），最低 110 高，两列排布。[wide] 为 true 时是最后一行横跨两列的矮色块
 * （设备本体，74 dp），分类名和副标题横排，图标 28 dp、垂直居中。大字体下色块随文字长高，
 * 分类名换行时各行长度平均（「无线 / 信号」，不会剩一个字）。图标是装饰，读屏念分类名和副标题。
 *
 * ```
 * CategoryTile(stringResource(category.title), "9 个工具", category.color, category.icon, onClick = …)
 * ```
 *
 * [sharedKey] 是点开的页面的路由（`Routes.category(c)`）：分类页从这块色块展开、关闭时收回来（[sharedCard]）。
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
    sharedKey: String? = null,
) {
    val typography = ToolboxTheme.typography
    val base = modifier
        .sharedCard(sharedKey, ToolboxTheme.shapes.tile)
        .pressable(onClick = onClick)
        .clip(ToolboxTheme.shapes.tile)
        .background(color.container)
        .padding(16.dp)
    if (wide) {
        Row(modifier = base.heightIn(min = WideTileMinHeight - 32.dp), verticalAlignment = Alignment.CenterVertically) {
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, style = typography.tileTitle.headingLineBreak(), color = color.content)
                Text(subtitle, style = typography.label.headingLineBreak(), color = color.onContainerSecondary)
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
                Text(title, style = typography.tileTitle.headingLineBreak(), color = color.content)
                Text(subtitle, style = typography.label.headingLineBreak(), color = color.onContainerSecondary)
            }
            Icon(icon, null, tint = color.content, modifier = Modifier.padding(start = 8.dp).size(36.dp))
        }
    }
}

/**
 * 分类页头部（v2 Cat*.dc.html）：分类色块、圆角 36、内边距 22 / 20，左边分类名（34 / 800）和
 * 「9 个工具 · 6 个测量，3 个发出」（13 / 600，次要文字色），右下角 52 dp 的分类图标。
 * 大字体下分类名和统计换行时各行长度平均（[headingLineBreak]）。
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
            Text(
                title,
                style = typography.displayTitle.headingLineBreak(),
                color = color.content,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                subtitle,
                style = typography.sectionLabel.copy(fontWeight = typography.label.fontWeight).headingLineBreak(),
                color = color.onContainerSecondary,
            )
        }
        Icon(icon, null, tint = color.content, modifier = Modifier.padding(start = 8.dp).size(52.dp))
    }
}

@Preview(name = "分类色块 v2", widthDp = 390, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "分类色块 v2 · 窄屏大字", widthDp = 360, fontScale = 1.5f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun CategoryTileV2Preview() {
    ToolboxTheme(reducedMotion = true) {
        val c = ToolboxTheme.categories
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ReadingCardRow {
                CategoryTile("光与色", "8 个工具", c.light, CategoryIcons.Light, {})
                CategoryTile("声音", "10 个工具", c.sound, CategoryIcons.Sound, {})
            }
            ReadingCardRow {
                CategoryTile("无线信号", "24 个工具", c.wireless, CategoryIcons.Wireless, {})
                CategoryTile("其他工具", "5 个工具", c.other, CategoryIcons.Other, {})
            }
            CategoryTile("设备本体", "3 个工具", c.device, CategoryIcons.Device, {}, Modifier.fillMaxWidth(), wide = true)
            CategoryBanner("光与色", "8 个工具 · 5 个测量，3 个发出", c.light, CategoryIcons.Light)
        }
    }
}
