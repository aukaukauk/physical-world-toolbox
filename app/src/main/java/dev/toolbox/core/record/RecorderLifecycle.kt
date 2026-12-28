package dev.toolbox.core.record

import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/**
 * 页面不在前台时停止并保存录制：放在 `XxxRoute` 里。只给后台录不了的页面用（相机退到后台就关了，再录下去是一段空白）；
 * 其余页面用 [recordingViewModel]，离开、锁屏都接着录。
 *
 * 导航条目的 `ON_STOP` 在这些时候都会来：返回、打开别的页面、切到后台、锁屏。权限对话框、说明卡只让页面 `ON_PAUSE`，不影响。
 */
@Composable
fun StopRecordingWhenHidden(recorder: Recorder) {
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { recorder.stop(StopCause.LEFT_SCREEN) }
}
