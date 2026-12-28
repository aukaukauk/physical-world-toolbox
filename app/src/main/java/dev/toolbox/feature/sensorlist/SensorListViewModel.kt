package dev.toolbox.feature.sensorlist

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.export.Exports
import dev.toolbox.core.export.exportFileName
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.flag
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.SensorListing
import dev.toolbox.core.source.rawSensors
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 「导出列表」走到哪一步了。 */
sealed interface SensorExportState {
    data object Idle : SensorExportState

    /** 正在写文件。 */
    data object Working : SensorExportState

    /** 文件写好了，等页面交给系统分享面板（交出去后调 [SensorListViewModel.onExportShown]）。 */
    data class Ready(val file: File) : SensorExportState

    /** 写文件失败，或者没有能接收文件的应用。几秒后自己回到 [Idle]。 */
    data object Failed : SensorExportState
}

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
    private val saved: ToolOptions = ToolOptions.None,
) : ViewModel() {

    val counts: SensorCounts = SensorListLogic.counts(hardware.sensors, hardware.rawSensorCount)

    private val itemsState = MutableStateFlow(hardware.sensors.mapIndexed { i, e -> SensorListItem(e, null, i) })

    /** 列表的行；先给不带额外参数的，读完系统对象后换成完整的。 */
    val items: StateFlow<List<SensorListItem>> = itemsState.asStateFlow()

    private val optionsState = MutableStateFlow(
        SensorListOptions(
            grouping = saved.choice(OptionKey.GROUPING, SensorGrouping.NONE),
            sort = saved.choice(OptionKey.SORT, SensorSort.DEFAULT),
            details = saved.flag(OptionKey.DETAILS, false),
        ),
    )

    /** 搜索词、分组、排序、展开参数。搜索词离开页面清掉，其余记到下次。 */
    val options: StateFlow<SensorListOptions> = optionsState.asStateFlow()

    fun setQuery(query: String) = optionsState.update { it.copy(query = query) }

    fun setGrouping(grouping: SensorGrouping) {
        optionsState.update { it.copy(grouping = grouping) }
        saved.put(OptionKey.GROUPING, grouping)
    }

    fun setSort(sort: SensorSort) {
        optionsState.update { it.copy(sort = sort) }
        saved.put(OptionKey.SORT, sort)
    }

    fun toggleDetails() {
        optionsState.update { it.copy(details = !it.details) }
        saved.put(OptionKey.DETAILS, optionsState.value.details)
    }

    private val exportState = MutableStateFlow<SensorExportState>(SensorExportState.Idle)
    val export: StateFlow<SensorExportState> = exportState.asStateFlow()
    private var exportJob: Job? = null

    private val loadJob: Job = viewModelScope.launch {
        val loaded = withContext(Dispatchers.Default) { runCatching { loadItems() }.getOrNull() }
        if (loaded != null) itemsState.value = loaded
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

    /**
     * 导出整份清单：在 IO 线程上写进缓存目录的 `exports/`（[Exports.newFile]），写好后状态变成 [SensorExportState.Ready]，
     * 页面交给系统分享面板。正在写时再点不重复写。
     *
     * @param title 文件名开头（工具名），后面接设备型号和时间。
     * @param text 取字符串资源，见 [SensorListCsv.build]。
     */
    fun export(context: Context, title: String, device: SensorListCsv.Device, text: (Int) -> String) {
        if (exportState.value == SensorExportState.Working) return
        val appContext = context.applicationContext
        exportJob?.cancel()
        exportState.value = SensorExportState.Working
        exportJob = viewModelScope.launch {
            val file = try {
                // 额外参数（FIFO、最慢间隔）是打开页面时读的，等它读完再写，免得那几列空着
                loadJob.join()
                val items = itemsState.value
                withContext(Dispatchers.IO) {
                    val csv = SensorListCsv.build(items, device, text)
                    val name = exportFileName("$title ${device.name}", "csv", System.currentTimeMillis())
                    Exports.newFile(appContext, name).also { it.writeText(csv, Charsets.UTF_8) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "export failed", e)
                null
            }
            if (file == null) showFailed() else exportState.value = SensorExportState.Ready(file)
        }
    }

    /** 分享面板已经弹出来了。 */
    fun onExportShown() {
        if (exportState.value is SensorExportState.Ready) exportState.value = SensorExportState.Idle
    }

    /** 没有能接收文件的应用（分享面板打不开）。 */
    fun onShareFailed() = showFailed()

    private fun showFailed() {
        exportState.value = SensorExportState.Failed
        exportJob?.cancel()
        exportJob = viewModelScope.launch {
            delay(FAILED_MESSAGE_MILLIS)
            exportState.value = SensorExportState.Idle
        }
    }

    private companion object {
        const val TAG = "SensorList"
        const val FAILED_MESSAGE_MILLIS = 4_000L
    }
}
