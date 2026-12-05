package dev.toolbox.feature.pdr

import androidx.compose.runtime.Composable
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.PendingToolPage

/** 室内步行轨迹的入口。占位，页面还没做。 */
@Composable
fun PdrRoute(nav: AppNavigator) = PendingToolPage(ToolId.INDOOR_TRACK, nav)
