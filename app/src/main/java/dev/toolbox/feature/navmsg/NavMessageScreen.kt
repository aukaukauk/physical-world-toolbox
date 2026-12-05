package dev.toolbox.feature.navmsg

import androidx.compose.runtime.Composable
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.PendingToolPage

/** 导航电文的入口。占位，页面还没做。 */
@Composable
fun NavMessageRoute(nav: AppNavigator) = PendingToolPage(ToolId.NAV_MESSAGE, nav)
