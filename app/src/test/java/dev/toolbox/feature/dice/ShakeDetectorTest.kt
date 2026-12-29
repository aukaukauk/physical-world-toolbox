package dev.toolbox.feature.dice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class ShakeDetectorTest {

    /** 一条合成读数：时间戳（纳秒）和三轴（m/s²）。 */
    private data class Sample(val t: Long, val x: Float, val y: Float, val z: Float)

    private data class Timed(val seconds: Double, val event: ShakeEvent)

    /**
     * 60 Hz 采样 [durationS] 秒，从 [startS] 秒开始；[f] 按秒给出加在 [axis] 上的额外加速度（m/s²），
     * 重力一直在 z 轴上。时间戳从一个不为 0 的起点开始，和真实传感器一样。
     */
    private fun signal(startS: Double, durationS: Double, axis: Char = 'z', f: (Double) -> Double): List<Sample> {
        val count = (durationS * RATE_HZ).toInt()
        return (0 until count).map { i ->
            val s = startS + i.toDouble() / RATE_HZ
            val extra = f(s).toFloat()
            val g = ShakeDetector.G.toFloat()
            when (axis) {
                'x' -> Sample(t(s), extra, 0f, g)
                'y' -> Sample(t(s), 0f, extra, g)
                else -> Sample(t(s), 0f, 0f, g + extra)
            }
        }
    }

    private fun still(startS: Double, durationS: Double) = signal(startS, durationS) { 0.0 }

    /** 频率 [hz]、幅度 [amp] 的正弦摇动。 */
    private fun shake(startS: Double, durationS: Double, hz: Double = 4.0, amp: Double = 15.0, axis: Char = 'z') =
        signal(startS, durationS, axis) { s -> amp * sin(2 * PI * hz * (s - startS)) }

    /** 除了 [ShakeEvent.Knock] 以外的事件。 */
    private fun run(samples: List<Sample>, detector: ShakeDetector = ShakeDetector()): List<Timed> =
        all(samples, detector).filter { it.event !is ShakeEvent.Knock }

    private fun all(samples: List<Sample>, detector: ShakeDetector = ShakeDetector()): List<Timed> =
        samples.mapNotNull { s -> detector.add(s.t, s.x, s.y, s.z)?.let { Timed((s.t - T0) / 1e9, it) } }

    @Test
    fun `holding still for ten seconds gives nothing`() {
        assertEquals(emptyList<Timed>(), run(still(0.0, 10.0)))
    }

    @Test
    fun `a one second shake starts once and ends once`() {
        val events = run(still(0.0, 1.0) + shake(1.0, 1.0) + still(2.0, 2.0))
        assertEquals(events.toString(), 2, events.size)
        assertEquals(ShakeEvent.Started, events[0].event)
        assertTrue(events.toString(), events[0].seconds in 1.3..1.8)
        val ended = events[1].event as ShakeEvent.Ended
        assertTrue(ended.toString(), ended.intensity > ShakeDetector.SHAKE_ON)
        assertTrue(events.toString(), events[1].seconds in 2.0..2.8)
    }

    @Test
    fun `the dice knock twice per swing back and forth, while shaking only`() {
        for (axis in listOf('x', 'z')) {
            val events = all(still(0.0, 1.0) + shake(1.0, 2.0, amp = 25.0, axis = axis) + still(3.0, 2.0))
            val start = events.first { it.event == ShakeEvent.Started }.seconds
            val end = events.first { it.event is ShakeEvent.Ended }.seconds
            val knocks = events.filter { it.event is ShakeEvent.Knock }
            // 4 Hz 来回，每秒 8 下
            assertEquals("$axis", (3.0 - start) * 8, knocks.size.toDouble(), 2.0)
            assertTrue(knocks.all { it.seconds in start..end })
            assertTrue(knocks.zipWithNext { a, b -> b.seconds - a.seconds }.all { it >= 0.08 })
        }
    }

    @Test
    fun `a harder shake knocks harder and the motor alone knocks nothing`() {
        fun hard(amp: Double) = all(shake(0.0, 2.0, amp = amp)).map { it.event }.filterIsInstance<ShakeEvent.Knock>().count { it.hard }
        assertEquals(0, hard(9.0))
        assertTrue(hard(25.0) > 4)
        // 摇完那一刻手停了，只剩马达 2 m/s² 的抖动：不再撞，摇动也照常结束
        val tail = all(shake(0.0, 1.0) + signal(1.0, 1.5) { s -> 2.0 * sin(2 * PI * 23 * s) })
        assertTrue(tail.none { it.event is ShakeEvent.Knock && it.seconds > 1.1 })
        assertTrue(tail.any { it.event is ShakeEvent.Ended })
    }

    @Test
    fun `a sideways shake also counts`() {
        // 横着摇时 |a| 偏离 g 的量比顺着重力摇小得多，同样 ±15 只到开始线附近；±20（约 2 g）够了
        val events = run(still(0.0, 1.0) + shake(1.0, 1.0, amp = 20.0, axis = 'x') + still(2.0, 2.0))
        assertEquals(events.toString(), listOf(ShakeEvent.Started::class, ShakeEvent.Ended::class), events.map { it.event::class })
    }

    @Test
    fun `a single knock is not a shake`() {
        val knock = signal(1.0, 0.1) { 20.0 }
        assertEquals(emptyList<Timed>(), run(still(0.0, 1.0) + knock + still(1.1, 3.0)))
    }

    @Test
    fun `walking is not a shake`() {
        assertEquals(emptyList<Timed>(), run(shake(0.0, 10.0, hz = 2.0, amp = 3.0)))
        assertEquals(emptyList<Timed>(), run(shake(0.0, 10.0, hz = 2.0, amp = 3.0, axis = 'x')))
    }

    @Test
    fun `an endless shake is ended at ten seconds and not restarted until it stops`() {
        val detector = ShakeDetector()
        val events = run(shake(0.0, 12.0), detector)
        assertEquals(events.toString(), 2, events.size)
        assertEquals(ShakeEvent.Started, events[0].event)
        assertTrue(events[1].event is ShakeEvent.Ended)
        val shakeLength = events[1].seconds - events[0].seconds
        assertEquals(10.0, shakeLength, 2.0 / RATE_HZ)
        assertFalse(detector.isShaking)
        // 停下来以后再摇，又能认了
        val again = run(still(12.0, 1.0) + shake(13.0, 1.0) + still(14.0, 1.0), detector)
        assertEquals(again.toString(), listOf(ShakeEvent.Started::class, ShakeEvent.Ended::class), again.map { it.event::class })
    }

    @Test
    fun `a shake inside the quiet time is ignored and one after it counts`() {
        var quietUntil = t(3.0)
        val detector = ShakeDetector { quietUntil }
        assertEquals(emptyList<Timed>(), run(still(0.0, 1.0) + shake(1.0, 1.0) + still(2.0, 1.0), detector))
        val events = run(shake(3.0, 1.0) + still(4.0, 1.0), detector)
        assertEquals(events.toString(), listOf(ShakeEvent.Started::class, ShakeEvent.Ended::class), events.map { it.event::class })
        // 又进了屏蔽期：新的摇动不认
        quietUntil = t(100.0)
        assertEquals(emptyList<Timed>(), run(shake(5.0, 1.0) + still(6.0, 1.0), detector))
    }

    @Test
    fun `the quiet time does not cut off a shake already under way`() {
        var quietUntil = Long.MIN_VALUE
        val detector = ShakeDetector { quietUntil }
        val started = run(still(0.0, 1.0) + shake(1.0, 0.6), detector)
        assertEquals(listOf(ShakeEvent.Started), started.map { it.event })
        quietUntil = t(100.0)
        val rest = run(shake(1.6, 0.4) + still(2.0, 1.0), detector)
        assertEquals(rest.toString(), listOf(ShakeEvent.Ended::class), rest.map { it.event::class })
    }

    @Test
    fun `a gap in the middle of a shake cancels it`() {
        val detector = ShakeDetector()
        val first = run(still(0.0, 0.5) + shake(0.5, 1.0), detector)
        assertEquals(listOf(ShakeEvent.Started), first.map { it.event })
        val after = run(still(3.0, 1.0), detector)
        assertEquals(listOf(ShakeEvent.Cancelled), after.map { it.event })
        assertFalse(detector.isShaking)
    }

    @Test
    fun `time going backwards cancels a shake and a repeated reading is skipped`() {
        val detector = ShakeDetector()
        val samples = still(0.0, 0.5) + shake(0.5, 1.0)
        run(samples, detector)
        assertTrue(detector.isShaking)
        val last = samples.last()
        // 同一时间戳原样再来一条：跳过，不影响
        assertEquals(null, detector.add(last.t, last.x, last.y, last.z))
        assertTrue(detector.isShaking)
        assertEquals(ShakeEvent.Cancelled, detector.add(last.t - 1_000_000L, 0f, 0f, ShakeDetector.G.toFloat()))
    }

    @Test
    fun `a gap while idle is silent`() {
        val detector = ShakeDetector()
        assertEquals(emptyList<Timed>(), run(still(0.0, 1.0) + still(5.0, 1.0), detector))
    }

    @Test
    fun `the strength reported grows with the shake`() {
        fun intensity(amp: Double): Float {
            val events = run(still(0.0, 1.0) + shake(1.0, 1.5, amp = amp) + still(2.5, 1.0))
            return (events.last().event as ShakeEvent.Ended).intensity
        }
        val soft = intensity(10.0)
        val hard = intensity(25.0)
        assertTrue("$soft < $hard", soft < hard)
    }

    private companion object {
        const val RATE_HZ = 60
        const val T0 = 1_234_567_890_000L

        fun t(seconds: Double): Long = T0 + (seconds * 1e9).toLong()
    }
}
