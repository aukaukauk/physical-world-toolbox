package dev.toolbox.core.audio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.toolbox.ui.theme.rememberPageLeaving

/**
 * 发声页面的固定写法，放在 `XxxRoute` 里：
 *
 * - 退到后台（`ON_STOP`：按了 Home、锁屏、切到别的 app）、页面开始离开（返回、被新页面盖住）、离开组合时，
 *   调用 [onStop]，立即停止发声。
 * - [playing] 时保持亮屏：屏幕熄灭等于退到后台，会把正在放的声音（例如节拍器）停掉。
 *
 * ```
 * val playing by vm.playing.collectAsStateWithLifecycle()
 * AudioPageEffects(playing, onStop = vm::stop)
 * ```
 */
@Composable
fun AudioPageEffects(playing: Boolean, onStop: () -> Unit) {
    val stop by rememberUpdatedState(onStop)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            stop()
        }
    }
    val leaving by rememberPageLeaving()
    LaunchedEffect(leaving) { if (leaving) stop() }

    val view = LocalView.current
    DisposableEffect(view, playing) {
        if (!playing) return@DisposableEffect onDispose { }
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}
