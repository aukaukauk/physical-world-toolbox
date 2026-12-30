package dev.toolbox.feature.actimer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.random.Random

/** 声学秒表：已知间隔的合成咔嗒声喂进去，看计时、防抖、阈值、中断。 */
class AcousticTimerEngineTest {

    private val rate = 48_000
    private val frame = 960

    /** 背景噪声：均匀分布、标准差约 [sigma]。 */
    private fun noise(seconds: Double, sigma: Double = 0.001, seed: Int = 7): FloatArray {
        val r = Random(seed)
        val half = sigma * 1.732
        return FloatArray((seconds * rate).toInt()) { (r.nextDouble(-half, half)).toFloat() }
    }

    /**
     * 在 [at] 个采样处加一声：2 kHz 的衰减正弦（时间常数 [tau] 秒），可以带一段房间混响（RT60 = [rt60] 的衰减噪声）。
     * 正弦从 0 相位起，第一个采样就开始有声音。
     */
    private fun FloatArray.clap(at: Int, amplitude: Double, tau: Double = 0.004, rt60: Double = 0.0, seed: Int = 3): FloatArray {
        val r = Random(seed)
        val decayPerSecond = 3 * ln(10.0) / maxOf(rt60, 1e-9)
        for (n in 0 until size - at) {
            val t = n.toDouble() / rate
            var v = amplitude * sin(2 * PI * 2000 * t) * exp(-t / tau)
            if (rt60 > 0) v += amplitude * 0.3 * r.nextDouble(-1.0, 1.0) * exp(-decayPerSecond * t)
            if (t > 6 * tau && (rt60 == 0.0 || t > rt60)) break
            this[at + n] = (this[at + n] + v).toFloat()
        }
        return this
    }

    /** 一帧帧喂进去，时间戳带最多 [jitterNanos] 的随机延迟。返回每帧的结果。 */
    private fun AcousticTimerEngine.feed(
        signal: FloatArray,
        jitterNanos: Long = 0L,
        startNanos: Long = 1_000_000_000L,
        gapAfterFrame: Int = -1,
    ): List<TimerSnapshot> {
        val out = ArrayList<TimerSnapshot>()
        val r = Random(11)
        var last = 0L
        var k = 0
        var i = 0
        while (i + frame <= signal.size) {
            val gap = if (gapAfterFrame in 0 until k) 2_000_000_000L else 0L
            val ts = maxOf(last + 1, startNanos + (k + 1) * 20_000_000L + gap + if (jitterNanos > 0) r.nextLong(jitterNanos) else 0L)
            last = ts
            process(signal.copyOfRange(i, i + frame), rate, ts)?.let(out::add)
            i += frame
            k++
        }
        return out
    }

    private fun results(snapshots: List<TimerSnapshot>) = snapshots.flatMap { it.completed }

    @Test
    fun `two claps are timed from onset to onset by sample count`() {
        val first = 24_000 + 123
        val second = first + 61_632 // 1.284 s
        val signal = noise(3.0).clap(first, 0.5).clap(second, 0.2, tau = 0.003)
        val out = AcousticTimerEngine().feed(signal, jitterNanos = 15_000_000L)
        val r = results(out)
        assertEquals(1, r.size)
        assertEquals(1.284, r.single(), 0.0003)
        assertEquals(TimerPhase.STOPPED, out.last().phase)
        assertEquals(1.284, out.last().elapsedSeconds!!, 0.0003)
    }

    @Test
    fun `live elapsed grows while timing`() {
        val signal = noise(2.0).clap(24_000, 0.5)
        val out = AcousticTimerEngine().feed(signal)
        val timing = out.filter { it.phase == TimerPhase.TIMING }
        assertTrue(timing.size > 20)
        assertTrue(timing.zipWithNext().all { (a, b) -> b.elapsedSeconds!! > a.elapsedSeconds!! })
        // 最后一帧末尾在 2.0 s，第一声在 0.5 s
        assertEquals(1.5, timing.last().elapsedSeconds!!, 0.001)
    }

