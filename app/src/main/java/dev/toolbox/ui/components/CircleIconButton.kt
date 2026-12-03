package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 圆形图标按钮，默认白底深色图标，直径 48 dp。
 * [size] 小于 48 dp 时（例如说明卡的 44 dp 关闭按钮）只是看起来小，可点击区域仍然补到 48 dp。
 *
 * @param contentDescription 读屏念出来的文字，必须给，从 strings.xml 取。
 */
@Composable
fun CircleIconButton(
    icon: ImageVector,
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    containerColor: Color = ToolboxTheme.colors.card,
    contentColor: Color = ToolboxTheme.colors.ink,
    enabled: Boolean = true,
    size: Dp = ToolboxDimens.MinTouchTarget,
    iconSize: Dp = 22.dp,
) {
    Box(
        modifier = modifier
            .sizeIn(minWidth = ToolboxDimens.MinTouchTarget, minHeight = ToolboxDimens.MinTouchTarget)
            .semantics { this.contentDescription = contentDescription }
            .pressable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(containerColor),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) contentColor else ToolboxTheme.colors.inkSecondary,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

/** 顶栏左边的返回按钮。 */
@Composable
fun BackButton(onClick: () -> Unit, contentDescription: String, modifier: Modifier = Modifier) {
    CircleIconButton(ToolboxIcons.Back, onClick, contentDescription, modifier)
}

/** 顶栏右边的说明卡按钮「i」。 */
@Composable
fun InfoButton(onClick: () -> Unit, contentDescription: String, modifier: Modifier = Modifier) {
    CircleIconButton(ToolboxIcons.Info, onClick, contentDescription, modifier)
}

/** 首页右上角的搜索按钮。 */
@Composable
fun SearchButton(onClick: () -> Unit, contentDescription: String, modifier: Modifier = Modifier) {
    CircleIconButton(ToolboxIcons.Search, onClick, contentDescription, modifier)
}

@Preview(name = "圆形图标按钮", backgroundColor = 0xFFF2F4F7, showBackground = true)
@Composable
private fun CircleIconButtonPreview() {
    ToolboxTheme(reducedMotion = true) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BackButton(onClick = {}, contentDescription = "返回")
            InfoButton(onClick = {}, contentDescription = "查看说明卡")
            SearchButton(onClick = {}, contentDescription = "搜索工具")
            CircleIconButton(
                icon = ToolboxIcons.Close,
                onClick = {},
                contentDescription = "关闭",
                containerColor = ToolboxTheme.categories.sound.container,
                size = 44.dp,
            )
        }
    }
}
