package dev.toolbox.feature.datasource

import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorEntry
import java.util.Locale

/**
 * 厂商私有传感器组页面的一行。只有静态信息，列表页不订阅任何传感器。
 *
 * @property key 点开时导航用的键（[SourceKey.Sensor]），打开的是通用的传感器数据源页。
 * @property stringType 系统给的字符串类型；没有时为 null，界面写类型编号。
 * @property rate 「最高 N Hz」或上报方式。
 */
data class VendorSensorRow(
    val key: SourceKey,
    val name: String,
    val vendor: String,
    val type: Int,
    val stringType: String?,
    val rate: VendorRate,
)

/** 行上的小标签：连续上报且系统给了最快间隔的写「最高 N Hz」，其余写上报方式（变化时、一次性触发……）。 */
sealed interface VendorRate {
    data class Max(val hz: Float) : VendorRate
    data class Mode(val mode: ReportingMode) : VendorRate
}

fun vendorRate(mode: ReportingMode, nominalRateHz: Float?): VendorRate =
    if (mode == ReportingMode.CONTINUOUS && nominalRateHz != null && nominalRateHz.isFinite() && nominalRateHz > 0f) {
        VendorRate.Max(nominalRateHz)
    } else {
        VendorRate.Mode(mode)
    }

/**
 * 组页面的行。纯函数，单元测试覆盖。
 *
 * 只取厂商私有的；能订阅的排在前面（一次性触发的只列出、读不到持续的数，放到最后），
 * 再按名称（不分大小写）、字符串类型、类型编号排，最后按键排，顺序每次都一样。
 */
fun vendorSensorRows(entries: List<SensorEntry>): List<VendorSensorRow> = entries
    .filter { it.isVendorPrivate }
    .sortedWith(
        compareBy<SensorEntry>(
            { !it.subscribable },
            { it.name.lowercase(Locale.ROOT) },
            { it.stringType.lowercase(Locale.ROOT) },
            { it.type },
            { it.key.encode() },
        ),
    )
    .map { e ->
        VendorSensorRow(
            key = e.key,
            name = e.name.trim(),
            vendor = e.vendor.trim(),
            type = e.type,
            stringType = e.stringType.trim().takeIf { it.isNotEmpty() },
            rate = vendorRate(e.reportingMode, e.nominalRateHz),
        )
    }
