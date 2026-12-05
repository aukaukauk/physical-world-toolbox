package dev.toolbox.feature.qrtransfer

import androidx.compose.runtime.Composable
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.PendingToolPage

/** 屏幕传文件的入口。占位，页面还没做。 */
@Composable
fun QrTransferRoute(nav: AppNavigator) = PendingToolPage(ToolId.QR_TRANSFER, nav)
