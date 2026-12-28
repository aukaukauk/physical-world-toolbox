package dev.toolbox.core.record

import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.source.SourceGate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 正在录的一条，切走、锁屏后接着录。
 *
 * @property name 通知上写的名字：工具名，或者几个数据源连起来。
 * @property recordId 建好文件之后才有。
 * @property usesMicrophone 用到麦克风：前台服务要声明这一种，不然退到后台就没有声音。
 * @property usesLocation 用到定位、卫星或小区信息：同上。
 */
class LiveRecording(
    val name: String,
    val startedAtEpochMillis: Long,
    val usesMicrophone: Boolean = false,
    val usesLocation: Boolean = false,
    val recordId: String? = null,
    internal val token: Any = Any(),
    internal val onStop: () -> Unit,
) {
    fun withRecordId(id: String) =
        LiveRecording(name, startedAtEpochMillis, usesMicrophone, usesLocation, id, token, onStop)
}

/**
 * 全部正在录的，整个进程一份：工具页、数据源页里开始的（[PageRecordings]），和「记录」页新建的（[BackgroundRecorder]）。
 * 登记之后，它用的数据源退到后台也开着；[RecordingService] 看 [state] 决定挂不挂通知；记录列表按它给停止按钮。
 *
 * @param onAdd 又多了一条。这时 app 在前台，去启动 [RecordingService]。
 */
class LiveRecordings(private val gate: SourceGate, private val onAdd: () -> Unit = {}) {
    private val mutable = MutableStateFlow<List<LiveRecording>>(emptyList())
    val state: StateFlow<List<LiveRecording>> = mutable.asStateFlow()

    fun add(recording: LiveRecording, keys: Set<SourceKey>) {
        gate.hold(recording.token, keys)
        mutable.update { it + recording }
        onAdd()
    }

    /** 文件建好了。 */
    fun started(recording: LiveRecording, recordId: String) = mutable.update { all ->
        all.map { if (it.token === recording.token) it.withRecordId(recordId) else it }
    }

    fun remove(recording: LiveRecording) {
        gate.hold(recording.token, emptySet())
        mutable.update { all -> all.filterNot { it.token === recording.token } }
    }

    /** 停止并保存 [recordId] 这一条。 */
    fun stop(recordId: String) {
        mutable.value.firstOrNull { it.recordId == recordId }?.onStop?.invoke()
    }

    /** 全部停止并保存。 */
    fun stopAll() = mutable.value.forEach { it.onStop() }
}
