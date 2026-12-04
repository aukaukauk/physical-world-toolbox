package dev.toolbox.feature.sensorlist

import android.hardware.Sensor
import android.hardware.SensorManager
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.SensorListing
import dev.toolbox.core.source.rawSensors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 「后续版本提供」在按钮上停留多久。 */
private const val LATER_HINT_MILLIS = 2_000L

/**
 * 全传感器列表。清单是启动时检测好的静态信息（[HardwareInventory.sensors]）；清单里没有的几项参数
 * （最慢间隔、FIFO、动态传感器）打开页面时从系统传感器对象上读一次。只读系统声明，不注册任何传感器，
 * 所以这一页不耗电，也没有要在离开时关掉的东西。
 *
 * @param sensorManager 系统的 [SensorManager]；取不到时只显示清单里有的参数。
 */
class SensorListViewModel(
    private val hardware: HardwareInventory,
    private val sensorManager: SensorManager?,
) : ViewModel() {

    val counts: SensorCounts = SensorListLogic.counts(hardware.sensors, hardware.rawSensorCount)

    private val itemsState = MutableStateFlow(hardware.sensors.mapIndexed { i, e -> SensorListItem(e, null, i) })

    /** 列表的行；先给不带额外参数的，读完系统对象后换成完整的。 */
    val items: StateFlow<List<SensorListItem>> = itemsState.asStateFlow()

    private val optionsState = MutableStateFlow(SensorListOptions())

    /** 搜索词、分组、排序、展开参数。跟着 ViewModel 走：转屏不丢，离开页面清掉。 */
    val options: StateFlow<SensorListOptions> = optionsState.asStateFlow()

    fun setQuery(query: String) = optionsState.update { it.copy(query = query) }

    fun setGrouping(grouping: SensorGrouping) = optionsState.update { it.copy(grouping = grouping) }

    fun setSort(sort: SensorSort) = optionsState.update { it.copy(sort = sort) }

    fun toggleDetails() = optionsState.update { it.copy(details = !it.details) }

    private val exportHintState = MutableStateFlow(false)
    val exportHint: StateFlow<Boolean> = exportHintState.asStateFlow()
    private var hintJob: Job? = null

    init {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.Default) { runCatching { loadItems() }.getOrNull() }
            if (loaded != null) itemsState.value = loaded
        }
    }

    private fun loadItems(): List<SensorListItem> {
        val manager = sensorManager ?: return itemsState.value
        val (all, raw) = manager.rawSensors()
        val keys = SensorListing.instanceKeys(raw)
        return hardware.sensors.mapIndexed { i, entry ->
            val extras = SensorListLogic.rawIndexFor(entry, raw, keys)?.let { all.getOrNull(it) }?.let(::extrasOf)
            SensorListItem(entry, extras, i)
        }.also { list -> Log.i(TAG, "extras for ${list.count { it.extras != null }} of ${list.size} sensors") }
    }

    private fun extrasOf(sensor: Sensor): SensorExtras = SensorExtras(
        maxDelayMicros = sensor.maxDelay,
        fifoReserved = sensor.fifoReservedEventCount,
        fifoMax = sensor.fifoMaxEventCount,
        dynamic = sensor.isDynamicSensor,
        additionalInfo = sensor.isAdditionalInfoSupported,
    )

    /** 导出这一版不做：按钮文字换成「后续版本提供」约两秒。 */
    fun onExport() {
        exportHintState.value = true
        hintJob?.cancel()
        hintJob = viewModelScope.launch {
            delay(LATER_HINT_MILLIS)
            exportHintState.value = false
        }
    }

    private companion object {
        const val TAG = "SensorList"
    }
}
