package dev.toolbox.feature.elevator

import androidx.compose.runtime.Composable
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.PendingToolPage

/** 电梯测速的入口。占位，页面还没做。 */
@Composable
fun ElevatorRoute(nav: AppNavigator) = PendingToolPage(ToolId.ELEVATOR, nav)
