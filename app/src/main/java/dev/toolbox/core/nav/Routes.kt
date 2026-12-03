package dev.toolbox.core.nav

import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolId

/** 全部路由。路由字符串只在这里拼，页面里不要手写。 */
object Routes {
    const val HOME = "home"

    const val ARG_CATEGORY = "category"
    const val CATEGORY = "category/{$ARG_CATEGORY}"

    /** 数据源页的参数是 [SourceKey.encode] 的结果：枚举里的数据源就是枚举名，其余传感器见 [SourceKey]。 */
    const val ARG_SOURCE = "source"
    const val DATA_SOURCE = "source/{$ARG_SOURCE}"

    // v0.0.1 的五个工具
    const val LIGHT_METER = "tool/light_meter"
    const val LEVEL = "tool/level"
    const val COMPASS = "tool/compass"
    const val SOUND_LEVEL = "tool/sound_level"
    const val SKY_VIEW = "tool/sky_view"

    // v0.0.2 光与色的八个工具
    const val COLOR_PICK = "tool/color_pick"
    const val COLOR_TEMP = "tool/color_temp"
    const val EXPOSURE = "tool/exposure"
    const val FLICKER = "tool/flicker"
    const val MAGNIFIER = "tool/magnifier"
    const val TORCH = "tool/torch"
    const val COLOR_GEN = "tool/color_gen"
    const val STROBE = "tool/strobe"

    fun category(category: Category) = "category/${category.name}"

    fun dataSource(id: DataSourceId) = dataSource(SourceKey.Builtin(id))

    fun dataSource(key: SourceKey) = "source/${key.encode()}"

    /** 工具页的路由；还没实现的工具返回 null。 */
    fun tool(id: ToolId): String? = when (id) {
        ToolId.LIGHT_METER -> LIGHT_METER
        ToolId.LEVEL -> LEVEL
        ToolId.COMPASS -> COMPASS
        ToolId.SOUND_LEVEL -> SOUND_LEVEL
        ToolId.SKY_VIEW -> SKY_VIEW
        ToolId.COLOR_PICKER -> COLOR_PICK
        ToolId.COLOR_TEMPERATURE -> COLOR_TEMP
        ToolId.EXPOSURE -> EXPOSURE
        ToolId.FLICKER_DETECTOR -> FLICKER
        ToolId.MAGNIFIER -> MAGNIFIER
        ToolId.FLASHLIGHT -> TORCH
        ToolId.COLOR_GENERATOR -> COLOR_GEN
        ToolId.STROBE -> STROBE
        else -> null
    }

    fun parseCategory(arg: String?): Category? = Category.entries.firstOrNull { it.name == arg }

    /** 只认枚举里的数据源（v0.0.1 的写法）；任意传感器用 [parseSourceKey]。 */
    fun parseDataSource(arg: String?): DataSourceId? = parseSourceKey(arg)?.builtinId

    fun parseSourceKey(arg: String?): SourceKey? = SourceKey.decode(arg)
}
