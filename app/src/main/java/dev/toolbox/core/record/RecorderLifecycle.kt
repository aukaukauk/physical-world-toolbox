package dev.toolbox.core.record

import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/**
 * 页面不在前台时停止并保存录制：放在工具页的 `XxxRoute` 里，和 ViewModel 的 `onCleared → recorder.close()` 配合。
 *
 * 导航条目的 `ON_STOP` 在这些时候都会来：按返回离开（条目一开始离开就降到 CREATED）、打开别的页面（原始数据、记录详情）、
 * 切到后台、锁屏。这时数据源也都关了（全应用「离开页面 / 退后台硬件都关」），再录下去只会是一段空白，
 * 所以这一版录制只在页面开着时进行，停下来的那一段照常保存。权限对话框、说明卡只让页面 `ON_PAUSE`，不影响。
 */
@Composable
fun StopRecordingWhenHidden(recorder: Recorder) {
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { recorder.stop(StopCause.LEFT_SCREEN) }
}
