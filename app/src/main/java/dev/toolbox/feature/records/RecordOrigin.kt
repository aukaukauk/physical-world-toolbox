package dev.toolbox.feature.records

import androidx.annotation.StringRes
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.record.RecordMeta
import dev.toolbox.core.record.SourceKeys
import dev.toolbox.core.source.HardwareInventory

/**
 * 一条记录是从哪里录的。工具页录的带 `tool`；数据源详情页录的没有 `tool`，只有 `sourceKey`（`SourceKey.encode()`）。
 * 两个都有时（声级计也记了它读的麦克风）按工具算。「新录制」里几个工具、数据源可以录在一起，也没有 `tool`。
 */
sealed interface RecordOrigin {
    data class Tool(val id: ToolId) : RecordOrigin

    /**
     * @property others 后台录制可以同时录几个数据源：第一个之外的。
     * @property tools 和 [keys] 一一对应：录的是哪个工具的读数，直接录数据源的为 null；一个工具都没有时是空的。
     */
    data class Source(val key: SourceKey, val others: List<SourceKey> = emptyList(), val tools: List<ToolId?> = emptyList()) : RecordOrigin {
        val keys: List<SourceKey> get() = listOf(key) + others
    }

    /** 都没有，或者 `sourceKey` 解析不了（旧数据、格式不对）。 */
    data object Unknown : RecordOrigin
}

/** 数据源的名字：资源里有的用中文名，厂商私有等用系统给的名称。 */
sealed interface SourceName {
    data class Res(@StringRes val id: Int) : SourceName

    data class Raw(val text: String) : SourceName

    /** 系统没给名称、类型也不认识：写「传感器（类型 N）」。 */
    data class Unnamed(val type: Int) : SourceName
}

/** 记录来源 → 名称、分类色、图标、能不能打开。纯函数，单元测试覆盖。 */
object RecordOrigins {

    fun of(meta: RecordMeta): RecordOrigin {
        meta.tool?.let { return RecordOrigin.Tool(it) }
        val keys = SourceKeys.decode(meta.sourceKey)
        return if (keys.isEmpty()) RecordOrigin.Unknown else RecordOrigin.Source(keys.first(), keys.drop(1), SourceKeys.tools(meta.sourceKey).takeIf { t -> t.any { it != null } }.orEmpty())
    }

    /** 分类色：工具按目录；数据源按它所属分类，不认识的传感器（含厂商私有）用设备本体，和「数据源」页签一样。 */
    fun category(origin: RecordOrigin): Category? = when (origin) {
        is RecordOrigin.Tool -> ToolCatalog[origin.id].category
        is RecordOrigin.Source -> origin.tools.firstOrNull()?.let { ToolCatalog[it].category } ?: when (val k = origin.key) {
            is SourceKey.Builtin -> k.id.category
            is SourceKey.Sensor -> SensorTypes[k.type]?.category ?: Category.DEVICE
        }
        RecordOrigin.Unknown -> null
    }

    /**
     * 名称，和数据源详情页的标题一致：枚举里的数据源用它的中文名；其余标准类型用类型的中文名；
     * 厂商私有和不认识的类型用系统给的名称（键里就带着，本机没有这个传感器了也写得出来）。
     */
    fun sourceName(key: SourceKey): SourceName = when (key) {
        is SourceKey.Builtin -> SourceName.Res(key.id.title)
        is SourceKey.Sensor -> SensorTypes[key.type]?.let { SourceName.Res(it.title) }
            ?: key.name.trim().takeIf { it.isNotEmpty() }?.let { SourceName.Raw(it) }
            ?: SourceName.Unnamed(key.type)
    }

    /** 图标用哪个数据源的：同类型的其他实例借用默认实例的图标；厂商私有、不认识的为 null（通用的传感器图标）。 */
    fun iconSource(key: SourceKey): DataSourceId? = when (key) {
        is SourceKey.Builtin -> key.id
        is SourceKey.Sensor -> SensorTypes[key.type]?.dataSource
    }

    /** 这台手机上有没有这个数据源（详情页的「打开…」按钮只在有时出现）。 */
    fun sourceAvailable(key: SourceKey, hardware: HardwareInventory): Boolean = when (key) {
        // 卫星定位没有自己的数据源页
        is SourceKey.Builtin -> key.id != DataSourceId.GNSS && !key.id.pending && hardware.has(key.id)
        is SourceKey.Sensor -> hardware.sensorEntry(key) != null
    }
}
