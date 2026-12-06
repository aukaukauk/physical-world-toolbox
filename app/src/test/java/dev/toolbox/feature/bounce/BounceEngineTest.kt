package dev.toolbox.feature.bounce

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** 弹跳球引擎：合成的落地声喂进去，看数完、作废、只听到一声、没有信号、重放的帧。 */
class BounceEngineTest {

    /** 背景噪声：均匀分布、标准差约 [sigma]。 */
    private fun noise(seconds: Double, rate: Int, sigma: Double = 0.001, seed: Int = 7): FloatArray {
        val r = Random(seed)
        val half = sigma * 1.732
        return FloatArray((seconds * rate).toInt()) { (r.nextDouble(-half, half)).toFloat() }
    }

    /** 在 [atSeconds] 处加一声：2 kHz 的衰减正弦（时间常数 [tau] 秒），从 0 相位起。 */
    private fun FloatArray.clap(atSeconds: Double, rate: Int, amplitude: Double, tau: Double = 0.004): FloatArray {
        val at = (atSeconds * rate).toInt()
        for (n in 0 until size - at) {
            val t = n.toDouble() / rate
            if (t > 6 * tau) break
            this[at + n] = (this[at + n] + amplitude * sin(2 * PI * 2000 * t) * exp(-t / tau)).toFloat()
        }
        return this
    }

    /** 一帧帧喂进去（每帧 20 ms）。[gapAfterFrame] 之后的帧时间戳整体晚 2 s（麦克风断过）。 */
    private fun BounceEngine.feed(signal: FloatArray, rate: Int, gapAfterFrame: Int = -1): List<BounceSnapshot> {
        val frame = rate / 50
        val out = ArrayList<BounceSnapshot>()
        var k = 0
        var i = 0
        while (i + frame <= signal.size) {
            val gap = if (gapAfterFrame in 0 until k) 2_000_000_000L else 0L
            val ts = 1_000_000_000L + (k + 1) * 20_000_000L + gap
            process(signal.copyOfRange(i, i + frame), rate, ts)?.let(out::add)
            i += frame
            k++
        }
        return out
    }

    /** 第一次落地在 [start]、第一段 [first] 秒、恢复系数 [e] 的 [count] 次落地时刻。 */
    private fun landings(start: Double = 0.6, first: Double = 0.6, e: Double = 0.75, count: Int = 6): DoubleArray {
        var t = start
        var flight = first
        return DoubleArray(count) { i ->
            if (i > 0) {
                t += flight
                flight *= e
            }
            t
        }
    }

    /** e = 0.75、第一段 0.6 s、6 次落地、幅度每次乘 0.8 的落地时刻。 */
    private val impacts: DoubleArray = landings()

    private fun bouncingSignal(rate: Int, seconds: Double = 3.2, times: DoubleArray = impacts): FloatArray {
        val s = noise(seconds, rate)
        var amplitude = 0.3
        for (t in times) {
            s.clap(t, rate, amplitude)
            amplitude *= 0.8
        }
        return s
    }

    /** 数完了，用上的正好是 [times] 这几次落地，恢复系数是 [e]，没有截短、没有去头。 */
    private fun assertResult(snapshots: List<BounceSnapshot>, times: DoubleArray, e: Double) {
        val last = snapshots.last()
        assertEquals(BouncePhase.DONE, last.phase)
        val r = last.result!!
        assertEquals(times.size, r.impactCount)
        assertEquals(e, r.restitution!!, 0.005)
        r.bounces.forEachIndexed { i, b ->
            val expected = times[i + 1] - times[i]
            assertTrue("第 ${i + 1} 段 ${b.flightSeconds} vs $expected", abs(b.flightSeconds - expected) < 0.0005)
        }
        assertFalse(r.truncated)
        assertFalse(r.droppedLeading)
    }

    private fun assertCounts(rate: Int) {
        val snapshots = BounceEngine().feed(bouncingSignal(rate), rate)
        val last = snapshots.last()
        assertEquals(BouncePhase.DONE, last.phase)
        val r = last.result!!
        assertEquals(6, r.impactCount)
        assertEquals(0.75, r.restitution!!, 0.005)
        r.bounces.forEachIndexed { i, b ->
            val expected = impacts[i + 1] - impacts[i]
            assertTrue("第 ${i + 1} 段 ${b.flightSeconds} vs $expected", abs(b.flightSeconds - expected) < 0.0005)
        }
        assertFalse(r.truncated)
        assertFalse(r.droppedLeading)
        // 数的过程中够三次落地就有临时值
        assertTrue(snapshots.any { it.phase == BouncePhase.TRACKING && it.impacts >= 3 && it.liveRestitution != null })
        assertTrue(snapshots.filter { it.phase == BouncePhase.TRACKING && it.impacts < 3 }.all { it.liveRestitution == null })
    }

    @Test
    fun `counts a synthetic bounce to the end at 48 kHz`() = assertCounts(48_000)

    @Test
    fun `counts a synthetic bounce to the end at 44_1 kHz`() = assertCounts(44_100)

    @Test
    fun `after done the engine returns the same snapshot`() {
        val rate = 48_000
        val engine = BounceEngine()
        val last = engine.feed(bouncingSignal(rate), rate).last()
        assertEquals(BouncePhase.DONE, last.phase)
        assertSame(last, engine.process(FloatArray(960), rate, 99_000_000_000L))
    }

