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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.CategoryColor
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import dev.toolbox.ui.theme.sharedCard

/** 分类色块的几个高度。 */
object CategoryTileDefaults {
    /** 两列色块的标准高度。原稿（HomeD.dc.html）是 100，去掉分段切换和读数标签以后加高，把空出来的高度补上。 */
    val Height = 110.dp

    /** 横跨两列的矮色块（设备本体）的标准高度。 */
    val WideHeight = 74.dp

    /** 两列色块最矮能压到多少：分类名、副标题两行字和图标还放得下。首页按屏幕高度伸缩时用。 */
    val CompactHeight = 82.dp

    /** 矮色块最矮能压到多少：一行分类名加上下内边距。 */
    val CompactWideHeight = 58.dp
}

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
 *
 * @param minHeight 最低多高，默认是标准高度（110，[wide] 时 74）。首页要把色块压矮时传
 *   [CategoryTileDefaults.CompactHeight] / [CategoryTileDefaults.CompactWideHeight]，实际高度由外面的布局给。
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
    minHeight: Dp = if (wide) CategoryTileDefaults.WideHeight else CategoryTileDefaults.Height,
) {
    val typography = ToolboxTheme.typography
    // 内边距上下各 16
    val contentMin = minHeight - 32.dp
    val base = modifier
        .sharedCard(sharedKey, ToolboxTheme.shapes.tile, color.container)
        .pressable(onClick = onClick)
        .clip(ToolboxTheme.shapes.tile)
        .background(color.container)
        .padding(16.dp)
    if (wide) {
        Row(modifier = base.heightIn(min = contentMin), verticalAlignment = Alignment.CenterVertically) {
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
        Row(modifier = base.heightIn(min = contentMin), verticalAlignment = Alignment.Bottom) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = contentMin)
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
                CategoryTile("光学", "8 个工具", c.light, CategoryIcons.Light, {})
                CategoryTile("声学", "10 个工具", c.sound, CategoryIcons.Sound, {})
            }
            ReadingCardRow {
                CategoryTile("射频", "24 个工具", c.wireless, CategoryIcons.Wireless, {})
                CategoryTile("综合", "4 个工具", c.other, CategoryIcons.Other, {})
            }
            CategoryTile("设备本体", "3 个工具", c.device, CategoryIcons.Device, {}, Modifier.fillMaxWidth(), wide = true)
            CategoryBanner("光学", "8 个工具 · 5 个测量，3 个发出", c.light, CategoryIcons.Light)
        }
    }
}
