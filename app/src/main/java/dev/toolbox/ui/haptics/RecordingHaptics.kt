package dev.toolbox.ui.haptics

import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.catalog.VibrationSensitivity
import dev.toolbox.core.nav.Routes
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopCause

/**
 * 录制按钮的触感（纯函数，有单元测试）。按录制器状态的**变化**出，不按点击出：
 *
 * | 变化 | 普通页面 | 敏感页面（数据来自加速度计、陀螺仪、磁力计、麦克风） |
 * | --- | --- | --- |
 * | （空闲、正在开始、已保存）→ 录制中 | 确认 | 不出（否则记录的头几十毫秒里就是我们自己的振动） |
 * | → 已保存（用户停止） | 确认 | 确认（录制器这时已经停了、文件已经收尾） |
 * | → 已保存（到上限、数据源断了） | 拒绝 | 拒绝 |
 * | → 已保存（离开页面） | 不出 | 不出 |
 * | → 出错 | 拒绝 | 拒绝 |
 *
 * 敏感页面从「正在开始」到「正在保存」整段登记安静（[quietWhile]），这期间页面上其他控件的触感也被压掉。
 */
object RecordingHaptics {

    /** 录制器从 [from] 变成 [to] 时出哪种触感；不出为 null。 */
    fun feedback(from: RecorderState, to: RecorderState, sensitive: Boolean): HapticKind? {
        if (from::class == to::class) return null
        return when (to) {
            // 「正在开始」常常只停留一帧，界面未必看得到，所以从任何非录制状态进来都算开始
            is RecorderState.Recording -> if (sensitive || from is RecorderState.Saving) null else HapticKind.CONFIRM
            is RecorderState.Saved -> when (to.cause) {
                StopCause.USER -> HapticKind.CONFIRM
                StopCause.LIMIT, StopCause.SOURCE_LOST -> HapticKind.REJECT
                StopCause.LEFT_SCREEN -> null
            }
            is RecorderState.Failed -> HapticKind.REJECT
            else -> null
        }
    }

    /** 敏感页面在这几个状态里要求安静：正在开始、录制中、正在保存（录制器还会收下读数或还没收尾）。 */
    fun quietWhile(state: RecorderState, sensitive: Boolean): Boolean =
        sensitive && (state is RecorderState.Starting || state is RecorderState.Recording || state is RecorderState.Saving)
}

/**
 * 按导航目的地判断所在页面是不是「敏感页面」（纯函数，有单元测试）。工具页看目录里这个工具声明的数据源，
 * 数据源页看这个数据源（[VibrationSensitivity]）。不认识的目的地（预览、以后改了路由的写法）一律算敏感：
 * 判错的后果只是录制时少一下触感，不会让读数里混进马达的振动。
 */
internal object HapticPages {
    private val toolByRoute: Map<String, ToolId> = ToolId.entries.associateBy(Routes::toolRoute)

    /** 不录制、不测量的页面。 */
    private val plainRoutes = setOf(Routes.HOME, Routes.CATEGORY, Routes.SEARCH, Routes.RECORD)

    /**
     * @param route 导航目的地的路由模板（`NavDestination.route`，例如 `tool/level`、`source/{source}`）。
     * @param sourceArg 数据源页的参数（[Routes.ARG_SOURCE]）。
     */
    fun isSensitive(route: String?, sourceArg: String?): Boolean = when (route) {
        null -> true
        in plainRoutes -> false
        Routes.DATA_SOURCE -> Routes.parseSourceKey(sourceArg)?.let(VibrationSensitivity::source) ?: true
        Routes.GATT_DEVICE -> VibrationSensitivity.tool(ToolCatalog[ToolId.GATT_BROWSER])
        Routes.BLE_FINDER_DEVICE -> VibrationSensitivity.tool(ToolCatalog[ToolId.BLE_FINDER])
        else -> toolByRoute[route]?.let { VibrationSensitivity.tool(ToolCatalog[it]) } ?: true
    }
}
