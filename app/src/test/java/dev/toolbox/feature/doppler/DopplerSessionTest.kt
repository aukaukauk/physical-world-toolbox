package dev.toolbox.feature.doppler

import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.StopReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DopplerSessionTest {

    private val rate = 48_000
    private val still = 18_000.9

    /** 按 20 ms 一帧喂进去，时间戳连续（可以人为加一段断档）。 */
    private class Feed(val rate: Int) {
        val session = DopplerSession(18_000.0)
        val tone = ToneSource(rate)
        var nanos = 1_000_000_000L
        val trends = mutableListOf<DopplerTrend>()
        var last: DopplerReadout? = null

        fun play(seconds: Double, hz: Double, amplitude: Double = 0.1, rezero: Boolean = false, sampleRate: Int = rate) {
            val n = sampleRate / 50
            repeat(Math.round(seconds * 50).toInt()) { i ->
                val update = session.push(tone.next(n, hz, amplitude), sampleRate, nanos, rezero && i == 0)
                nanos += 20_000_000L
                last = update.readout
                update.trend?.let(trends::add)
            }
        }

        fun samples(values: FloatArray) {
            last = session.push(values, rate, nanos).readout
            nanos += 20_000_000L
        }
    }

    @Test
    fun `tracks, keeps the fastest both ways and draws the curve`() {
        val feed = Feed(rate)
        feed.play(2.0, still)
        assertEquals(DopplerPhase.TRACKING, feed.last!!.phase)
        feed.play(0.6, still + 52.41)
        feed.play(0.6, still - 26.2)
        val r = feed.last!!
        assertEquals(1.0, r.maxApproach!!, 0.06)
        assertEquals(-0.5, r.maxRecede!!, 0.06)
        assertEquals(-0.50, r.velocity!!, 0.02)
        assertEquals(-26.2, r.shiftHz!!, 0.5)
        // 频移不在格点上时峰会矮一点（Hann 窗半格处约 −1.4 dB）
        assertEquals(0.1, r.level!!, 0.02)
        // 曲线快照：时间只增不减，值是逐帧速度
        assertTrue(feed.trends.isNotEmpty())
        val t = feed.trends.last()
        for (k in 1 until t.size) assertTrue(t.times[k] > t.times[k - 1])
        assertEquals(-0.5, t.values.last().toDouble(), 0.03)
        assertTrue(t.values.any { it > 0.95f })
    }

    @Test
    fun `the curve breaks where the source was lost and where it was zeroed again`() {
        val feed = Feed(rate)
        feed.play(2.0, still)
        feed.play(0.5, still + 52.41)
        feed.play(1.0, still, amplitude = 0.0)
        assertEquals(DopplerPhase.LOST, feed.last!!.phase)
        feed.play(0.5, still - 26.2)
        assertEquals(DopplerPhase.TRACKING, feed.last!!.phase)
        // 声源丢了的那一秒没有测：靠近和离开两段之间断开，不连成一条斜线
        val lost = feed.session.snapshot()
        for (k in 1 until lost.size) assertTrue(lost.times[k] > lost.times[k - 1])
        val gap = lost.values.indices.single { lost.values[it].isNaN() }
        assertTrue(lost.values[gap - 1] > 0.5f)
        assertTrue(lost.values[gap + 1] < -0.3f)
        // 重新校零：之前的点按旧零点算，和之后的也断开
        feed.play(0.1, still - 26.2, rezero = true)
        feed.play(1.5, still)
        assertEquals(DopplerPhase.TRACKING, feed.last!!.phase)
        val rezeroed = feed.session.snapshot()
        val gaps = rezeroed.values.indices.filter { rezeroed.values[it].isNaN() }
        assertEquals(2, gaps.size)
        assertTrue(rezeroed.values[gaps[1] - 1] < -0.3f)
        assertEquals(0f, rezeroed.values[gaps[1] + 1], 0.05f)
    }

    @Test
    fun `a gap in the recording starts over but the curve time keeps going`() {
        val feed = Feed(rate)
        feed.play(2.0, still)
        val before = feed.session.snapshot()
        assertTrue(before.size > 0)
        feed.nanos += 1_000_000_000L
        feed.play(0.02, still)
        assertEquals(DopplerPhase.SEARCHING, feed.last!!.phase)
        assertNull(feed.last!!.velocity)
        feed.play(2.0, still)
        assertEquals(DopplerPhase.TRACKING, feed.last!!.phase)
        val after = feed.session.snapshot()
        for (k in 1 until after.size) assertTrue(after.times[k] > after.times[k - 1])
        assertTrue(after.times.last() > before.times.last())
        // 断档前后的曲线断开
        assertTrue(after.values[before.size].isNaN())
        assertEquals(1, after.values.count { it.isNaN() })
    }

    @Test
    fun `a sample rate change starts over`() {
        val feed = Feed(rate)
        feed.play(2.0, still)
        assertEquals(DopplerPhase.TRACKING, feed.last!!.phase)
        feed.play(0.02, still, sampleRate = 44_100)
        assertEquals(DopplerPhase.SEARCHING, feed.last!!.phase)
    }

    @Test
    fun `rezero clears the reading and the fastest values`() {
        val feed = Feed(rate)
        feed.play(2.0, still)
        feed.play(0.6, still + 52.41)
        assertNotNull(feed.last!!.maxApproach)
        feed.play(0.1, still + 52.41, rezero = true)
        val r = feed.last!!
        assertEquals(DopplerPhase.ZEROING, r.phase)
        assertNull(r.velocity)
        assertNull(r.maxApproach)
        assertNull(r.maxRecede)
    }

    @Test
    fun `digital silence is reported after half a second`() {
        val feed = Feed(rate)
        repeat(10) { feed.samples(FloatArray(960)) }
        assertFalse(feed.last!!.noSignal)
        repeat(20) { feed.samples(FloatArray(960)) }
        assertTrue(feed.last!!.noSignal)
        assertEquals(DopplerPhase.SEARCHING, feed.last!!.phase)
        feed.play(0.1, still)
        assertFalse(feed.last!!.noSignal)
    }

    @Test
    fun `clipping shows for at least half a second`() {
        val feed = Feed(rate)
        feed.play(0.2, still)
        assertFalse(feed.last!!.clipping)
        feed.samples(FloatArray(960) { if (it == 100) 1f else 0f })
        assertTrue(feed.last!!.clipping)
        feed.play(0.4, still)
        assertTrue(feed.last!!.clipping)
        feed.play(0.2, still)
        assertFalse(feed.last!!.clipping)
    }

    // ── 单机 ──

    /** 单机：本机载波加一条频率高 50 Hz 的回波，20 ms 一帧。 */
    private class ReflectFeed(val rate: Int = 48_000) {
        val session = DopplerSession(18_000.0, reflect = true)
        private val direct = ToneSource(rate, noise = 1e-4, seed = 5)
        private val echo = ToneSource(rate)
        var nanos = 1_000_000_000L
        val trends = mutableListOf<DopplerTrend>()
        val readouts = mutableListOf<DopplerReadout>()
        val last: DopplerReadout get() = readouts.last()

        fun play(seconds: Double, echoAmplitude: Double = 0.0, level: Double = 0.1, rezero: Boolean = false) {
            val n = rate / 50
            repeat(Math.round(seconds * 50).toInt()) { i ->
                val x = direct.next(n, 18_000.0, level)
                val e = echo.next(n, 18_050.0, echoAmplitude)
                for (k in x.indices) x[k] += e[k]
                val update = session.push(x, rate, nanos, rezero && i == 0)
                nanos += 20_000_000L
                readouts += update.readout
                update.trend?.let(trends::add)
            }
        }
    }

    @Test
    fun `reflect self-tests, zeroes and tracks an approaching hand`() {
        val feed = ReflectFeed()
        feed.play(0.1)
        assertEquals("第一帧谱出来之前是自检", DopplerPhase.SEARCHING, feed.last.phase)
        feed.play(2.9)
        assertEquals(DopplerPhase.TRACKING, feed.last.phase)
        assertEquals(GestureDirection.STILL, feed.last.direction)
        assertEquals(0.0, feed.last.velocity!!, 0.0)
        // 载波电平是本机直接传过来的那一路
        assertEquals(0.1, feed.last.level!!, 0.01)
        feed.play(0.5, echoAmplitude = 0.001)
        assertEquals(GestureDirection.APPROACH, feed.last.direction)
        assertEquals(0.477, feed.last.velocity!!, 0.06)
        // 回波刚出现的几帧谱被展宽，最快值可能偏出一两格
        assertTrue(feed.last.maxApproach!! in 0.4..0.7)
        assertNull(feed.last.maxRecede)
        feed.play(1.0)
        assertEquals(GestureDirection.STILL, feed.last.direction)
        assertEquals(0.0, feed.last.velocity!!, 0.0)
        // 曲线里没动的帧是 0，动的那一段是正的
        val t = feed.trends.last()
        assertTrue(t.values.any { it > 0.4f })
        assertEquals(0f, t.values.last(), 0f)
    }

    @Test
    fun `reflect says weak when the carrier does not come back`() {
        val feed = ReflectFeed()
        feed.play(1.5, level = 1e-4)
        assertEquals(DopplerPhase.WEAK, feed.last.phase)
        assertNull(feed.last.velocity)
        assertEquals(1e-4, feed.last.level!!, 3e-5)
        feed.play(2.5, level = 0.05)
        assertEquals(DopplerPhase.TRACKING, feed.last.phase)
    }

    @Test
    fun `reflect rezero goes back to the self-test`() {
        val feed = ReflectFeed()
        feed.play(3.0)
        feed.play(0.5, echoAmplitude = 0.001)
        assertNotNull(feed.last.maxApproach)
        feed.play(0.02, rezero = true)
        assertTrue(feed.last.phase == DopplerPhase.SEARCHING || feed.last.phase == DopplerPhase.ZEROING)
        assertNull(feed.last.velocity)
        assertNull(feed.last.direction)
        assertNull(feed.last.maxApproach)
        feed.play(2.0)
        assertEquals(DopplerPhase.TRACKING, feed.last.phase)
    }

    @Test
    fun `a carrier step that lands while re-zeroing never reads as a moving hand`() {
        val feed = ReflectFeed()
        feed.play(3.0)
        assertEquals(DopplerPhase.TRACKING, feed.last.phase)
        // 调电平、按音量键时先重新校零，变了的载波（−3 dB）稍后才录进来
        feed.play(0.1, rezero = true)
        val from = feed.readouts.size
        feed.play(3.0, level = 0.0708)
        feed.readouts.drop(from).forEach { r ->
            assertTrue("${r.direction}", r.direction == null || r.direction == GestureDirection.STILL)
            assertTrue("${r.velocity}", r.velocity == null || r.velocity == 0.0)
        }
        assertNull(feed.last.maxApproach)
        assertNull(feed.last.maxRecede)
        assertEquals(DopplerPhase.TRACKING, feed.last.phase)
    }

    @Test
    fun `reflect keeps the clipping warning for a second`() {
        val feed = ReflectFeed()
        feed.play(0.2)
        feed.session.push(FloatArray(960) { if (it == 100) 1f else 0f }, 48_000, feed.nanos).readout.let { assertTrue(it.clipping) }
        feed.nanos += 20_000_000L
        feed.play(0.9)
        assertTrue(feed.last.clipping)
        feed.play(0.2)
        assertFalse(feed.last.clipping)
    }

    // ── 发声那一路停了 ──

    @Test
    fun `the user stopping the sound needs no reason and no second stop`() {
        assertNull(outputStopped(reflecting = true, lastStop = StopReason.REQUESTED))
        assertNull(outputStopped(reflecting = false, lastStop = StopReason.REQUESTED))
        // 没放过、或还在放
        assertNull(outputStopped(reflecting = true, lastStop = null))
        assertNull(outputStopped(reflecting = false, lastStop = null))
    }

    @Test
    fun `a sound that stops on its own stops the reflect run and is explained`() {
        for (reason in StopReason.entries - StopReason.REQUESTED) {
            assertEquals(OutputStopAction(stopMeasuring = true, reason = reason), outputStopped(reflecting = true, lastStop = reason))
            // 当声源、双机：只说明原因，听的那一路不受影响
            assertEquals(OutputStopAction(stopMeasuring = false, reason = reason), outputStopped(reflecting = false, lastStop = reason))
        }
    }

    // ── 单机调了电平或媒体音量 ──

    @Test
    fun `stepping the level while the single-phone run plays re-zeroes`() {
        val db = AudioLevel.DEFAULT_DB
        assertTrue(levelStepRezeroes(reflecting = true, beforeDb = db, afterDb = AudioLevel.stepDb(db, up = true)))
        assertTrue(levelStepRezeroes(reflecting = true, beforeDb = db, afterDb = AudioLevel.stepDb(db, up = false)))
    }

    @Test
    fun `a level step at the limit or off the single-phone run does not re-zero`() {
        // 顶在上下限：步进不动，载波没变
        val max = AudioLevel.MAX_DB
        val min = AudioLevel.MIN_DB
        assertFalse(levelStepRezeroes(reflecting = true, beforeDb = max, afterDb = AudioLevel.stepDb(max, up = true)))
        assertFalse(levelStepRezeroes(reflecting = true, beforeDb = min, afterDb = AudioLevel.stepDb(min, up = false)))
        // 当声源、双机，或单机没在测：没有要校零的测量
        val db = AudioLevel.DEFAULT_DB
        assertFalse(levelStepRezeroes(reflecting = false, beforeDb = db, afterDb = AudioLevel.stepDb(db, up = true)))
    }

    @Test
    fun `a media volume change re-zeroes once`() {
        val watch = VolumeWatch(start = 7)
        assertFalse(watch.changed(7))
        assertTrue(watch.changed(8))
        assertFalse(watch.changed(8))
        assertFalse(watch.changed(8))
        assertTrue(watch.changed(6))
        assertFalse(watch.changed(6))
    }

    @Test
    fun `an unreadable media volume is not a change`() {
        val watch = VolumeWatch(start = 7)
        assertFalse(watch.changed(null))
        assertFalse(watch.changed(7))
        assertFalse(watch.changed(null))
        assertTrue(watch.changed(5))
        // 开始时就读不到：第一次读到的当起点
        val late = VolumeWatch(start = null)
        assertFalse(late.changed(null))
        assertFalse(late.changed(4))
        assertTrue(late.changed(5))
    }
}
