package dev.toolbox.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 相机延后释放的排程：离开页面以后什么时候解绑。不能在转场中间做（那正是要躲开的卡顿），
 * 也不能一直拖着（隐私指示灯、别的会话要用摄像头）。
 */
class CameraReleasePlanTest {

    private class Job(val name: String) {
        override fun toString() = name
    }

    private val a = Job("a")
    private val b = Job("b")

    private fun plan() = ReleasePlan<Job>(maxDelayMillis = MAX)

    private fun calm(now: Long) = ReleaseSignals(now, transitionsRunning = 0, mainIdle = true)

    private fun busy(now: Long, transitions: Int = 1) = ReleaseSignals(now, transitionsRunning = transitions, mainIdle = false)

    private fun steps(vararg s: Pair<Job, Int>) = s.map { (job, i) -> ReleaseStep(job, i) }

    // ── 转场中不做 ──

    @Test
    fun `nothing runs while a page transition is still going`() {
        val p = plan()
        p.arm(a, STEPS, nowMillis = 0)
        // 主线程在两帧之间空闲也不行：转场还没走完
        assertTrue(p.next(ReleaseSignals(10, transitionsRunning = 1, mainIdle = true)).isEmpty())
        assertTrue(p.next(busy(100, transitions = 2)).isEmpty())
        assertTrue(p.releasing)
    }

    @Test
    fun `nothing runs when transitions ended but the main thread is busy`() {
        val p = plan()
        p.arm(a, STEPS, nowMillis = 0)
        assertTrue(p.next(ReleaseSignals(50, transitionsRunning = 0, mainIdle = false)).isEmpty())
    }

    @Test
    fun `a held release never runs on its own`() {
        // 页面还在离开（还在组合里）：空闲也好、等多久也好，都不自己执行
        val p = plan()
        p.hold(a, STEPS)
        assertTrue(p.next(calm(0)).isEmpty())
        assertTrue(p.next(calm(MAX * 10)).isEmpty())
        assertFalse(p.releasing)
        assertNull(p.deadline())
    }

    // ── 空闲后一步一步做 ──

    @Test
    fun `once calm it runs one step per wake-up in order`() {
        val p = plan()
        p.hold(a, STEPS)
        p.arm(a, STEPS, nowMillis = 0)
        assertTrue(p.next(busy(20)).isEmpty())
        assertEquals(steps(a to 0), p.next(calm(30)))
        // 步骤之间让出主线程：每次唤醒只给一步
        assertEquals(steps(a to 1), p.next(calm(40)))
        assertEquals(steps(a to 2), p.next(calm(50)))
        assertTrue(p.next(calm(60)).isEmpty())
        assertTrue(p.isEmpty)
        assertFalse(p.releasing)
    }

    @Test
    fun `a step already given out is not given again`() {
        val p = plan()
        p.arm(a, STEPS, nowMillis = 0)
        assertEquals(steps(a to 0), p.next(calm(10)))
        // 转场又开始了（点进了另一页）：剩下的步骤接着等
        assertTrue(p.next(busy(20)).isEmpty())
        assertEquals(steps(a to 1), p.next(calm(30)))
    }

    @Test
    fun `several releases run first come first served`() {
        val p = plan()
        p.arm(a, 2, nowMillis = 0)
        p.arm(b, 2, nowMillis = 5)
        val order = generateSequence { p.next(calm(10)).singleOrNull() }.toList()
        assertEquals(steps(a to 0, a to 1, b to 0, b to 1), order)
    }

    @Test
    fun `arming twice does not restart the clock`() {
        val p = plan()
        p.arm(a, STEPS, nowMillis = 0)
        p.arm(a, STEPS, nowMillis = 400)
        assertEquals(MAX, p.deadline())
    }

    // ── 超时强制执行 ──

    @Test
    fun `after the longest wait it stops waiting for a calm main thread`() {
        val p = plan()
        p.arm(a, STEPS, nowMillis = 100)
        assertEquals(100 + MAX, p.deadline())
        assertTrue(p.next(busy(100 + MAX - 1)).isEmpty())
        // 首页一直有东西在动、主线程不空闲：等满了照样做，仍然一次一步
        assertEquals(steps(a to 0), p.next(busy(100 + MAX)))
        assertEquals(steps(a to 1), p.next(busy(100 + MAX + 16)))
        assertEquals(steps(a to 2), p.next(busy(100 + MAX + 32)))
        assertTrue(p.isEmpty)
    }

