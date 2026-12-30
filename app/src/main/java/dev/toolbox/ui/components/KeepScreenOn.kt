package dev.toolbox.ui.components

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import dev.toolbox.ui.theme.PageTransitionCount
import java.util.WeakHashMap

/**
 * [enabled] 时保持亮屏；变回 false 或离开组合时恢复。测量、发声、记录进行中不用碰屏幕的页面用它：
 * 系统到时间熄屏就等于退到后台，会把正在做的事停掉。
 *
 * 直接改 Activity 窗口的 `FLAG_KEEP_SCREEN_ON`，不用 `View.keepScreenOn`：后者在退到后台（窗口已停）以后清掉时，
 * 系统那边的窗口属性收不到更新，回到前台后一直亮屏（模拟器上用 `dumpsys window` 确认过）。
 *
 * 改这个标志会让系统重新安排一次窗口，主线程要等好几毫秒，所以有页面或面板在动时先不改，停稳了再改（最多拖 [MAX_WAIT_MILLIS]）。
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

private const val CHECK_MILLIS = 50L
private const val MAX_WAIT_MILLIS = 1_500L

/** 每个窗口有几处要求亮屏。只在主线程上用（组合的副作用都在主线程）。 */
private object ScreenOnHolds {
    private val counts = WeakHashMap<Window, Int>()
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    fun acquire(window: Window) {
        val holds = (counts[window] ?: 0) + 1
        counts[window] = holds
        if (holds == 1) settle(window)
    }

    fun release(window: Window) {
        val holds = (counts[window] ?: 0) - 1
        if (holds > 0) {
            counts[window] = holds
        } else {
            counts.remove(window)
            settle(window)
        }
    }

    /** 让窗口的标志跟上计数。等的时候又变了，以最后的计数为准。 */
    private fun settle(window: Window) {
        handler.removeCallbacksAndMessages(window)
        apply(window, waited = 0L)
    }

    private fun apply(window: Window, waited: Long) {
        if (PageTransitionCount.running > 0 && waited < MAX_WAIT_MILLIS) {
            handler.postAtTime({ apply(window, waited + CHECK_MILLIS) }, window, SystemClock.uptimeMillis() + CHECK_MILLIS)
            return
        }
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        val on = window.attributes.flags and flag != 0
        val wanted = window in counts
        if (wanted && !on) window.addFlags(flag) else if (!wanted && on) window.clearFlags(flag)
    }
}
