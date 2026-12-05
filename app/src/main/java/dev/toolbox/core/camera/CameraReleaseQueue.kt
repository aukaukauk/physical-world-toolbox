package dev.toolbox.core.camera

import android.os.Handler
import android.os.Looper
import android.os.MessageQueue
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import dev.toolbox.core.perf.JankTracking
import dev.toolbox.ui.theme.PageTransitionCount

/**
 * 相机的延后释放（应用级，只在主线程上用）。
 *
 * 页面离开组合的那一帧正好是收起转场的最后一帧，下一页也在这时落位、开始自己的动效；CameraX 的解绑、
 * 会话生命周期的销毁都要在主线程上做，放在这一帧里就是一次明显的卡顿。所以 [CameraSession] 不在离开组合时当场解绑，
 * 而是把释放交到这里：等所有页面的转场都走完（[PageTransitionCount]）并且主线程空闲时再做，一次空闲只做一步，
 * 步骤之间让出主线程。排程规则在 [ReleasePlan]（纯逻辑，有单元测试）。
 *
 * - 最多等 [MAX_DELAY_MILLIS]：首页这类一直有东西在动的页面上，主线程可能很久都等不到空闲回调
 *   （相机预热时在模拟器上见过拖到七秒以后，见 [CameraWarmup]），到时间就不再等空闲，每条消息做一步。
 *   相机的隐私指示灯因此最多比当场解绑晚这么久熄灭。
 * - 空闲回调也可能落在下一页两帧之间（实时读数这类小更新的间隙），所以步骤拆开做：最重的解绑单独一步，其余两步很轻。
 * - 应用退到后台、锁屏（Activity 的 onStop，[install]）时立即全部做完。
 * - 新的相机会话、AR、手电要用相机前（[CameraArbiter.releasePending]）立即全部做完，进程里同一时刻仍然只有一方占着摄像头。
 *
 * 日志和 [CameraSession] 用同一个标签 `CameraSession`，各步耗时由会话自己打。
 */
internal object CameraReleaseQueue {
    private const val TAG = "CameraSession"

    /** 页面离开组合以后最多再等多久（毫秒）就不再等主线程空闲。 */
    const val MAX_DELAY_MILLIS = 600L

    /** 一份分几步做的释放。 */
    interface Job {
        /** 一共几步。 */
        val steps: Int

        /**
         * 做第 [step] 步（从 0 数，按顺序来）。[why] 说明为什么是现在：`idle`（转场都走完、主线程空闲）、
         * `deadline`（等满了）、`open`（有新会话要用相机）、`stop`（应用退到后台）。
         */
        fun run(step: Int, why: String)
    }

    private val plan = ReleasePlan<Job>(MAX_DELAY_MILLIS)
    private val handler by lazy { Handler(Looper.getMainLooper()) }

    /** 空闲回调挂在主线程的消息队列上。 */
    private var idleQueued = false

    /** 正在空闲回调里：这时不能自己摘掉回调，由回调的返回值决定留不留。 */
    private var inIdle = false

    private val onIdle = MessageQueue.IdleHandler {
        inIdle = true
        try {
            pump(idle = true)
        } finally {
            inIdle = false
        }
        // 还有待执行的就留着，下一次空闲再来
        idleQueued
    }

    private val onDeadline = Runnable { pump(idle = false) }

    /** 做完一步后，主线程要是一直空着就不会再有空闲回调：投一条消息把下一次空闲叫醒。 */
    private val wake = Runnable { schedule() }

    /** 在 Activity 里调一次：Activity 进入 onStop（退后台、锁屏）时把排着的释放立即做完。 */
    fun install(owner: LifecycleOwner) {
        owner.lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP) flush(ReleaseSignals(now(), hostStopped = true), "stop")
            },
        )
    }

    /** 页面开始离开：记下，还不做（离开可能被打断）。 */
    fun hold(job: Job) {
        plan.hold(job, job.steps)
        CameraArbiter.releaseQueued(!plan.isEmpty)
    }

    /** 页面离开了组合：开始等转场走完、主线程空闲。 */
    fun arm(job: Job) {
        plan.arm(job, job.steps, now())
        schedule()
    }

    /** 页面又回来了：还没开始做的撤回，返回 true；已经开始做了（相机已经放掉）返回 false。 */
    fun cancel(job: Job): Boolean {
        val withdrawn = plan.cancel(job)
        schedule()
        return withdrawn
    }

    /** 马上要用相机：排着的释放全部当场做完。只在主线程调用。 */
    fun flushForOpening() {
        flush(ReleaseSignals(now(), sessionOpening = true), "open")
    }

    private fun flush(signals: ReleaseSignals, why: String) {
        if (plan.isEmpty) return
        plan.next(signals).forEach { execute(it, why) }
        schedule()
    }

    private fun pump(idle: Boolean) {
        val transitions = PageTransitionCount.running
        val steps = plan.next(ReleaseSignals(now(), transitionsRunning = transitions, mainIdle = idle))
        val why = if (idle && transitions == 0) "idle" else "deadline"
        steps.forEach { execute(it, why) }
        if (steps.isNotEmpty() && plan.releasing) handler.post(wake)
        schedule()
    }

    private fun execute(step: ReleaseStep<Job>, why: String) {
        try {
            step.job.run(step.index, why)
        } catch (e: RuntimeException) {
            // 一步出错不影响后面的步骤和别的会话
            Log.w(TAG, "延后释放第 ${step.index} 步出错", e)
        }
    }

    /** 按排程挂上空闲回调和最晚时刻的消息；没有待执行的就都撤掉。 */
    private fun schedule() {
        JankTracking.cameraReleasing(this, plan.releasing)
        CameraArbiter.releaseQueued(!plan.isEmpty)
        handler.removeCallbacks(onDeadline)
        val queue = Looper.getMainLooper().queue
        val deadline = plan.deadline()
        if (deadline == null) {
            if (idleQueued && !inIdle) queue.removeIdleHandler(onIdle)
            idleQueued = false
            return
        }
        handler.postAtTime(onDeadline, deadline)
        if (!idleQueued) {
            queue.addIdleHandler(onIdle)
            idleQueued = true
        }
    }

    /** 和 [Handler.postAtTime] 同一个时钟。 */
    private fun now(): Long = SystemClock.uptimeMillis()
}
