package dev.toolbox.ui.components

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.toolbox.ui.theme.PageTransitionCount

/**
 * 把本窗口的亮度设成 [fraction]（0–1）；为 null 时不动。参数变化或离开组合时恢复进入前的值。
 * 只改本窗口的属性，不改系统亮度设置，app 退到后台后系统亮度不受影响。
 * 预览、没有 Activity 的地方什么也不做。
 */
@Composable
fun WindowBrightness(fraction: Float?) {
    val activity = LocalActivity.current ?: return
    DisposableEffect(activity, fraction) {
        if (fraction == null) return@DisposableEffect onDispose { }
        val window = activity.window
        val previous = window.attributes.screenBrightness
        window.attributes = window.attributes.apply { screenBrightness = fraction.coerceIn(0f, 1f) }
        onDispose { window.attributes = window.attributes.apply { screenBrightness = previous } }
    }
}

/**
 * [enabled] 时隐藏状态栏和导航栏（从边缘滑动可临时唤出）；变回 false 或离开组合时恢复。
 * 不管亮屏：要亮屏的页面另外调 [KeepScreenOn]。预览、没有 Activity 的地方什么也不做。
 *
 * 收起系统栏时主线程要等系统十几毫秒，所以有页面或面板在动时先不收，停稳了再收；还没收就变回 false 的，窗口一次也不碰。
 */
@Composable
fun ImmersiveMode(enabled: Boolean) {
    val activity = LocalActivity.current ?: return
    if (!enabled) return
    val view = LocalView.current
    val bars = remember(activity, view) { SystemBars(WindowCompat.getInsetsController(activity.window, view)) }
    LaunchedEffect(bars) {
        PageTransitionCount.awaitIdle()
        bars.hide()
    }
    DisposableEffect(bars) { onDispose(bars::restore) }
}

private class SystemBars(private val controller: WindowInsetsControllerCompat) {
    private var previousBehavior: Int? = null

    fun hide() {
        previousBehavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    fun restore() {
        val behavior = previousBehavior ?: return
        controller.show(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = behavior
    }
}
