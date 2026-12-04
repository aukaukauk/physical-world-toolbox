package dev.toolbox.feature.records

import androidx.compose.runtime.Composable
import dev.toolbox.core.nav.AppNavigator

/**
 * 一条记录的详情页入口（导航图已经接好，签名不要改）。[recordId] 是 `RecordMeta.id`，
 * 从「记录」页签或工具页录完后的提示点进来（`AppNavigator.openRecord`）。
 *
 * 还没做：现在是空白页。做这一屏的人换掉这个文件（入口函数可以挪到本包的任意文件里）。
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun RecordDetailRoute(recordId: String, nav: AppNavigator) = Unit
