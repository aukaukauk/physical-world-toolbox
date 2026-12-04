package dev.toolbox.feature.wifisignal

import androidx.compose.runtime.Composable
import dev.toolbox.core.nav.AppNavigator

/**
 * Wi-Fi 信号的入口（导航图已经接好，签名不要改）。
 *
 * 还没做：目录里 `implemented = false`，`AppNavigator.openTool` 不会打开这一页。
 * 做这一屏的人换掉这个文件（入口函数可以挪到本包的任意文件里），做完后在目录里把 `implemented` 改成 true。
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun WifiSignalRoute(nav: AppNavigator) = Unit
