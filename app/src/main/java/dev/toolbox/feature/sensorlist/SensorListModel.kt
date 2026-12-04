package dev.toolbox.feature.sensorlist

import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.RawSensor
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorEntry
import dev.toolbox.core.source.SensorKind
import java.util.Locale

/*
 * 全传感器列表的纯逻辑：筛选、排序、分组、几个计数。不碰 Android 对象，单元测试覆盖。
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

/** 列表里的一行：清单项，加上额外的硬件参数。[index] 是清单里的原始顺序（「默认」排序用）。 */
data class SensorListItem(
    val entry: SensorEntry,
    val extras: SensorExtras?,
    val index: Int,
)

/** 怎么分组。 */
enum class SensorGrouping { KIND, VENDOR, REPORTING, NONE }

/** 怎么排序。 */
enum class SensorSort { DEFAULT, NAME, RATE, POWER }

/**
 * 页面上的筛选条件。默认和稿子一样：一整张「全部传感器」，不分组、按清单顺序、只显示摘要。
 *
 * @property details 每一行展开全部硬件参数。
 */
data class SensorListOptions(
    val query: String = "",
    val grouping: SensorGrouping = SensorGrouping.NONE,
    val sort: SensorSort = SensorSort.DEFAULT,
    val details: Boolean = false,
)

/** 分组的标题。 */
sealed interface SensorGroupKey {
    data object All : SensorGroupKey
    data class Kind(val kind: SensorKind) : SensorGroupKey
    data class Vendor(val vendor: String) : SensorGroupKey
    data class Reporting(val mode: ReportingMode) : SensorGroupKey
}

data class SensorGroup(val key: SensorGroupKey, val items: List<SensorListItem>)

/**
 * 摊平后的列表里的一行：分组标题或一个传感器。页面把它们放在同一列里，各用 [key] 做键，
 * 换排序、换分组、筛选时同一个传感器还是同一行，能滑到新位置（跨组也一样）。
 */
sealed interface SensorListRow {
    /** 行的键：跨排序、分组、筛选不变，同一份列表里不重复。 */
    val key: Any

    /** 分组标题；[first] 是第一组的（上面没有别的组）。 */
    data class Header(val group: SensorGroupKey, val count: Int, val first: Boolean) : SensorListRow {
        override val key: Any get() = HeaderKey(group)
    }

    data class Sensor(val item: SensorListItem, override val key: Any) : SensorListRow
}

/** 分组标题的键，和传感器的键（[SourceKey]）不会相等。 */
data class HeaderKey(val group: SensorGroupKey)

