package dev.toolbox.feature.tagemu

import androidx.compose.runtime.Composable
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.PendingToolPage

/** 标签模拟的入口。占位，页面还没做。 */
@Composable
fun TagEmuRoute(nav: AppNavigator) = PendingToolPage(ToolId.TAG_EMULATOR, nav)
