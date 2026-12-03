package dev.toolbox.feature.colorpick

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import dev.toolbox.R
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 页面入口。签名固定，导航图直接调用；做这个工具的人替换函数体和本文件的其余内容。
 * 现在只是占位：标题和一句「开发中」。
 */
@Composable
fun ColorPickRoute(nav: AppNavigator) {
    ToolScaffold(
        title = stringResource(R.string.tool_color_picker),
        onBack = nav::back,
        backContentDescription = stringResource(R.string.action_back),
    ) {
        Text(
            text = stringResource(R.string.colorpick_placeholder),
            style = ToolboxTheme.typography.bodyStrong,
            color = ToolboxTheme.colors.ink,
        )
    }
}

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun ColorPickPreview() {
    ToolboxTheme(reducedMotion = true) { ColorPickRoute(AppNavigator.Noop) }
}
