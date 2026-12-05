package dev.toolbox.feature.tacho

import androidx.compose.runtime.Composable
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.PendingToolPage

/** 声学转速表的入口。占位，页面还没做。 */
@Composable
fun TachoRoute(nav: AppNavigator) = PendingToolPage(ToolId.ACOUSTIC_TACHOMETER, nav)
