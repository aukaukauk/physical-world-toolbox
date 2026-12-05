package dev.toolbox.core.nav

import androidx.lifecycle.Lifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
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

    /** 打开任意一个数据源的页面，键来自 `HardwareInventory.sensors` 或 [DataSourceId.key]。 */
    fun openDataSource(key: SourceKey)

    /** 打开枚举里的数据源（v0.0.1 的写法，等同于 `openDataSource(source.key)`）。 */
    fun openDataSource(source: DataSourceId) = openDataSource(SourceKey.Builtin(source))

    /** 打开搜索页。 */
    fun openSearch()

    /** 打开一条记录的详情页，[id] 是 `RecordMeta.id`。 */
    fun openRecord(id: String)

    /**
     * 打开 GATT 浏览器并直接连 [address]（`AA:BB:CC:DD:EE:FF` 形式的 MAC 地址）这台 BLE 外设。
     * GATT 浏览器还没实现、或地址不合法时什么也不做。不带地址的入口是 `openTool(ToolId.GATT_BROWSER)`。
     */
    fun openGattDevice(address: String)

    /**
     * 打开蓝牙寻物并直接找 [address]（`AA:BB:CC:DD:EE:FF` 形式的 MAC 地址）这台设备。
     * 蓝牙寻物还没实现、或地址不合法时什么也不做。不带地址的入口是 `openTool(ToolId.BLE_FINDER)`。
     */
    fun openBleFinder(address: String)

    companion object {
        /** 预览用：什么也不做。 */
        val Noop: AppNavigator = object : AppNavigator {
            override fun back() = Unit
            override fun openCategory(category: Category) = Unit
            override fun openTool(tool: ToolId) = Unit
            override fun openDataSource(key: SourceKey) = Unit
            override fun openSearch() = Unit
            override fun openRecord(id: String) = Unit
            override fun openGattDevice(address: String) = Unit
            override fun openBleFinder(address: String) = Unit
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

    override fun openDataSource(key: SourceKey) = go(Routes.dataSource(key))

    override fun openSearch() = go(Routes.SEARCH)

    override fun openRecord(id: String) {
        Routes.record(id)?.let(::go)
    }

    override fun openGattDevice(address: String) {
        Routes.gattDevice(address)?.let(::go)
    }

    override fun openBleFinder(address: String) {
        Routes.bleFinderDevice(address)?.let(::go)
    }

    private fun go(route: String) {
        if (active) navController.navigate(route) { launchSingleTop = true }
    }
}
