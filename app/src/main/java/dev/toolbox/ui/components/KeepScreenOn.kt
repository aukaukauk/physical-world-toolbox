package dev.toolbox.ui.components

import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import java.util.WeakHashMap

/**
 * [enabled] 时保持亮屏；变回 false 或离开组合时恢复。测量、发声、记录进行中不用碰屏幕的页面用它：
 * 系统到时间熄屏就等于退到后台，会把正在做的事停掉。
 *
 * 直接改 Activity 窗口的 `FLAG_KEEP_SCREEN_ON`，不用 `View.keepScreenOn`：后者在退到后台（窗口已停）以后清掉时，
 * 系统那边的窗口属性收不到更新，回到前台后一直亮屏（模拟器上用 `dumpsys window` 确认过）。
 *
 * 全应用只有一个窗口，所以按窗口计数：转场里两个页面同时要亮屏时，先离开的那个不会把后来的那个的标志清掉。
 * 预览、没有 Activity 的地方什么也不做。
 */
@Composable
fun KeepScreenOn(enabled: Boolean) {
    val window = LocalActivity.current?.window
    DisposableEffect(window, enabled) {
        if (!enabled || window == null) return@DisposableEffect onDispose { }
        ScreenOnHolds.acquire(window)
        onDispose { ScreenOnHolds.release(window) }
    }
}

/** 每个窗口有几处要求亮屏。只在主线程上用（组合的副作用都在主线程）。 */
private object ScreenOnHolds {
    private val counts = WeakHashMap<Window, Int>()

    fun acquire(window: Window) {
        val holds = (counts[window] ?: 0) + 1
        counts[window] = holds
        if (holds == 1) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    fun release(window: Window) {
        val holds = (counts[window] ?: 0) - 1
        if (holds > 0) {
            counts[window] = holds
        } else {
            counts.remove(window)
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}
