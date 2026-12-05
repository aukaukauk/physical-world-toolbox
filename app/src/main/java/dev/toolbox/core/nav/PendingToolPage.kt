package dev.toolbox.core.nav

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.toolbox.R
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.ui.components.ToolScaffold

/**
 * 还没做的工具的占位页：只有标题和返回。目录里这些工具是 `implemented = false`，正常点不进来，
 * 它的用处是让导航图现在就能把入口接好。一个工具做完时，把它包里的入口文件整个换掉；全部做完后删掉这个文件。
 */
@Composable
fun PendingToolPage(tool: ToolId, nav: AppNavigator) {
    ToolScaffold(
        title = stringResource(ToolCatalog[tool].name),
        onBack = nav::back,
        backContentDescription = stringResource(R.string.action_back),
    ) {}
}
