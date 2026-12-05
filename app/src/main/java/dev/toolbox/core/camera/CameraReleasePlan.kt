package dev.toolbox.core.camera

/** 延后释放里的一步：[job] 的第 [index] 步（从 0 数）。 */
internal data class ReleaseStep<J : Any>(val job: J, val index: Int)

/**
 * 被唤醒时的情况。
 *
 * @param nowMillis 现在（和 [ReleasePlan.arm] 用同一个时钟）。
 * @param transitionsRunning 正在转场的页面数（打开、收起、横滑还没走完的）。
 * @param mainIdle 主线程空闲（消息队列里暂时没有要处理的消息）。
 * @param sessionOpening 有新的相机会话（或手电、AR）马上要用相机。
 * @param hostStopped 应用退到后台、锁屏（Activity 进入 onStop）。
 */
internal data class ReleaseSignals(
    val nowMillis: Long,
    val transitionsRunning: Int = 0,
    val mainIdle: Boolean = false,
    val sessionOpening: Boolean = false,
    val hostStopped: Boolean = false,
)

/**
 * 相机延后释放的排程（纯逻辑，有单元测试）：哪些会话在等着释放、现在该做哪一步。主线程上的 [CameraReleaseQueue]
 * 每次被唤醒（主线程空闲、到了最晚时刻、要立即清空）时调 [next]，照着返回的步骤做。
 *
 * 一份释放分几步（解绑 → 销毁会话的生命周期 → 关分析线程池），每份有三种状态：
 * - **预备**（[hold]）：页面开始离开，相机还开着，只是静默了。自己不会执行：离开可能被打断、页面又回来（[cancel]）。
 * - **待执行**（[arm]）：页面已经离开组合，从这一刻起计时。所有转场都走完并且主线程空闲时一次做一步，
 *   步骤之间让出主线程；等满 [maxDelayMillis] 还没做完就不再等空闲，每次唤醒做一步（主线程一直有动画时也不会无限拖着）。
 * - **立即清空**：有新会话要用相机，或者应用退到后台：预备的、待执行的全部按顺序当场做完，
 *   保证不会两个会话抢同一个摄像头，退后台时相机立即放开。
 *
 * 返回的步骤视为已经做了（排程先往前走，再交给调用方执行），所以同一步不会给出两次。
 */
internal class ReleasePlan<J : Any>(val maxDelayMillis: Long) {

    private class Entry<J : Any>(val job: J, val steps: Int) {
        /** 待执行的起点；预备中为 null。 */
        var armedAt: Long? = null

        /** 已经给出去的步数。 */
        var done = 0
    }

    private val entries = ArrayList<Entry<J>>()

    /** 什么都没有（预备的也没有）。 */
    val isEmpty: Boolean get() = entries.isEmpty()

    /** 有页面已经离开、还没做完的释放（「相机释放中」）。预备中的不算。 */
    val releasing: Boolean get() = entries.any { it.armedAt != null }

    /** 页面开始离开：记下这份释放，还不做。已经记过的不重复记。 */
    fun hold(job: J, steps: Int) {
        if (find(job) == null && steps > 0) entries += Entry(job, steps)
    }

    /** 页面离开了组合：从 [nowMillis] 起开始等。没预备过的直接加进来；已经在等的不重新计时。 */
    fun arm(job: J, steps: Int, nowMillis: Long) {
        val entry = find(job) ?: Entry(job, steps).also { if (steps > 0) entries += it }
        if (entry.armedAt == null) entry.armedAt = nowMillis
    }

    /**
     * 会话又回来了（离开被打断）：还没开始做的撤掉，返回 true，相机接着用。
     * 已经开始做（被立即清空做过第一步）或者根本不在排程里时返回 false：相机已经不在这个会话手里，要用就重新打开。
     */
    fun cancel(job: J): Boolean {
        val entry = find(job) ?: return false
        if (entry.done > 0) return false
        entries.remove(entry)
        return true
    }

    /** 现在该做的步骤：空表示接着等；平时最多一步；要立即清空时是剩下的全部。 */
    fun next(signals: ReleaseSignals): List<ReleaseStep<J>> {
        if (signals.sessionOpening || signals.hostStopped) return drain()
        val calm = signals.transitionsRunning <= 0 && signals.mainIdle
        val entry = entries.firstOrNull { e ->
            val armedAt = e.armedAt ?: return@firstOrNull false
            calm || signals.nowMillis - armedAt >= maxDelayMillis
        } ?: return emptyList()
        return listOf(advance(entry))
    }

    /** 最早一份待执行的释放不再等空闲的时刻；没有待执行的为 null。 */
    fun deadline(): Long? = entries.mapNotNull { it.armedAt }.minOrNull()?.plus(maxDelayMillis)

    private fun drain(): List<ReleaseStep<J>> {
        val all = ArrayList<ReleaseStep<J>>()
        for (e in entries) {
            for (i in e.done until e.steps) all += ReleaseStep(e.job, i)
        }
        entries.clear()
        return all
    }

    private fun advance(entry: Entry<J>): ReleaseStep<J> {
        val step = ReleaseStep(entry.job, entry.done)
        entry.done++
        if (entry.done >= entry.steps) entries.remove(entry)
        return step
    }

    private fun find(job: J): Entry<J>? = entries.firstOrNull { it.job === job }
}
