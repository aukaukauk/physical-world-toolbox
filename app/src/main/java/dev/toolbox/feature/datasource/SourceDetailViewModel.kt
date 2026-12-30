package dev.toolbox.feature.datasource

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.RecordingPage
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.core.source.SpanHistory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 电池、麦克风、Wi-Fi、蜂窝四个数据源页共同的部分：录制、「导出 CSV」、图表看多长。
 * 子类把每条读数填进 [row]，放进导出的缓冲（[recent]），在录时追加到 [recorder]。录制和导出的列都是 [columns]。
 */
abstract class SourceDetailViewModel(
    private val source: DataSourceId,
    private val columns: List<RecordColumn>,
    records: () -> RecordStore,
    appScope: CoroutineScope,
) : ViewModel(), RecordingPage {

    /** 录制器。这几个数据源的时间戳都是 `elapsedRealtimeNanos`，录制器用同一个时钟。 */
    final override val recorder = sourceRecorder(records, viewModelScope, appScope)

    /** 「导出 CSV」：最近 10 秒的每一条读数。 */
    val exporter = SourceCsvExporter(viewModelScope)
    protected val recent = RecentRows(columns.size)
    protected val row = DoubleArray(columns.size)

    /** 开始 / 停止录制。[title] 是页面标题。 */
    open fun toggleRecording(title: String) {
        if (recorder.state.value.isActive) {
            recorder.stop()
        } else {
            recorder.start(tool = null, toolName = title, columns = columns, sourceKey = source.key.encode())
        }
    }

    fun dismissRecording() = recorder.dismiss()

    fun export(context: Context, title: String) = exporter.export(context, title, columns, recent.snapshot())

    fun dismissExport() = exporter.dismiss()

    private val _chartSpan = MutableStateFlow(HistorySpan.TEN_SECONDS)

    /** 图表看多长。 */
    val chartSpan: StateFlow<HistorySpan> = _chartSpan.asStateFlow()

    fun selectSpan(value: HistorySpan) {
        _chartSpan.value = value
    }

    /** 图表的三段历史。页面在后台时留着，回来接着记，中间断开。 */
    protected val spans = SpanHistory(axes = 1)

    override fun onCleared() = recorder.close()
}
