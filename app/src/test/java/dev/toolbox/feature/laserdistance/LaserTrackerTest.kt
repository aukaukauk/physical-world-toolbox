package dev.toolbox.feature.laserdistance

import dev.toolbox.core.catalog.TofSample
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LaserTrackerTest {
    private val tracker = LaserTracker()
    private var now = 1_000_000_000L

    private fun feed(mm: Float, sigma: Float = 0.7f): Float? {
        now += 37_000_000L
        return tracker.accept(TofSample(mm, sigma), now)
    }

    @Test
    fun shortestNeedsTwoReadingsInARow() {
        assertEquals(1000f, feed(1000f))
        assertNull(tracker.shortestMm)
        feed(1002f)
        assertEquals(1002f, tracker.shortestMm)
        // 孤零零一条偏短的不算
        feed(400f)
        feed(1001f)
        assertEquals(1001f, tracker.shortestMm)
        feed(900f)
        feed(905f)
        assertEquals(905f, tracker.shortestMm)
    }

    @Test
    fun unreliableReadingBreaksThePair() {
        feed(500f)
        assertNull(feed(496f, sigma = 9.6f))
        feed(498f)
        assertNull(tracker.shortestMm)
    }

    @Test
    fun holdingFreezesShortest() {
        feed(1000f)
        feed(1000f)
        tracker.paused = true
        feed(50f)
        feed(50f)
        assertEquals(1000f, tracker.shortestMm)
        // 解除的那一刻不和锁定期间的读数配对
        tracker.paused = false
        feed(60f)
        assertEquals(1000f, tracker.shortestMm)
        feed(60f)
        assertEquals(60f, tracker.shortestMm)
    }

    @Test
    fun resetStartsOver() {
        feed(300f)
        feed(300f)
        tracker.resetShortest()
        assertNull(tracker.shortestMm)
        feed(800f)
        assertNull(tracker.shortestMm)
        feed(801f)
        assertEquals(801f, tracker.shortestMm)
    }

    @Test
    fun shortestDoesNotCombineIsolatedSamplesAcrossSilence() {
        feed(300f)
        now += 1_000_000_000L
        feed(400f)
        assertNull(tracker.shortestMm)
        feed(420f)
        assertEquals(420f, tracker.shortestMm)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun expiryWakesOnLossAndThenSleepsUntilTheNextReading() = runTest {
        val here = { currentTime * 1_000_000L }
        val events = mutableListOf<LaserSignal>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            tracker.expiry(here).collect { events.add(tracker.signal(here())) }
        }
        tracker.accept(TofSample(845f, .7f), here())
        advanceTimeBy(350)
        tracker.accept(null, here())
        advanceTimeBy(150)
        assertEquals(LaserSignal.OK, tracker.signal(here()))
        advanceTimeBy(10)
        assertEquals(LaserSignal.LOST, events.last())
        advanceTimeBy(360)
        assertEquals(LaserSignal.WAITING, events.last())
        val count = events.size
        advanceTimeBy(10_000)
        assertEquals(count, events.size)
        repeat(40) {
            tracker.accept(TofSample(895f, .6f), here())
            advanceTimeBy(37)
        }
        assertEquals(count, events.size)
        advanceTimeBy(500)
        assertTrue(events.size > count)
        assertEquals(LaserSignal.WAITING, events.last())
    }

    @Test
    fun signalBridgesShortGapsOnly() {
        assertEquals(LaserSignal.WAITING, tracker.signal(now))
        feed(2000f, sigma = 2f)
        repeat(9) { feed(500f, sigma = 9f) }
        assertEquals("实测最长的一段中断", LaserSignal.OK, tracker.signal(now))
        repeat(6) { feed(500f, sigma = 9f) }
        assertEquals(LaserSignal.LOST, tracker.signal(now))
        feed(2000f, sigma = 2f)
        assertEquals(LaserSignal.OK, tracker.signal(now))
        // 传感器停了（切到后台再回来）：不拿旧读数当现在的
        assertEquals(LaserSignal.WAITING, tracker.signal(now + 5_000_000_000L))
    }

    @Test
    fun unparsableReadingsCountAsLost() {
        now += 37_000_000L
        assertNull(tracker.accept(null, now))
        assertEquals(LaserSignal.LOST, tracker.signal(now))
    }

    @Test
    fun reopenedSensorWaitsForAReliableReading() {
        feed(500f)
        val reopened = now + 10_000_000_000L
        now = reopened
        assertTrue("锁定前的读数不算", tracker.awaitingAfter(reopened, now))
        feed(480f, sigma = 9f)
        assertTrue("不可信的不算", tracker.awaitingAfter(reopened, now))
        feed(500f)
        assertFalse(tracker.awaitingAfter(reopened, now))
    }

    @Test
    fun reopenedSensorIsNotWaitedForForever() {
        assertTrue(tracker.awaitingAfter(now, now + 400_000_000L))
        assertFalse(tracker.awaitingAfter(now, now + 600_000_000L))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun releasedHoldIsDroppedEvenWithoutReadings() = runTest {
        class Held(val releasedAt: Long? = null)
        val hold = MutableStateFlow<Held?>(null)
        val seen = mutableListOf<Held?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            hold.droppedAfterRelease({ currentTime * 1_000_000L }) { it.releasedAt }.toList(seen)
        }
        val held = Held()
        hold.value = held
        advanceTimeBy(60_000)
        assertEquals("锁定着多久都留着", listOf(null, held), seen)

        val released = Held(releasedAt = currentTime * 1_000_000L)
        hold.value = released
        advanceTimeBy(500)
        assertEquals(released, seen.last())
        advanceTimeBy(1)
        assertNull(seen.last())

        // 等的时候又锁定：这次的不会被上一次的计时丢掉
        hold.value = Held(releasedAt = currentTime * 1_000_000L)
        advanceTimeBy(300)
        val again = Held()
        hold.value = again
        advanceTimeBy(60_000)
        assertEquals(again, seen.last())
    }

    @Test
    fun smootherReportsUntrustedReadingsToo() {
        fun raw(mm: Float, sigma: Float) = floatArrayOf(mm, 0f, mm - 1f, mm + 1f, 0f, sigma)
        val smoother = LaserSmoother(tracker)
        assertNull(smoother.update(raw(500f, sigma = 9f), now).at(now))
        assertEquals(LaserSignal.LOST, tracker.signal(now))
        now += 37_000_000L
        assertEquals(500f, smoother.update(raw(500f, sigma = 0.7f), now).at(now)!!, 1e-3f)
        assertEquals(LaserSignal.OK, tracker.signal(now))
        // 不可信的那条不进滤波器
        now += 37_000_000L
        val after = smoother.update(raw(120f, sigma = 9f), now)
        assertEquals(500f, after.at(now)!!, 1e-3f)
        assertTrue(after.isSettled(now))
    }
}
