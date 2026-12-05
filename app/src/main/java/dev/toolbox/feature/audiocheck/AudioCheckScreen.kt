package dev.toolbox.feature.audiocheck

import androidx.compose.runtime.Composable
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.PendingToolPage

/** 声学硬件体检的入口。占位，页面还没做。 */
@Composable
fun AudioCheckRoute(nav: AppNavigator) = PendingToolPage(ToolId.AUDIO_CHECK, nav)
