package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak

/**
 * 空状态（记录页还没有记录；也可以给别的空列表用）：白卡片、圆角 28，居中一个 track 色圆底的图标、
 * 标题（16 / 800）和一段说明（13 / 400 次要文字）。v2 稿里没有画空状态，这是按同一套语言补的。
 *
 * @param action 可选的一个按钮（例如「去工具页」），用 [SmallPillButton]，浅灰底。
 */
@Composable
fun EmptyState(
    title: String,
    message: String?,
    modifier: Modifier = Modifier,
    icon: ImageVector = ToolboxIcons.NavRecords,
    action: String? = null,
    onAction: () -> Unit = {},
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.card, ToolboxTheme.shapes.tile)
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(56.dp)
                .background(colors.track, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = colors.ink, modifier = Modifier.size(26.dp))
        }
        Text(
            title,
            style = typography.cardTitle.headingLineBreak(),
            color = colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        if (message != null) Text(message, style = typography.note, color = colors.inkSecondary, textAlign = TextAlign.Center)
        if (action != null) SmallPillButton(action, onAction, containerColor = colors.track)
    }
}

@Preview(name = "空状态", widthDp = 390, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "空状态 · 窄屏大字", widthDp = 360, fontScale = 1.5f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun EmptyStatePreview() {
    ToolboxTheme(reducedMotion = true) {
        Box(Modifier.padding(20.dp)) {
            EmptyState("还没有记录", "在工具页点「录制」，记录会出现在这里，可以导出成 CSV。")
        }
    }
}