    @Test
    fun `the longest wait keeps the privacy light delay short`() {
        // 隐私指示灯最多比当场解绑晚约 1 秒熄灭；超时也不能短到总在转场里强制执行（收起转场约 0.3–0.5 秒）
        assertTrue(CameraReleaseQueue.MAX_DELAY_MILLIS in 500L..800L)
    }

    @Test
    fun `the deadline follows the oldest armed release`() {
        val p = plan()
        p.hold(b, STEPS)
        p.arm(a, STEPS, nowMillis = 30)
        assertEquals(30 + MAX, p.deadline())
        p.arm(b, STEPS, nowMillis = 200)
        assertEquals(30 + MAX, p.deadline())
    }

    // ── 新会话打开前同步清空 ──

    @Test
    fun `a session about to open gets everything released first`() {
        val p = plan()
        p.arm(a, STEPS, nowMillis = 0)
        assertEquals(steps(a to 0), p.next(calm(10)))
        // 另一页还在离开（只预备了），也一起放掉：不会两个会话抢同一个摄像头
        p.hold(b, STEPS)
        val all = p.next(ReleaseSignals(20, transitionsRunning = 1, mainIdle = false, sessionOpening = true))
        assertEquals(steps(a to 1, a to 2, b to 0, b to 1, b to 2), all)
        assertTrue(p.isEmpty)
        assertNull(p.deadline())
    }

    @Test
    fun `opening with nothing queued does nothing`() {
        assertTrue(plan().next(ReleaseSignals(0, sessionOpening = true)).isEmpty())
    }

    // ── 宿主停止时立即清空 ──

    @Test
    fun `going to the background releases everything at once`() {
        val p = plan()
        p.arm(a, STEPS, nowMillis = 0)
        p.hold(b, STEPS)
        val all = p.next(ReleaseSignals(5, transitionsRunning = 1, mainIdle = false, hostStopped = true))
        assertEquals(steps(a to 0, a to 1, a to 2, b to 0, b to 1, b to 2), all)
        assertTrue(p.isEmpty)
        assertFalse(p.releasing)
    }

    // ── 离开被打断：会话又回来了 ──

    @Test
    fun `an interrupted leave withdraws the release`() {
        val p = plan()
        p.hold(a, STEPS)
        assertTrue(p.cancel(a))
        assertTrue(p.isEmpty)
        // 撤回以后什么时候都不会再做它
        assertTrue(p.next(calm(MAX * 2)).isEmpty())
        assertTrue(p.next(ReleaseSignals(MAX * 2, sessionOpening = true)).isEmpty())
    }

    @Test
    fun `a release that has started cannot be withdrawn and finishes`() {
        val p = plan()
        p.arm(a, STEPS, nowMillis = 0)
        assertEquals(steps(a to 0), p.next(calm(10)))
        // 已经解绑：撤不回，会话要用相机就得重新打开；剩下的步骤照做
        assertFalse(p.cancel(a))
        assertEquals(steps(a to 1), p.next(calm(20)))
        assertEquals(steps(a to 2), p.next(calm(30)))
    }

    @Test
    fun `withdrawing an unknown or finished release is harmless`() {
        val p = plan()
        assertFalse(p.cancel(a))
        p.hold(a, STEPS)
        p.next(ReleaseSignals(0, hostStopped = true))
        // 被当场放掉以后页面才回来：返回 false，会话据此重新打开
        assertFalse(p.cancel(a))
    }

    @Test
    fun `withdrawing one release leaves the others alone`() {
        val p = plan()
        p.hold(a, STEPS)
        p.arm(b, STEPS, nowMillis = 0)
        assertTrue(p.cancel(a))
        assertEquals(steps(b to 0), p.next(calm(10)))
    }

    private companion object {
        const val STEPS = 3
        const val MAX = 600L
    }
}