    @Test
    fun `a clap during calibration is not counted`() {
        val rate = 48_000
        val signal = bouncingSignal(rate).clap(0.1, rate, 0.3)
        val snapshots = BounceEngine().feed(signal, rate)
        val r = snapshots.last().result!!
        assertEquals(6, r.impactCount)
        assertFalse(r.droppedLeading)
        assertTrue(snapshots.filter { it.phase == BouncePhase.TRACKING }.all { it.impacts <= 6 })
    }

    @Test
    fun `a second trigger right after the first landing does not end the round`() {
        val rate = 48_000
        val signal = bouncingSignal(rate).clap(impacts[0] + 0.06, rate, 0.2)
        assertResult(BounceEngine().feed(signal, rate), impacts, 0.75)
    }

    @Test
    fun `a release sound before the first landing is dropped`() {
        val rate = 48_000
        // 松手到第一次落地是第一段的一半除以 e：0.4 s
        val times = landings(start = 1.0)
        val signal = bouncingSignal(rate, seconds = 3.6, times = times).clap(1.0 - 0.4, rate, 0.1)
        assertResult(BounceEngine().feed(signal, rate), times, 0.75)
    }

    @Test
    fun `a sound long before the first landing does not hide the second landing`() {
        val rate = 48_000
        // e = 0.7、从 0.5 m 落下（第一段 0.447 s），第一次落地前 1.6 s 碰响了一下
        val times = landings(start = 2.2, first = 0.447, e = 0.7)
        val signal = bouncingSignal(rate, seconds = 4.0, times = times).clap(2.2 - 1.6, rate, 0.3)
        assertResult(BounceEngine().feed(signal, rate), times, 0.7)
    }

    @Test
    fun `a sound shortly before the first landing does not change the result`() {
        val rate = 48_000
        val times = landings(start = 1.0)
        for (before in doubleArrayOf(0.06, 0.25)) {
            val signal = bouncingSignal(rate, seconds = 3.6, times = times).clap(1.0 - before, rate, 0.1)
            assertResult(BounceEngine().feed(signal, rate), times, 0.75)
        }
    }

    @Test
    fun `a sound soon after the second landing does not change the result`() {
        val rate = 48_000
        // e = 0.8、从 1 m 落下（第一段 0.7225 s），第二次落地后 0.21 s 混进一声
        val times = landings(start = 0.6, first = 0.7225, e = 0.8, count = 8)
        val signal = bouncingSignal(rate, seconds = 4.2, times = times).clap(times[1] + 0.21, rate, 0.1)
        assertResult(BounceEngine().feed(signal, rate), times, 0.8)
    }

    @Test
    fun `all zero input reports no signal and no result`() {
        val rate = 48_000
        val snapshots = BounceEngine().feed(FloatArray(rate * 2), rate)
        assertTrue(snapshots.last().noSignal)
        assertTrue(snapshots.all { it.result == null && it.phase == BouncePhase.CALIBRATING })
    }

    @Test
    fun `a gap while counting voids the round`() {
        val rate = 48_000
        // 1.7 s 处断开：已经听到三次落地
        val snapshots = BounceEngine().feed(bouncingSignal(rate), rate, gapAfterFrame = 85)
        val voided = snapshots.filter { it.notice == BounceNotice.INTERRUPTED }
        assertEquals(1, voided.size)
        assertEquals(BouncePhase.CALIBRATING, voided.single().phase)
        assertTrue(snapshots.none { it.result?.impactCount == 6 })
    }

    @Test
    fun `a lone impact comes back as single`() {
        val rate = 48_000
        val signal = noise(4.0, rate).clap(0.6, rate, 0.3)
        val snapshots = BounceEngine().feed(signal, rate)
        val single = snapshots.filter { it.notice == BounceNotice.SINGLE }
        assertEquals(1, single.size)
        assertEquals(BouncePhase.WAITING, single.single().phase)
        assertTrue(snapshots.none { it.result != null })
        assertEquals(BouncePhase.WAITING, snapshots.last().phase)
    }

    @Test
    fun `an impact past the longest flight ends the lone one and starts a new round in the same frame`() {
        val rate = 48_000
        // 第二声在 3.10–3.12 s 这一帧里：3.10 s 的帧末检查还没过 2.5 s，第二声本身已经过了
        val signal = noise(4.0, rate).clap(0.61, rate, 0.3).clap(3.115, rate, 0.3)
        val snapshots = BounceEngine().feed(signal, rate)
        val single = snapshots.filter { it.notice == BounceNotice.SINGLE }
        assertEquals(1, single.size)
        assertEquals(BouncePhase.TRACKING, single.single().phase)
        assertEquals(1, single.single().impacts)
        assertTrue(snapshots.none { it.result != null })
        assertEquals(BouncePhase.TRACKING, snapshots.last().phase)
        assertEquals(1, snapshots.last().impacts)
    }

    @Test
    fun `a frame not newer than the last one is dropped`() {
        val engine = BounceEngine()
        val frame = noise(0.02, 48_000)
        assertNotNull(engine.process(frame, 48_000, 1_000_000_000L))
        assertNull(engine.process(frame, 48_000, 1_000_000_000L))
        assertNull(engine.process(frame, 48_000, 999_000_000L))
    }
}