/** 头部的几个数。 */
data class SensorCounts(val total: Int, val vendorPrivate: Int, val onChange: Int, val raw: Int) {
    /** 唤醒 / 非唤醒合并掉了几个。 */
    val merged: Int get() = (raw - total).coerceAtLeast(0)
}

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

    fun counts(entries: List<SensorEntry>, rawCount: Int): SensorCounts = SensorCounts(
        total = entries.size,
        vendorPrivate = entries.count { it.isVendorPrivate },
        onChange = entries.count { it.reportsOnChange },
        raw = rawCount,
    )

    /**
     * 按关键词筛选：空白分开的每个词都要出现在名称、厂商、字符串类型、中文类型名或类型编号里（不分大小写）。
     * 空关键词不筛。
     *
     * @param title 已知类型的中文名（「加速度计」）；不认识的类型返回 null。
     */
    fun filter(items: List<SensorListItem>, query: String, title: (SensorEntry) -> String?): List<SensorListItem> {
        val words = query.trim().lowercase(Locale.ROOT).split(WHITESPACE).filter { it.isNotEmpty() }
        if (words.isEmpty()) return items
        return items.filter { item ->
            val e = item.entry
            val haystack = listOfNotNull(e.name, e.vendor, e.stringType, title(e), e.type.toString())
                .joinToString("\u0000")
                .lowercase(Locale.ROOT)
            words.all { it in haystack }
        }
    }

    /**
     * 排序。[SensorSort.DEFAULT] 是清单原来的顺序（首页数据源那几种在前，厂商私有在后）；
     * 名称按显示名（没有名称时用中文类型名）不分大小写；采样率、功耗从大到小，没有的排在最后。相同的保持原顺序。
     */
    fun sort(items: List<SensorListItem>, sort: SensorSort, title: (SensorEntry) -> String?): List<SensorListItem> = when (sort) {
        SensorSort.DEFAULT -> items.sortedBy { it.index }
        SensorSort.NAME -> items.sortedWith(
            compareBy<SensorListItem> { displayName(it.entry, title).lowercase(Locale.ROOT) }.thenBy { it.index },
        )
        SensorSort.RATE -> items.sortedWith(
            compareBy<SensorListItem> { it.entry.nominalRateHz == null }
                .thenByDescending { it.entry.nominalRateHz ?: 0f }
                .thenBy { it.index },
        )
        SensorSort.POWER -> items.sortedWith(
            compareBy<SensorListItem> { !hasPower(it) }
                .thenByDescending { it.entry.info.powerMilliAmps }
                .thenBy { it.index },
        )
    }

    /**
     * 分组。组内保持传进来的顺序（先排序再分组）；空组不出现。
     * 来历按硬件、融合、厂商私有、未知；上报方式按连续、变化时、一次性、按事件；
     * 厂商按传感器个数从多到少，个数相同按名称，没填厂商的排最后。
     */
    fun group(items: List<SensorListItem>, grouping: SensorGrouping): List<SensorGroup> = when (grouping) {
        SensorGrouping.NONE -> if (items.isEmpty()) emptyList() else listOf(SensorGroup(SensorGroupKey.All, items))
        SensorGrouping.KIND -> SensorKind.entries.mapNotNull { kind ->
            items.filter { it.entry.kind == kind }.takeIf { it.isNotEmpty() }?.let { SensorGroup(SensorGroupKey.Kind(kind), it) }
        }
        SensorGrouping.REPORTING -> ReportingMode.entries.mapNotNull { mode ->
            items.filter { it.entry.reportingMode == mode }.takeIf { it.isNotEmpty() }?.let { SensorGroup(SensorGroupKey.Reporting(mode), it) }
        }
        SensorGrouping.VENDOR -> items.groupBy { it.entry.vendor.trim() }
            .entries
            .sortedWith(
                compareBy<Map.Entry<String, List<SensorListItem>>> { it.key.isEmpty() }
                    .thenByDescending { it.value.size }
                    .thenBy { it.key.lowercase(Locale.ROOT) },
            )
            .map { SensorGroup(SensorGroupKey.Vendor(it.key), it.value) }
    }

    /** 筛选 → 排序 → 分组，页面每次改条件调一次。 */
    fun arrange(
        items: List<SensorListItem>,
        query: String,
        sort: SensorSort,
        grouping: SensorGrouping,
        title: (SensorEntry) -> String?,
    ): List<SensorGroup> = group(sort(filter(items, query, title), sort, title), grouping)

    /**
     * 把分组摊平成一列行：每组一个标题（不分组时的「全部」没有标题），后面是这组的传感器。
     * 传感器的键是它的 [SourceKey]（和打开数据源页的卡片同一个）；万一同一个键出现两次，后来的加上清单序号区分。
     */
    fun rows(groups: List<SensorGroup>): List<SensorListRow> = buildList {
        val seen = HashSet<Any>()
        groups.forEachIndexed { gi, group ->
            if (group.key != SensorGroupKey.All) add(SensorListRow.Header(group.key, group.items.size, first = gi == 0))
            group.items.forEach { item ->
                val key: Any = if (seen.add(item.entry.key)) item.entry.key else item.entry.key to item.index
                add(SensorListRow.Sensor(item, key))
            }
        }
    }

    /** 行上显示的名称：系统给的名称，空的时候用中文类型名，再不行用字符串类型。 */
    fun displayName(entry: SensorEntry, title: (SensorEntry) -> String?): String =
        entry.name.ifBlank { title(entry) ?: entry.stringType }

    /** 功耗填了才算（很多机型的融合、厂商传感器填 0）。 */
    private fun hasPower(item: SensorListItem): Boolean = item.entry.info.powerMilliAmps > 0f

    private val WHITESPACE = Regex("""\s+""")
}
