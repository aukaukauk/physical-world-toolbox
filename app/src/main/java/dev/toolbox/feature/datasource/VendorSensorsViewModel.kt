package dev.toolbox.feature.datasource

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.LIST_REFRESH_HZ
import dev.toolbox.core.source.LIST_SENSOR_PERIOD_MICROS
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * 厂商私有传感器的清单。清单是启动时探测好的，读数在页面可见时订阅，和首页「数据源」一样每秒最多刷新 10 次。
 */
class VendorSensorsViewModel(sources: DataSources) : ViewModel() {
    val rows: List<VendorSensorRow> = vendorSensorRows(sources.hardware.vendorSensors)

    /** 各行原始数组的第一个数；还没有读数的不在里面。 */
    val live: StateFlow<Map<SourceKey, Float>> = run {
        val flows: List<Flow<Pair<SourceKey, Float?>>> = rows.filter { it.readable }.mapNotNull { row ->
            sources.sensor(row.key)?.readings(LIST_SENSOR_PERIOD_MICROS)
                ?.perFrame(maxHz = LIST_REFRESH_HZ)
                ?.map<_, Pair<SourceKey, Float?>> { row.key to it.values.firstOrNull() }
                ?.onStart { emit(row.key to null) }
        }
        if (flows.isEmpty()) {
            flowOf(emptyMap())
        } else {
            combine(flows) { pairs -> buildMap { pairs.forEach { (key, v) -> if (v != null) put(key, v) } } }
                .perFrame(maxHz = LIST_REFRESH_HZ)
        }
    }
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, emptyMap())
}
