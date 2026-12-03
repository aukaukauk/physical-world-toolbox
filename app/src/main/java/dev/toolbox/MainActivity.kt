package dev.toolbox

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import dev.toolbox.core.nav.ToolboxNavHost
import dev.toolbox.ui.theme.ToolboxTheme

/** 唯一的 Activity，竖屏锁定（见清单）。只负责套主题、放导航图。 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ToolboxTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ToolboxTheme.colors.background),
                ) {
                    ToolboxNavHost()
                }
            }
        }
    }
}
