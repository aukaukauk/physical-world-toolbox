package dev.toolbox.feature.blefinder

import androidx.compose.runtime.Composable
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.PendingToolPage

/** 蓝牙寻物的入口。占位，页面还没做。 */
@Composable
fun BleFinderRoute(nav: AppNavigator, address: String?) = PendingToolPage(ToolId.BLE_FINDER, nav)
