package dev.toolbox.feature.elevator

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RideDetectorTest {

    private val base = 1_000_000_000_000L

    private fun nanos(seconds: Double): Long = base + (seconds * 1e9).toLong()

    /** 依次喂进去，记下每个事件和它发生的时刻（秒）。 */
    private fun run(detector: RideDetector, t: DoubleArray, a: DoubleArray): List<Pair<RideEvent, Double>> {
        val events = ArrayList<Pair<RideEvent, Double>>()
        for (i in t.indices) detector.update(nanos(t[i]), a[i])?.let { events += it to t[i] }
        return events
    }

    @Test
    fun `a real ride starts, reverses and ends`() {
        val ride = SyntheticRide(pre = 3.0, post = 4.0)
        val (t, a) = ride.sample(tremor = 0.2, noise = 0.07)
        val detector = RideDetector()
        val events = run(detector, t, a)
        assertEquals(listOf(RideEvent.STARTED, RideEvent.REVERSED, RideEvent.ENDED), events.map { it.first })
        assertEquals(1, detector.sign)
        val holdStart = (detector.holdStartNanos!! - base) / 1e9
        assertTrue("起点 $holdStart", abs(holdStart - ride.startSeconds) < 0.5)
        val end = (detector.endNanos!! - base) / 1e9
        assertTrue("终点 $end", end > ride.stopSeconds && end - ride.stopSeconds < 1.5)
        assertEquals(RidePhase.ENDED, detector.phase)
        val duration = detector.durationSeconds!!
        assertFalse(ElevatorMath.isVetoed(duration, 30.0))
    }

    @Test
    fun `a ride down has a negative sign`() {
        val (t, a) = SyntheticRide(pre = 3.0, post = 4.0, sign = -1).sample(tremor = 0.1, noise = 0.05)
        val detector = RideDetector()
        assertEquals(listOf(RideEvent.STARTED, RideEvent.REVERSED, RideEvent.ENDED), run(detector, t, a).map { it.first })
        assertEquals(-1, detector.sign)
    }

    @Test
    fun `cruising without a reverse segment never ends`() {
        val ride = SyntheticRide(pre = 3.0, post = 4.0)
        val (t, a) = ride.sample(tremor = 0.2, noise = 0.07)
        // 只给到匀速段末尾（减速开始之前），再匀速 60 秒
        val cut = t.indexOfFirst { it > ride.stopSeconds - 2 * (ride.vmax / ride.accel + 0.5) }
        val detector = RideDetector()
        val events = run(detector, t.copyOf(cut), a.copyOf(cut)).toMutableList()
        val last = t[cut - 1]
        for (i in 1..3600) {
            val ti = last + i / 60.0
            detector.update(nanos(ti), 0.0)?.let { events += it to ti }
        }
        assertEquals(listOf(RideEvent.STARTED), events.map { it.first })
        assertEquals(RidePhase.CRUISE, detector.phase)
    }

    @Test
    fun `a bump while cruising does not end the ride`() {
        val ride = SyntheticRide(pre = 3.0, post = 4.0)
        val bumpAt = ride.startSeconds + 8.0
        val (t, clean) = ride.sample(tremor = 0.2, noise = 0.07)
        val a = DoubleArray(clean.size) { if (t[it] >= bumpAt && t[it] < bumpAt + 0.5) clean[it] - 0.4 else clean[it] }
        val detector = RideDetector()
        val events = run(detector, t, a)
        val ended = events.filter { it.first == RideEvent.ENDED }
        assertEquals(1, ended.size)
        assertTrue("结束在 ${ended[0].second}", ended[0].second > ride.stopSeconds)
        assertEquals(RideEvent.STARTED, events.first().first)
    }

    @Test
    fun `lifting the phone once ends quickly and is vetoed`() {
        val rate = 60.0
        val t = DoubleArray((5 * rate).toInt()) { it / rate }
        val a = DoubleArray(t.size) {
            when {
                t[it] < 1.0 -> 0.0
                t[it] < 1.5 -> 0.8
                t[it] < 2.0 -> -0.8
                else -> 0.0
            }
        }
        val detector = RideDetector()
        val events = run(detector, t, a)
        assertEquals(listOf(RideEvent.STARTED, RideEvent.REVERSED, RideEvent.ENDED), events.map { it.first })
        val duration = detector.durationSeconds!!
        // 只靠用时就该否决：高度给一个够大的值，高度那一条不起作用
        assertTrue("用时 $duration", duration < ElevatorMath.MIN_RIDE_SECONDS)
        assertTrue("用时 $duration", ElevatorMath.isVetoed(duration, 30.0))
    }

    @Test
    fun `a ride that never stops times out`() {
        val detector = RideDetector()
        val events = ArrayList<RideEvent>()
        var ti = 0.0
        while (ti < 200.0) {
            val a = if (ti in 1.0..3.0) 0.8 else 0.0
            detector.update(nanos(ti), a)?.let { events += it }
            ti += 1 / 60.0
        }
        assertEquals(listOf(RideEvent.STARTED, RideEvent.TIMEOUT), events)
        val hold = detector.holdStartNanos!!
        val end = detector.endNanos!!
        assertTrue(end - hold > RideDetector.MAX_RIDE_NANOS)
        assertTrue(end - hold < RideDetector.MAX_RIDE_NANOS + 100_000_000L)
    }

    @Test
    fun `time going backwards resets`() {
        val detector = RideDetector()
        var ti = 0.0
        while (ti < 2.0) {
            detector.update(nanos(ti), if (ti > 1.0) 0.8 else 0.0)
            ti += 1 / 60.0
        }
        assertEquals(RidePhase.FIRST, detector.phase)
        assertEquals(RideEvent.RESET, detector.update(nanos(1.5), 0.8))
        assertEquals(RidePhase.ARMED, detector.phase)
        assertEquals(0, detector.sign)
    }

    @Test
    fun `finishing by hand only works after the start`() {
        val detector = RideDetector()
        assertFalse(detector.finishNow(nanos(0.5)))
        var ti = 0.0
        while (ti < 3.0) {
            detector.update(nanos(ti), if (ti > 1.0) 0.8 else 0.0)
            ti += 1 / 60.0
        }
        assertTrue(detector.finishNow(nanos(3.0)))
        assertEquals(RidePhase.ENDED, detector.phase)
        assertNotNull(detector.durationSeconds)
        assertEquals(3.0 - (detector.holdStartNanos!! - base) / 1e9, detector.durationSeconds!!, 1e-6)
    }
}
