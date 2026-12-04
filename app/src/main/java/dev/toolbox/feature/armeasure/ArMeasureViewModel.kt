package dev.toolbox.feature.armeasure

import android.app.Activity
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn

/**
 * AR 测量。会话（[ArSessionController]）放在 ViewModel 里，和页面的返回栈条目同生共死：
 * 页面离开组合或退后台时暂停（[setActive]），条目被清掉时在后台线程上关闭。
 * 已经放下的点是会话里的锚点，退后台再回来还在（ARCore 能重新定位时）。
 */
class ArMeasureViewModel(context: Context) : ViewModel() {

    internal val controller = ArSessionController(context)

    private val mode = MutableStateFlow(MeasureMode.DISTANCE)

    /** GL 线程每帧的快照，取景框上的画布在绘制阶段读。 */
    val snapshot: StateFlow<ArFrameSnapshot?> = controller.snapshot

    /** 第一帧画面出来了没有（取景框占位淡出）。 */
    val streaming: StateFlow<Boolean> = controller.streaming

    val state: StateFlow<ArMeasureUiState> =
        combine(controller.availability, controller.status, mode, controller.snapshot, controller.streaming) { a, s, m, snap, live ->
            ArMeasureUiState.from(a, s, m, snap, live)
        }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateInScreen(viewModelScope, ArMeasureUiState())

    init {
        controller.checkAvailability()
    }

    fun setActive(active: Boolean) = controller.setActive(active)

    fun selectMode(index: Int) {
        mode.value = MeasureMode.entries.getOrElse(index) { MeasureMode.DISTANCE }
    }

    fun addPoint() = controller.addPoint()

    fun undo() = controller.undo()

    fun clear() = controller.clear()

    fun retry() = controller.retry()

    fun recheck() = controller.recheckAvailability()

    fun requestInstall(activity: Activity) = controller.requestInstall(activity)

    fun onHostResumed(activity: Activity) = controller.onHostResumed(activity)

    override fun onCleared() {
        controller.release()
    }
}
