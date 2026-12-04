package dev.toolbox.core.camera

import android.util.Log

/**
 * 进程内的相机 / 闪光灯协调：同一时刻只让一方用。
 *
 * - 相机会话（预览、分析、CameraX 的补光）打开时，[TorchController] 点着的手电先被关掉、标成「被相机占用」；
 * - 相机会话开着的时候，[TorchController] 不去点灯（系统也不允许：手电模式要求相机没被打开），直接报占用。
 *
 * 平时一屏只有一个工具，离开页面就释放，几乎不会撞上；这里兜住页面切换动画期间两屏同时在的那一小段。
 * 别的 app 占着相机时，系统会通过 TorchCallback / CameraState 告诉我们，不经过这里。
 */
internal object CameraArbiter {
    private const val TAG = "CameraArbiter"

    private val sessions = mutableSetOf<Any>()
    private val torches = mutableSetOf<TorchController>()

    /** 本 app 有没有打开着的相机会话。 */
    val cameraBusy: Boolean
        @Synchronized get() = sessions.isNotEmpty()

    /** 相机会话打开前调用：先把点着的手电关掉。 */
    fun sessionOpening(owner: Any) {
        val toPreempt = synchronized(this) {
            sessions += owner
            torches.toList().also { torches.clear() }
        }
        toPreempt.forEach {
            Log.i(TAG, "相机会话打开，关掉手电")
            it.preemptByCamera()
        }
    }

    @Synchronized
    fun sessionClosed(owner: Any) {
        sessions -= owner
    }

    /** 手电点亮后登记；相机会话开着时返回 false（不该点）。 */
    @Synchronized
    fun torchLit(torch: TorchController): Boolean {
        if (sessions.isNotEmpty()) return false
        torches += torch
        return true
    }

    @Synchronized
    fun torchOff(torch: TorchController) {
        torches -= torch
    }
}
