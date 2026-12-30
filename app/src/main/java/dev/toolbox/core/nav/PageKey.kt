package dev.toolbox.core.nav

import androidx.navigation.NavBackStackEntry

/** 页面在转场里的键：填好参数的路由（`tool/level`、`category/LIGHT`、`source/…`），和卡片上 [Routes] 拼出来的一致。 */
internal fun pageKey(entry: NavBackStackEntry): String? {
    val pattern = entry.destination.route ?: return null
    // 绝大部分路由没有参数，连参数包也不用取。
    if ('{' !in pattern) return pattern
    val args = entry.arguments
    return fillRoute(pattern) { name -> args?.getString(name) }
}

/** 把路由模板里的 `{参数}` 换成参数值；缺的参数原样留着（这样的键不会和任何卡片对上）。 */
internal fun fillRoute(pattern: String, arg: (String) -> String?): String =
    if ('{' !in pattern) pattern else ROUTE_ARG.replace(pattern) { match -> arg(match.groupValues[1]) ?: match.value }

private val ROUTE_ARG = Regex("""\{([^}]+)\}""")