    @Test
    fun `the room's reverberation after a clap is not a second clap`() {
        val signal = noise(3.0).clap(24_000, 0.5, rt60 = 0.6)
        val out = AcousticTimerEngine().feed(signal)
        assertTrue(results(out).isEmpty())
        assertEquals(TimerPhase.TIMING, out.last().phase)
    }

    @Test
    fun `a sound below the threshold does not trigger`() {
        // 噪声标准差 0.001（−60 dBFS）；峰值 0.004 的轻响在 1 ms 窗口里只比环境声高约 8–9 dB
        val quiet = noise(2.0).clap(30_000, 0.004)
        assertEquals(TimerPhase.WAITING, AcousticTimerEngine { 20.0 }.feed(quiet).last().phase)
        // 阈值调到最低的 +6 dB，这一声就算数
        assertEquals(TimerPhase.TIMING, AcousticTimerEngine { 6.0 }.feed(quiet).last().phase)
    }

    @Test
    fun `several runs in a row each get their own result`() {
        val claps = listOf(20_000, 44_000, 70_000, 100_000)
        var signal = noise(3.0)
        claps.forEachIndexed { i, at -> signal = signal.clap(at, 0.3 + 0.1 * i, seed = i) }
        val r = results(AcousticTimerEngine().feed(signal))
        assertEquals(2, r.size)
        assertEquals(0.5, r[0], 0.0003)
        assertEquals(30_000 / 48_000.0, r[1], 0.0003)
    }

    @Test
    fun `continuous timing gives every interval between neighbouring claps`() {
        val claps = listOf(20_000, 44_000, 70_000, 100_000)
        var signal = noise(3.0)
        claps.forEachIndexed { i, at -> signal = signal.clap(at, 0.3 + 0.1 * i, seed = i) }
        val out = AcousticTimerEngine(mode = { TimerMode.CONTINUOUS }).feed(signal)
        val r = results(out)
        assertEquals(3, r.size)
        for (i in 0..2) assertEquals((claps[i + 1] - claps[i]) / 48_000.0, r[i], 0.0003)
        // 最后一声以后接着走
        assertEquals(TimerPhase.TIMING, out.last().phase)
        assertEquals((signal.size - claps.last()) / 48_000.0, out.last().elapsedSeconds!!, 0.001)
    }

    @Test
    fun `the track shows the claps and marks the time between them`() {
        val signal = noise(3.0).clap(48_000, 0.5).clap(96_000, 0.5)
        val track = AcousticTimerEngine().feed(signal).last().track
        val bars = SoundTrackRecorder.BARS
        assertEquals(1f, track.filled, 0.6f)
        // 一条 0.08 s，末尾是 3 s
        fun barAt(seconds: Double) = bars - 1 - ((3.0 - seconds) / SoundTrackRecorder.BAR_SECONDS).toInt()
        val loud = track.levels.indices.filter { track.levels[it] > 20f }
        assertTrue(loud.any { it in barAt(1.0) - 1..barAt(1.0) + 1 })
        assertTrue(loud.any { it in barAt(2.0) - 1..barAt(2.0) + 1 })
        val timed = track.timed.indices.filter { track.timed[it] }
        assertEquals((timed.first()..timed.last()).toList(), timed)
        assertTrue(timed.first() in loud && timed.last() in loud)
        assertEquals(1.0, timed.size * SoundTrackRecorder.BAR_SECONDS, 0.17)
    }

    @Test
    fun `nothing triggers while the ambient level is still being learned`() {
        val signal = noise(1.5).clap(4_800, 0.5).clap(48_000, 0.5)
        val out = AcousticTimerEngine().feed(signal)
        assertEquals(TimerPhase.CALIBRATING, out.first().phase)
        // 0.1 s 处那一声还在听环境声的时候，不算；1 s 处那一声开始计时
        assertEquals(TimerPhase.TIMING, out.last().phase)
        assertEquals(0.5, out.last().elapsedSeconds!!, 0.001)
    }

