package dev.toolbox.core.perf

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.metrics.performance.FrameData
import androidx.metrics.performance.FrameDataApi24
import androidx.metrics.performance.JankStats
import androidx.metrics.performance.PerformanceMetricsState
import androidx.navigation.NavController
import dev.toolbox.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * 应用内掉帧记录（JankStats），只在 profile 包里工作（`BuildConfig.JANK_STATS`；别的包里是常量 false，R8 把这里整段去掉）。
 *
 * - 导航图把当前页面的路由、「是不是在转场中」和「相机是不是在释放中」（[cameraReleasing]）写进 JankStats 的状态
 *   （[TrackPageForJank]），每一帧都带着这几个状态。
 * - 每一帧在 JankStats 的回调线程（不是主线程）上累加：总帧数、卡顿帧数、其中转场中的卡顿帧数、
 *   相机释放中的帧数和卡顿帧数、最慢的一帧。
 * - 帧的页面变了（离开了上一个页面）或应用退到后台时，往 logcat 打一行汇总，标签 `ToolboxJank`；不每帧打日志。
 * - 回调里只做计数和比较，不分配对象。
 *
 * 用法和怎么读数字见 docs/performance.md。
 */
object JankTracking {

    private const val TAG = "ToolboxJank"
    private const val STATE_PAGE = "page"
    private const val STATE_TRANSITION = "transition"
    private const val STATE_CAMERA_RELEASE = "cameraRelease"
    private const val NO_PAGE = "-"

    private val lock = Any()

    // 以下字段只在持有 lock 时读写
    private var page: String = NO_PAGE
    private var frames = 0
    private var jankFrames = 0
    private var jankInTransition = 0
    private var framesInCameraRelease = 0
    private var jankInCameraRelease = 0
    private var worstNanos = 0L

    /** 正在释放相机的各方（相机会话的延后释放队列、AR 会话）。任何线程都可以改。 */
    private val cameraReleasers = MutableStateFlow<Set<Any>>(emptySet())

    private val listener = JankStats.OnFrameListener { frame -> onFrame(frame) }

    /** 在 `setContent` 之后调用（JankStats 要用到窗口的 DecorView）。非 profile 包里什么也不做。 */
    fun install(activity: ComponentActivity) {
        if (!BuildConfig.JANK_STATS) return
        val jankStats = JankStats.createAndTrack(activity.window, listener)
        activity.lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> jankStats.isTrackingEnabled = true
                    Lifecycle.Event.ON_PAUSE -> jankStats.isTrackingEnabled = false
                    Lifecycle.Event.ON_STOP -> synchronized(lock) { flushLocked("后台") }
                    else -> Unit
                }
            },
        )
    }

    private fun onFrame(frame: FrameData) {
        var framePage = NO_PAGE
        var inTransition = false
        var inCameraRelease = false
        val states = frame.states
        for (i in states.indices) {
            val s = states[i]
            when (s.key) {
                STATE_PAGE -> framePage = s.value
                STATE_TRANSITION -> inTransition = true
                STATE_CAMERA_RELEASE -> inCameraRelease = true
            }
        }
        // API 24 起有 CPU 耗时（UI 线程 + RenderThread），比只算 UI 线程更接近这一帧实际花的时间
        val duration = if (frame is FrameDataApi24) frame.frameDurationCpuNanos else frame.frameDurationUiNanos
        synchronized(lock) {
            if (framePage != page) {
                flushLocked("离开")
                page = framePage
            }
            frames++
            if (inCameraRelease) framesInCameraRelease++
            if (frame.isJank) {
                jankFrames++
                if (inTransition) jankInTransition++
                if (inCameraRelease) jankInCameraRelease++
            }
            if (duration > worstNanos) worstNanos = duration
        }
    }

    private fun flushLocked(reason: String) {
        if (frames > 0 && page != NO_PAGE) {
            val percent = jankFrames * 100.0 / frames
            Log.i(
                TAG,
                "page=$page frames=$frames jank=$jankFrames (${"%.1f".format(percent)}%) " +
                    "jankInTransition=$jankInTransition cameraRelease=$jankInCameraRelease/$framesInCameraRelease " +
                    "worst=${"%.1f".format(worstNanos / 1e6)}ms reason=$reason",
            )
        }
        frames = 0
        jankFrames = 0
        jankInTransition = 0
        framesInCameraRelease = 0
        jankInCameraRelease = 0
        worstNanos = 0L
    }

    /**
     * 相机（或 AR 会话）开始 / 结束释放。[owner] 是释放的一方，同一方重复标记没关系；所有方都结束了，帧上的标记才去掉。
     * 任何线程都可以调。非 profile 包里什么也不做。
     */
    fun cameraReleasing(owner: Any, active: Boolean) {
        if (!BuildConfig.JANK_STATS) return
        cameraReleasers.update { if (active) it + owner else it - owner }
    }

    /**
     * 导航图里调一次：把当前页面的路由（`destination.route`，例如 `category/{category}`）、是否在转场中、相机是否在释放中
     * 写进 JankStats 的状态。「转场中」按返回栈里同时可见的条目多于一个算（打开、返回的动画期间新旧两页都可见）。
     */
    @Composable
    @NonRestartableComposable // 不生成重组用的 lambda：非 profile 包里这里只剩一个 return，R8 能把它整个去掉
    fun TrackPageForJank(navController: NavController) {
        if (!BuildConfig.JANK_STATS) return
        val view = LocalView.current
        LaunchedEffect(navController, view) {
            val holder = PerformanceMetricsState.getHolderForHierarchy(view)
            combine(
                navController.currentBackStackEntryFlow.map { it.destination.route ?: NO_PAGE },
                navController.visibleEntries.map { it.size > 1 },
                cameraReleasers.map { it.isNotEmpty() },
            ) { route, transitioning, releasing -> PageFrameState(route, transitioning, releasing) }
                .distinctUntilChanged()
                .collect { (route, transitioning, releasing) ->
                    val state = holder.state ?: return@collect
                    state.putState(STATE_PAGE, route)
                    if (transitioning) state.putState(STATE_TRANSITION, "1") else state.removeState(STATE_TRANSITION)
                    if (releasing) state.putState(STATE_CAMERA_RELEASE, "1") else state.removeState(STATE_CAMERA_RELEASE)
                }
        }
    }
}

private data class PageFrameState(val route: String, val transitioning: Boolean, val releasing: Boolean)
