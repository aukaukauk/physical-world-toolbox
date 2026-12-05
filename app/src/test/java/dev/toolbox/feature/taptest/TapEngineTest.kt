package dev.toolbox.feature.taptest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** 敲击听诊引擎：合成的敲击声一帧帧喂进去，看截取、作废、校准期、断档、没有信号、重放的帧。 */
class TapEngineTest {

    /** 背景噪声：均匀分布、标准差约 [sigma]。 */
    private fun noise(seconds: Double, rate: Int, sigma: Double = 0.001, seed: Int = 7): FloatArray {
        val r = Random(seed)
        val half = sigma * 1.732
        return FloatArray((seconds * rate).toInt()) { (r.nextDouble(-half, half)).toFloat() }
    }

    /** 在 [atSeconds] 处加一下敲击：[hz] 的衰减正弦（时间常数 [tau] 秒）。 */
    private fun FloatArray.tap(atSeconds: Double, rate: Int, amplitude: Double = 0.3, hz: Double = 1284.0, tau: Double = 0.03): FloatArray {
        val at = (atSeconds * rate).toInt()
        for (n in 0 until size - at) {
            val t = n.toDouble() / rate
            if (t > 12 * tau) break
            this[at + n] = (this[at + n] + amplitude * sin(2 * PI * hz * t) * exp(-t / tau)).toFloat()
        }
        return this
    }

    /** 一帧帧喂进去（每帧 20 ms）。[gapAfterFrame] 之后的帧时间戳整体晚 2 s（麦克风断过）。 */
    private fun TapEngine.feed(signal: FloatArray, rate: Int, gapAfterFrame: Int = -1): List<TapSnapshot> {
        val frame = rate / 50
        val out = ArrayList<TapSnapshot>()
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

    private fun assertOneTap(rate: Int) {
        val snapshots = TapEngine().feed(noise(2.0, rate).tap(1.0, rate), rate)
        val results = snapshots.mapNotNull { it.result }
        assertEquals(1, results.size)
        val r = results.single()
        assertEquals(1284.0, r.dominantHz, 3.0)
        assertEquals(2.303 * 0.03, r.decay20Seconds!!, 0.008)
        assertTrue(snapshots.none { it.notice != null })
        // 截取中 → 出结果的那一帧回到等待
        assertTrue(snapshots.any { it.phase == TapPhase.CAPTURING })
        val at = snapshots.indexOfFirst { it.result != null }
        assertEquals(TapPhase.ARMED, snapshots[at].phase)
        assertEquals(TapPhase.ARMED, snapshots.last().phase)
        // 截取不到 1.5 s 就结束（余音落下去了）
        assertTrue(snapshots.count { it.phase == TapPhase.CAPTURING } < 30)
    }

    @Test
    fun `one tap gives exactly one result at 48 kHz`() = assertOneTap(48_000)

    @Test
    fun `one tap gives exactly one result at 44_1 kHz`() = assertOneTap(44_100)

    @Test
    fun `two taps far apart give two results`() {
        val rate = 48_000
        val snapshots = TapEngine().feed(noise(3.0, rate).tap(0.8, rate).tap(2.0, rate, hz = 700.0), rate)
        val results = snapshots.mapNotNull { it.result }
        assertEquals(2, results.size)
        assertEquals(1284.0, results[0].dominantHz, 3.0)
        assertEquals(700.0, results[1].dominantHz, 3.0)
    }

    @Test
    fun `a second tap during the capture voids it as overlap`() {
        val rate = 48_000
        val snapshots = TapEngine().feed(noise(2.5, rate).tap(1.0, rate).tap(1.1, rate), rate)
        assertTrue(snapshots.none { it.result != null })
        val overlap = snapshots.filter { it.notice == TapNotice.OVERLAP }
        assertEquals(1, overlap.size)
        assertEquals(TapPhase.ARMED, overlap.single().phase)
    }

    @Test
    fun `a tap after an overlap is taken again`() {
        val rate = 48_000
        val signal = noise(3.5, rate).tap(1.0, rate).tap(1.1, rate).tap(2.5, rate, hz = 900.0)
        val results = TapEngine().feed(signal, rate).mapNotNull { it.result }
        assertEquals(1, results.size)
        assertEquals(900.0, results.single().dominantHz, 3.0)
    }

    @Test
    fun `a tap during calibration is not taken`() {
        val rate = 48_000
        val snapshots = TapEngine().feed(noise(2.0, rate).tap(0.1, rate).tap(1.0, rate, hz = 900.0), rate)
        val results = snapshots.mapNotNull { it.result }
        assertEquals(1, results.size)
        assertEquals(900.0, results.single().dominantHz, 3.0)
        assertTrue(snapshots.take(10).all { it.phase == TapPhase.CALIBRATING })
    }

    @Test
    fun `a gap during the capture voids it`() {
        val rate = 48_000
        // 第 52 帧之后（1.04 s）断开：1.0 s 那一下正在截取
        val snapshots = TapEngine().feed(noise(2.0, rate).tap(1.0, rate), rate, gapAfterFrame = 52)
        assertTrue(snapshots.none { it.result != null })
        val voided = snapshots.filter { it.notice == TapNotice.INTERRUPTED }
        assertEquals(1, voided.size)
        assertEquals(TapPhase.CALIBRATING, voided.single().phase)
    }

    @Test
    fun `a gap while waiting is not a notice`() {
        val rate = 48_000
        val snapshots = TapEngine().feed(noise(2.0, rate).tap(1.5, rate), rate, gapAfterFrame = 30)
        assertTrue(snapshots.none { it.notice != null })
        assertEquals(1, snapshots.count { it.result != null })
    }

    @Test
    fun `all zero input reports no signal and no result`() {
        val rate = 48_000
        val snapshots = TapEngine().feed(FloatArray(rate * 2), rate)
        assertTrue(snapshots.last().noSignal)
        assertTrue(snapshots.all { it.result == null && it.phase == TapPhase.CALIBRATING })
    }

    @Test
    fun `level and trigger appear once the ambient is known`() {
        val rate = 48_000
        val snapshots = TapEngine().feed(noise(1.0, rate), rate)
        assertNull(snapshots.first().ambientDbfs)
        val last = snapshots.last()
        assertEquals(TapPhase.ARMED, last.phase)
        assertNotNull(last.ambientDbfs)
        assertNotNull(last.triggerDbfs)
        assertEquals(20f, last.triggerDbfs!! - last.ambientDbfs!!, 0.5f)
    }

    @Test
    fun `a frame not newer than the last one is dropped`() {
        val engine = TapEngine()
        val frame = noise(0.02, 48_000)
        assertNotNull(engine.process(frame, 48_000, 1_000_000_000L))
        assertNull(engine.process(frame, 48_000, 1_000_000_000L))
        assertNull(engine.process(frame, 48_000, 999_000_000L))
    }
}
