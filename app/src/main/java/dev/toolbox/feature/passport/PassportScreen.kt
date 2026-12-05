package dev.toolbox.feature.passport

import androidx.compose.runtime.Composable
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.PendingToolPage

/** 电子护照的入口。占位，页面还没做。 */
@Composable
fun PassportRoute(nav: AppNavigator) = PendingToolPage(ToolId.PASSPORT, nav)
