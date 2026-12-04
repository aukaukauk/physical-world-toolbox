package dev.toolbox.feature.gatt

import androidx.compose.runtime.Composable
import dev.toolbox.core.nav.AppNavigator

/**
 * BLE GATT 浏览器的入口（导航图已经接好，签名不要改）。
 *
 * [address] 是要直接连的 BLE 外设的 MAC 地址（从蓝牙扫描页点进来，`AppNavigator.openGattDevice`）；
 * 从工具目录打开时是 null，页面自己让用户选外设。
 *
 * 还没做：目录里 `implemented = false`，`AppNavigator.openTool` 和 `openGattDevice` 都不会打开这一页。
 * 做这一屏的人换掉这个文件（入口函数可以挪到本包的任意文件里），做完后在目录里把 `implemented` 改成 true。
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun GattRoute(nav: AppNavigator, address: String?) = Unit
