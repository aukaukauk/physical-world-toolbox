package dev.toolbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 用不了的时候占主读数区位置的一句原因：本机缺少硬件、开关关着、打不开。各工具页共用这一种样子，
 * 底色是所在分类的颜色。[action] 是原因下面的按钮。
 */
@Composable
fun ReasonPanel(text: String, containerColor: Color, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    InstrumentPanel(containerColor, modifier, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text(text, style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
        action?.invoke()
    }
}

/** 同上，下面是「重试」：麦克风、相机打不开，读数中断。[enabled] 为 false 时按钮置灰。 */
@Composable
fun RetryPanel(text: String, containerColor: Color, onRetry: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    ReasonPanel(text, containerColor, modifier) {
        PrimaryActionButton(stringResource(R.string.ui_retry), onRetry, Modifier.fillMaxWidth(), enabled = enabled)
    }
