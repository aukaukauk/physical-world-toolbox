package dev.toolbox.feature.hid

import androidx.compose.runtime.Composable
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.PendingToolPage

/** 蓝牙键鼠的入口。占位，页面还没做。 */
@Composable
fun HidRoute(nav: AppNavigator) = PendingToolPage(ToolId.BLUETOOTH_HID, nav)
