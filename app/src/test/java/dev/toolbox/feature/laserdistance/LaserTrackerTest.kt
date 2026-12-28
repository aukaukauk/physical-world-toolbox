package dev.toolbox.feature.laserdistance

import dev.toolbox.core.catalog.TofSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
