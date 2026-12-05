package dev.toolbox.feature.mains

import androidx.compose.runtime.Composable
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.PendingToolPage

/** 电网频率表的入口。占位，页面还没做。 */
@Composable
fun MainsRoute(nav: AppNavigator) = PendingToolPage(ToolId.MAINS_FREQUENCY, nav)
