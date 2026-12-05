package dev.toolbox.feature.inputtest

import androidx.compose.runtime.Composable
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.PendingToolPage

/** 手柄与键盘的入口。占位，页面还没做。 */
@Composable
fun InputTestRoute(nav: AppNavigator) = PendingToolPage(ToolId.INPUT_TEST, nav)
