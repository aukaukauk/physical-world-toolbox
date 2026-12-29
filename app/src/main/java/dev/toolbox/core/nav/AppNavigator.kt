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

    /** 打开设置页。 */
    fun openSettings()

    /** 打开设置里「显示的工具」。 */
    fun openVisibleTools()

    /** 打开设置里「首页读数」，选中第 [slot] 格（0 起）。 */
    fun openHomeTiles(slot: Int)

    /** 打开设置里「关于」。 */
    fun openAbout()

    /** 打开「关于」里的「开源许可」。 */
    fun openLicenses()

    /** 打开一份许可的全文，[name] 是 `LicenseText` 的枚举名。 */
    fun openLicense(name: String)

    /** 打开一条记录的详情页，[id] 是 `RecordMeta.id`。 */
    fun openRecord(id: String)

    /** 打开「新录制」。 */
    fun openNewRecording()

    /**
     * 打开蓝牙寻物并直接找 [address]（`AA:BB:CC:DD:EE:FF` 形式的 MAC 地址）这台设备。
     * 蓝牙寻物还没实现、或地址不合法时什么也不做。不带地址的入口是 `openTool(ToolId.BLE_FINDER)`。
     */
    fun openBleFinder(address: String)

    /** 打开硬件体检的「声音」那一栏。只看硬件用 `openTool(ToolId.HARDWARE_CHECK)`。 */
    fun openSoundCheck()

    /** 连接 [address]（`AA:BB:CC:DD:EE:FF` 形式）这台蓝牙设备；[name] 是广播里的名称，当页面标题。地址不合法时什么也不做。 */
    fun openBleLink(address: String, name: String?)

    companion object {
        /** 预览用：什么也不做。 */
        val Noop: AppNavigator = object : AppNavigator {
            override fun back() = Unit
            override fun openCategory(category: Category) = Unit
            override fun openTool(tool: ToolId) = Unit
            override fun openDataSource(key: SourceKey) = Unit
            override fun openSearch() = Unit
            override fun openSettings() = Unit
            override fun openVisibleTools() = Unit
            override fun openHomeTiles(slot: Int) = Unit
            override fun openAbout() = Unit
            override fun openLicenses() = Unit
            override fun openLicense(name: String) = Unit
            override fun openRecord(id: String) = Unit
            override fun openNewRecording() = Unit
            override fun openBleFinder(address: String) = Unit
            override fun openBleLink(address: String, name: String?) = Unit
            override fun openSoundCheck() = Unit
        }
    }
}

/**
 * 绑定在某个导航目的地上的实现。只有它是最上面的一页时才响应：
 * 连点第二下时最上面已经是新的那页，不会重复跳转；上一页还在收回时，下面这页已经是最上面，可以点。
 * 还没展开到位的页不接受点击，在 `pageSurface` 里挡掉。
 */
internal class NavControllerNavigator(
    private val navController: NavController,
    private val entry: NavBackStackEntry,
) : AppNavigator {

    private val active: Boolean
        get() = navController.currentBackStackEntry?.id == entry.id && entry.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    /** 页面还没展开完也能返回，和系统返回手势一样；连点第二下时这一页已经不在最上面，不会多退。 */
    override fun back() {
        if (navController.currentBackStackEntry?.id != entry.id) return
        if (navController.previousBackStackEntry != null) navController.popBackStack()
    }

    override fun openCategory(category: Category) = go(Routes.category(category))

    override fun openTool(tool: ToolId) {
        Routes.tool(tool)?.let(::go)
    }

    override fun openDataSource(key: SourceKey) = go(Routes.dataSource(key))

    override fun openSearch() = go(Routes.SEARCH)

    override fun openSettings() = go(Routes.SETTINGS)

    override fun openVisibleTools() = go(Routes.SETTINGS_TOOLS)

    override fun openHomeTiles(slot: Int) = go(Routes.homeTiles(slot))

    override fun openSoundCheck() = go(Routes.HARDWARE_CHECK_SOUND)

    override fun openAbout() = go(Routes.SETTINGS_ABOUT)

    override fun openLicenses() = go(Routes.SETTINGS_LICENSES)

    override fun openLicense(name: String) = go(Routes.license(name))

    override fun openRecord(id: String) {
        Routes.record(id)?.let(::go)
    }

    override fun openNewRecording() = go(Routes.NEW_RECORDING)

    override fun openBleFinder(address: String) {
        Routes.bleFinderDevice(address)?.let(::go)
    }

    override fun openBleLink(address: String, name: String?) {
        Routes.bleLinkDevice(address, name)?.let(::go)
    }

    private fun go(route: String) {
        if (active) navController.navigate(route) { launchSingleTop = true }
    }
}
