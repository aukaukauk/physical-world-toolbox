package dev.toolbox.feature.datasource

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.LIST_SENSOR_PERIOD_MICROS
import dev.toolbox.core.stateInScreenWhenChanged
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * 厂商私有传感器的清单。清单是启动时探测好的，读数在页面可见时订阅，和首页「数据源」一样每秒最多刷新 10 次。
 */
class VendorSensorsViewModel(private val sources: DataSources) : ViewModel() {
    val rows: List<VendorSensorRow> = vendorSensorRows(sources.hardware.vendorSensors)

    /** 各行写什么：原始数组的第一个数；还没有读数的不在里面。写出来还是那几个字时不发。 */
    val live: StateFlow<Map<SourceKey, String>> =
        // 二三十个数据源对象开始收的时候再建，不占打开页面的那一帧
        flow { emitAll(latestReadings(slots()).drop(1)) }.stateInScreenWhenChanged(viewModelScope, emptyMap())

    private fun slots() = rows.filter { it.readable }.mapNotNull { row ->
        sources.sensor(row.key)?.let { sensor ->
            ReadingSlot(row.key, sensor.readings(LIST_SENSOR_PERIOD_MICROS)) { it.values.firstOrNull()?.let(DetailFormat::smart) }
        }
    }
}
