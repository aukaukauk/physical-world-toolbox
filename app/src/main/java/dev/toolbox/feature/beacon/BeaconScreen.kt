package dev.toolbox.feature.beacon

import androidx.compose.runtime.Composable
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.PendingToolPage

/** 信标发射的入口。占位，页面还没做。 */
@Composable
fun BeaconRoute(nav: AppNavigator) = PendingToolPage(ToolId.BLE_BEACON, nav)