    @Test
    fun `a gap in the stream while timing voids the run`() {
        val signal = noise(3.0).clap(24_000, 0.5).clap(96_000, 0.5)
        // 第一声在第 25 帧，第 60 帧之后断了 2 秒
        val out = AcousticTimerEngine().feed(signal, gapAfterFrame = 60)
        assertTrue(out.any { it.notice == TimerNotice.INTERRUPTED })
        assertTrue(results(out).isEmpty())
        // 断了以后重新听环境声，然后第二声被当成新的第一声
        assertEquals(TimerPhase.TIMING, out.last().phase)
    }

    @Test
    fun `digital silence is reported and never triggers`() {
        val out = AcousticTimerEngine().feed(FloatArray(rate * 2))
        assertTrue(out.last().noSignal)
        // 全是 0 的块不算听过环境声
        assertEquals(TimerPhase.CALIBRATING, out.last().phase)
        assertNull(out.last().elapsedSeconds)
        assertFalse(out.first().noSignal)
    }

    @Test
    fun `a stream that starts with zeros and then has only quantisation noise never triggers`() {
        // 模拟器的麦克风就是这样：之前环境声从开头那段 0 起步、往上跟得慢，触发线一直压在噪声下面，不停地误触发
        for (threshold in listOf(ClapDetector.MIN_THRESHOLD_DB, ClapDetector.DEFAULT_THRESHOLD_DB)) {
            val out = AcousticTimerEngine { threshold }.feed(emulatorLikeMic(rate * 6))
            assertTrue("阈值 $threshold", out.all { it.phase == TimerPhase.CALIBRATING || it.phase == TimerPhase.WAITING })
            assertEquals(TimerPhase.WAITING, out.last().phase)
            assertTrue(results(out).isEmpty())
            assertFalse(out.last().noSignal)
            assertEquals(-77f, out.last().ambientDbfs!!, 4f)
        }
        // 同样的底噪上，两声还是照常计时
        val signal = emulatorLikeMic(rate * 3).clap(48_000, 0.5).clap(48_000 + 36_000, 0.5)
        val timed = results(AcousticTimerEngine().feed(signal))
        assertEquals(1, timed.size)
        assertEquals(0.75, timed.single(), 0.001)
    }

    @Test
    fun `level meter values appear once calibrated`() {
        val out = AcousticTimerEngine { 20.0 }.feed(noise(1.0))
        assertNull(out.first().ambientDbfs)
        val last = out.last()
        assertNotNull(last.ambientDbfs)
        val ambient = last.ambientDbfs!!
        assertEquals(-60f, ambient, 1.5f)
        assertEquals(20f, last.triggerDbfs!! - ambient, 0.01f)
        val level = last.levelDbfs!!
        assertTrue(level > ambient - 10f && level < ambient + 10f)
    }

    @Test
    fun `digital silence after calibration has no level and leaves the ambient estimate alone`() {
        // 听够环境声之后麦克风被系统关掉：电平没有读数（不是「比环境声低几十 dB」），
        // 环境声和触发线保留（滤波器的余响不算数），麦克风回来时同样的底噪不触发
        val engine = AcousticTimerEngine { 20.0 }
        val muted = engine.feed(noise(1.0) + FloatArray(rate))
        val last = muted.last()
        assertNull(last.levelDbfs)
        assertEquals(-60f, last.ambientDbfs!!, 1.5f)
        assertEquals(20f, last.triggerDbfs!! - last.ambientDbfs, 0.01f)
        assertEquals(TimerPhase.WAITING, last.phase)

        // 接着上一段的时间戳往下排（100 帧 × 20 ms），采样是连续的
        val back = engine.feed(noise(1.0, seed = 9), startNanos = 3_000_000_000L)
        assertTrue(back.all { it.phase == TimerPhase.WAITING })
        assertNotNull(back.last().levelDbfs)
        assertEquals(-60f, back.last().ambientDbfs!!, 1.5f)
    }
}
