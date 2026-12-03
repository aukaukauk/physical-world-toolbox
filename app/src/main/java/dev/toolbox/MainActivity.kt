package dev.toolbox

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import dev.toolbox.core.nav.ToolboxNavHost

/**
 * 唯一的 Activity，竖屏锁定（见清单）。只负责套主题、放导航图。
 *
 * 设计系统合并进来后，把这里的 MaterialTheme 换成 `ui/theme` 里的主题。
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    ToolboxNavHost()
                }
            }
        }
    }
}
