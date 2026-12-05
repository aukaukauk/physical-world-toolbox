package dev.toolbox.feature.barcode

import androidx.compose.runtime.Composable
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.PendingToolPage

/** 条码生成的入口。占位，页面还没做。 */
@Composable
fun BarcodeRoute(nav: AppNavigator) = PendingToolPage(ToolId.BARCODE, nav)
