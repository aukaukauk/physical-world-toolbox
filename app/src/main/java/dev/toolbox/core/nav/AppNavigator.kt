package dev.toolbox.core.nav

import androidx.lifecycle.Lifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId

/**
 * 页面能做的全部跳转。每个页面的入口函数都只拿这一个参数（再加路由参数），
 * 所以以后加跳转不用改各页面的签名，也不用改导航图。
 */
interface AppNavigator {
    fun back()
    fun openCategory(category: Category)

    /** 打开工具页。还没实现的工具什么也不做。 */
    fun openTool(tool: ToolId)
    fun openDataSource(source: DataSourceId)

    companion object {
        /** 预览用：什么也不做。 */
        val Noop: AppNavigator = object : AppNavigator {
            override fun back() = Unit
            override fun openCategory(category: Category) = Unit
            override fun openTool(tool: ToolId) = Unit
            override fun openDataSource(source: DataSourceId) = Unit
        }
    }
}

/**
 * 绑定在某个导航目的地上的实现。只有这个目的地处于 RESUMED 时才响应，
 * 防止转场动画期间连点导致重复跳转或多退一页。
 */
internal class NavControllerNavigator(
    private val navController: NavController,
    private val entry: NavBackStackEntry,
) : AppNavigator {

    private val active: Boolean get() = entry.lifecycle.currentState == Lifecycle.State.RESUMED

    override fun back() {
        if (active && navController.previousBackStackEntry != null) navController.popBackStack()
    }

    override fun openCategory(category: Category) = go(Routes.category(category))

    override fun openTool(tool: ToolId) {
        Routes.tool(tool)?.let(::go)
    }

    override fun openDataSource(source: DataSourceId) = go(Routes.dataSource(source))

    private fun go(route: String) {
        if (active) navController.navigate(route) { launchSingleTop = true }
    }
}
