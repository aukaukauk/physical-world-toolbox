package dev.toolbox.core.source

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * app 是否在前台（至少有一个 Activity 处于 started 状态）。所有数据源用它决定是否打开硬件。
 *
 * 没用 ProcessLifecycleOwner：它在退到后台后还要等 700 ms 才报告，这里要求立即关闭，
 * 也省掉一个依赖。旋转等配置变化引起的 stop → start 不算退到后台。
 */
class ForegroundTracker : Application.ActivityLifecycleCallbacks {
    private var started = 0
    private val _inForeground = MutableStateFlow(false)
    val inForeground: StateFlow<Boolean> = _inForeground.asStateFlow()

    override fun onActivityStarted(activity: Activity) {
        started++
        _inForeground.value = true
    }

    override fun onActivityStopped(activity: Activity) {
        started = (started - 1).coerceAtLeast(0)
        if (started == 0 && !activity.isChangingConfigurations) _inForeground.value = false
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
