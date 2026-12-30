package dev.toolbox.feature.sensorlist

import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.RawSensor
import dev.toolbox.core.source.SensorEntry
import dev.toolbox.core.source.SensorKind
import dev.toolbox.core.source.SensorListing
import java.util.Locale

/*
 * 传感器列表的纯逻辑：筛选、几个计数。不碰 Android 对象，单元测试覆盖。
 */

/**
 * 清单（[dev.toolbox.core.source.HardwareInventory.sensors]）里没有、列表要显示的几项硬件参数，
 * 页面打开时从系统传感器对象上读一次。读不到（对不上实例）时整项为 null，页面写「—」。
 *
 * @property maxDelayMicros 最慢采样间隔（µs，`Sensor.getMaxDelay()`）；0 表示没有声明。
 * @property fifoReserved 硬件 FIFO 给这个传感器保留的事件数（`getFifoReservedEventCount()`）。
 * @property fifoMax FIFO 里这个传感器最多能存的事件数（`getFifoMaxEventCount()`）；0 表示没有批处理 FIFO。
 * @property dynamic 动态传感器（外接、运行时加入的，`isDynamicSensor()`）。
 * @property additionalInfo 支持附加信息上报（`isAdditionalInfoSupported()`）。
 */
data class SensorExtras(
    val maxDelayMicros: Int,
    val fifoReserved: Int,
    val fifoMax: Int,
    val dynamic: Boolean,
    val additionalInfo: Boolean,
)

/** 列表里的一行：清单项，加上额外的硬件参数。[index] 是在清单里排第几，也用来认是哪一行。 */
data class SensorListItem(
    val entry: SensorEntry,
    val extras: SensorExtras?,
    val index: Int,
)

/** 一共几个，各种来历的有几个（没有的不在里面，按 [SensorKind] 的顺序）。 */
data class SensorCounts(val total: Int, val kinds: List<Pair<SensorKind, Int>>)

object SensorListLogic {

    /**
     * 清单里的一项对应系统列表里的哪一个（下标）：[SourceKey.Sensor] 按实例键找；
     * [SourceKey.Builtin]（已知类型的默认实例）找同类型、`isDefault` 的那一个。找不到返回 null。
     *
     * @param keys `SensorListing.instanceKeys(raw)`，和 [raw] 一一对应。
     */
    fun rawIndexFor(entry: SensorEntry, raw: List<RawSensor>, keys: List<SourceKey.Sensor>): Int? = when (val k = entry.key) {
        is SourceKey.Sensor -> keys.indexOf(k).takeIf { it >= 0 }
        is SourceKey.Builtin -> raw.indexOfFirst { it.isDefault && it.type == entry.type }.takeIf { it >= 0 }
    }

    fun counts(entries: List<SensorEntry>): SensorCounts = SensorCounts(
        total = entries.size,
        kinds = SensorKind.entries.map { kind -> kind to entries.count { it.kind == kind } }.filter { it.second > 0 },
    )

    /**
     * 按关键词筛选：空白分开的每个词都要出现在名称、厂商、字符串类型、中文类型名或类型编号里（不分大小写）。
     * 空关键词不筛。
     *
     * @param title 已知类型的中文名（「加速度计」）；不认识的类型返回 null。
     */
    class Filter(private val items: List<SensorListItem>, title: (SensorEntry) -> String?) {
        // 只有真的打字才拼索引。英文大小写、字段边界、默认编号都沿用原来的匹配方式。
        private val fields by lazy {
            items.map { item ->
                val e = item.entry
                val label = title(e)
                buildString(e.name.length + e.vendor.length + e.stringType.length + (label?.length ?: 0) + 14) {
                    append(e.name).append('\u0000').append(e.vendor).append('\u0000').append(e.stringType)
                    label?.let { append('\u0000').append(it) }
                    append('\u0000').append(e.type)
                }.lowercase(Locale.ROOT)
            }
        }

        fun match(query: String): List<SensorListItem> {
            val text = query.trim()
            if (text.isEmpty()) return items
            val term = text.lowercase(Locale.ROOT)
            val haystacks = fields
            if (term.none { it.isWhitespace() }) return items.filterIndexed { i, _ -> term in haystacks[i] }
            val words = term.split(WHITESPACE).filter { it.isNotEmpty() }
            return items.filterIndexed { i, _ -> words.all { it in haystacks[i] } }
        }
    }

    /** 行上显示的名称：认得的类型写中文名，其余是系统给的名称，名称也空着时用字符串类型。 */
    fun displayName(entry: SensorEntry, title: String?): String = title ?: entry.name.ifBlank { entry.stringType }

    /** 名称下面那一行：名称写了中文的，这里是型号（去掉唤醒字样）；写的就是型号的，这里是厂商。都没有时为空。 */
    fun subtitle(entry: SensorEntry, title: String?): String =
        if (title != null) SensorListing.baseName(entry.name).ifBlank { entry.vendor } else entry.vendor

    private val WHITESPACE = Regex("""\s+""")
}
