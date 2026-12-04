package dev.toolbox.ui.haptics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArrivalDetectorTest {

    private val ms = 1_000_000L

    /** 按毫秒喂一串（inside, beyond），返回报出的时刻。 */
    private fun ArrivalDetector.run(vararg steps: Triple<Long, Boolean, Boolean>): List<Long> =
        steps.filter { (t, inside, beyond) -> update(inside, beyond, t * ms) }.map { it.first }

    private fun inside(t: Long) = Triple(t, true, false)
    private fun between(t: Long) = Triple(t, false, false)
    private fun outside(t: Long) = Triple(t, false, true)

    @Test
    fun alreadyInsideWhenOpenedDoesNotFire() {
        val d = ArrivalDetector()
        assertEquals(emptyList<Long>(), d.run(inside(0), inside(100), inside(5_000)))
    }

    @Test
    fun noReadingDoesNotArm() {
        val d = ArrivalDetector()
        assertEquals(emptyList<Long>(), d.run(between(0), inside(100)))
    }

    @Test
    fun firesOnceWhenEnteringFromOutside() {
        val d = ArrivalDetector()
        assertEquals(listOf(100L), d.run(outside(0), inside(100), inside(200), inside(3_000)))
    }

    @Test
    fun jitterBetweenThresholdsDoesNotRefire() {
        val d = ArrivalDetector()
        val fired = d.run(
            outside(0), inside(100),
            // 在进入和离开阈值之间来回抖，很久也不再振
            between(2_000), inside(2_100), between(2_200), inside(2_300), between(4_000), inside(6_000),
        )
        assertEquals(listOf(100L), fired)
    }

    @Test
    fun leavingAndComingBackFiresAgainAfterInterval() {
        val d = ArrivalDetector()
        assertEquals(listOf(100L, 3_000L), d.run(outside(0), inside(100), outside(2_000), inside(3_000)))
    }

    @Test
    fun comingBackBeforeMinIntervalIsDroppedNotDelayed() {
        val d = ArrivalDetector()
        // 0.6 s 后离开、0.8 s 回来：间隔没到，作废；之后一直在里面也不补
        assertEquals(listOf(100L), d.run(outside(0), inside(100), outside(700), inside(900), inside(2_000), inside(5_000)))
        // 再离开、再回来就正常报
        assertTrue(d.update(inside = false, beyondExit = true, nowNanos = 6_000 * ms).not())
        assertTrue(d.update(inside = true, beyondExit = false, nowNanos = 6_100 * ms))
    }

    @Test
    fun motorKickRightAfterFiringCannotRearm() {
        // 报出后 0.4 s 里马达把读数踢出离开阈值又回来：不算离开，不会循环
        val d = ArrivalDetector(minIntervalNanos = 0L)
        assertEquals(listOf(100L), d.run(outside(0), inside(100), outside(130), inside(200), outside(300), inside(400)))
        // 屏蔽期过了以后真的离开再回来照常报
        assertEquals(listOf(1_000L), d.run(outside(600), inside(1_000)))
    }

    @Test
    fun signedOffsetUsesEnterAndExit() {
        val d = ArrivalDetector(minIntervalNanos = 0L, holdoffNanos = 0L)
        assertFalse(d.update(10f, enter = 0.5f, exit = 5f, nowNanos = 0))
        assertFalse(d.update(3f, 0.5f, 5f, 1 * ms))
        assertTrue(d.update(0.2f, 0.5f, 5f, 2 * ms))
        // 在 0.5–5 之间晃不上膛
        assertFalse(d.update(4f, 0.5f, 5f, 3 * ms))
        assertFalse(d.update(-0.1f, 0.5f, 5f, 4 * ms))
        // 负方向离开也算
        assertFalse(d.update(-6f, 0.5f, 5f, 5 * ms))
        assertTrue(d.update(-0.3f, 0.5f, 5f, 6 * ms))
    }

    @Test
    fun nullOffsetNeitherFiresNorArms() {
        val d = ArrivalDetector(minIntervalNanos = 0L, holdoffNanos = 0L)
        assertFalse(d.update(null, 0.5f, 5f, 0))
        assertFalse(d.update(0f, 0.5f, 5f, 1 * ms))
    }

    @Test
    fun crossingTheTargetInOneStepCounts() {
        val d = ArrivalDetector(minIntervalNanos = 0L, holdoffNanos = 0L, crossWindow = 10f)
        assertFalse(d.update(-6f, 0.5f, 1f, 0))
        // 一帧从 −6° 跳到 +4°：穿过了目标
        assertTrue(d.update(4f, 0.5f, 1f, 1 * ms))
    }

    @Test
    fun signFlipFarFromTargetIsNotACrossing() {
        // 量角器在 45° 附近换了最近的目标：偏差从 +44.9 跳到 −44.9，不算穿过
        val d = ArrivalDetector(minIntervalNanos = 0L, holdoffNanos = 0L, crossWindow = 10f)
        assertFalse(d.update(44.9f, 0.05f, 1f, 0))
        assertFalse(d.update(-44.9f, 0.05f, 1f, 1 * ms))
    }

    @Test
    fun crossingIgnoredWithoutWindow() {
        val d = ArrivalDetector(minIntervalNanos = 0L, holdoffNanos = 0L)
        assertFalse(d.update(-6f, 0.5f, 1f, 0))
        assertFalse(d.update(4f, 0.5f, 1f, 1 * ms))
    }
}
