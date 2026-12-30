package dev.toolbox.core.perf

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Window
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import dev.toolbox.core.source.PREFERRED_DISPLAY_HZ
import dev.toolbox.core.source.boostRefreshRate

/**
 * 相机画面开着时，让动画照样按屏幕的高刷新率走。
 *
 * 取景画面每秒 60 帧，系统看整个窗口一直是 60 帧，就把屏幕也降到 60 Hz。只看画面时这样正好，也省电；
 * 可是这时一返回、一切换，动画也只剩 60 帧，和别的页面一比就是掉帧。
 * 所以手指一碰屏幕、一有页面要动，就向系统要高刷新率，动完、手也离开一会儿以后再还回去。
 * 在碰到屏幕时就要，是因为换挡要几帧时间，等动画开始再要就晚了。
 *
 * 没开相机时什么也不做，由系统自己定。能不能给到、给多高，由系统和用户的设置说了算。只在主线程上用（[camera] 除外）。
 * 什么时候要、什么时候还，见 [RefreshBoostPlan]。
 */
object RefreshBoost {
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val plan = RefreshBoostPlan()
    private var window: Window? = null
    private var hz = 0f
    private var raised = false
    private val check = Runnable { apply() }

    /** Activity 建好时调一次。屏幕没有更高的刷新率时一直不起作用。 */
    fun <T> install(activity: T) where T : Activity, T : LifecycleOwner {
        val display = ContextCompat.getDisplayOrDefault(activity)
        val mode = display.mode
        val rates = display.supportedModes
            .filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight }
            .map { it.refreshRate }
        window = activity.window
        hz = boostRefreshRate(rates, PREFERRED_DISPLAY_HZ) ?: 0f
        raised = false
        activity.lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_DESTROY && window === activity.window) {
                    handler.removeCallbacks(check)
                    window = null
                }
            },
        )
    }

    /** 相机开着没有。任何线程都可以调。 */
    fun camera(on: Boolean) {
        if (Looper.myLooper() === Looper.getMainLooper()) update { plan.camera = on } else handler.post { update { plan.camera = on } }
    }

    /** 手指碰到屏幕、离开屏幕。 */
    fun touch() = update { plan.touch(now()) }

    /** 现在有几页在动。 */
    fun motions(running: Int) = update { plan.motions(running, now()) }

    private inline fun update(change: () -> Unit) {
        change()
        apply()
    }

    private fun apply() {
        val window = window ?: return
        if (hz <= 0f) return
        val now = now()
        val want = plan.next(now)
        if (want != raised) {
            raised = want
            window.attributes = window.attributes.also { it.preferredRefreshRate = if (want) hz else 0f }
        }
        handler.removeCallbacks(check)
        if (want) plan.until(now)?.let { handler.postAtTime(check, it) }
    }

    private fun now() = SystemClock.uptimeMillis()
}

/** 什么时候要高刷新率（纯逻辑，有单元测试）。时刻都是同一个时钟的毫秒。 */
internal class RefreshBoostPlan {
    var camera = false
    private var running = 0
    private var calmAt = Long.MIN_VALUE
    private var raised = false

    fun touch(now: Long) = extend(now)

    fun motions(running: Int, now: Long) {
        this.running = running
        extend(now)
    }

    private fun extend(now: Long) {
        calmAt = now + LINGER_MILLIS
    }

    /** 此刻要不要。相机关了也等这一段动完再还，免得在动画中间换挡。 */
    fun next(now: Long): Boolean {
        raised = (camera || raised) && (running > 0 || now < calmAt)
        return raised
    }

    /** 没有新动静的话，几时该还；有页面在动时不定，等它停下来再说。 */
    fun until(now: Long): Long? = if (running > 0) null else maxOf(calmAt, now)

    companion object {
        /** 动完、手离开以后再留多久：页面里的切换、面板的收放都在这段时间里走完。 */
        const val LINGER_MILLIS = 1_200L
    }
}
