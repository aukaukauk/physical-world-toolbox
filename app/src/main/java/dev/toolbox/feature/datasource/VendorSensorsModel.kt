package dev.toolbox.feature.datasource

import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.SensorEntry
import java.util.Locale

/**
 * 厂商私有传感器清单的一行。
 *
 * @property key 点开时导航用的键（[SourceKey.Sensor]），打开的是通用的传感器数据源页。
 * @property name 名字，见 [shortSensorName]；和数据源页的标题一样。
 * @property readable 能不能订阅；一次性触发的只列出，读数写「—」。
 */
data class VendorSensorRow(val key: SourceKey, val name: String, val readable: Boolean)

/**
 * 清单的各行。纯函数，单元测试覆盖。
 *
 * 只取含义不明的厂商私有传感器；能订阅的排在前面（一次性触发的读不到持续的数，放到最后），再按名字（不分大小写）、类型编号排，
 * 最后按键排，顺序每次都一样。
 */
fun vendorSensorRows(entries: List<SensorEntry>): List<VendorSensorRow> = entries
    .filter { it.isUnexplained }
    .map { it to shortSensorName(it.name, it.stringType) }
    .sortedWith(
        compareBy<Pair<SensorEntry, String>>(
            { !it.first.subscribable },
            { it.second.lowercase(Locale.ROOT) },
            { it.first.type },
            { it.first.key.encode() },
        ),
    )
    .map { (entry, name) -> VendorSensorRow(entry.key, name, entry.subscribable) }
