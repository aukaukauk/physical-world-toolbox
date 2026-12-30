package dev.toolbox.feature.scope

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** [ScopeAnalyzer]：一帧一帧喂进去，波形稳不稳、读数对不对、静音和断流怎么处理。 */
class ScopeAnalyzerTest {

    private val rate = 48_000
    private val frame = 960
    private val frameNanos = 20_000_000L

    private fun sine(hz: Double, seconds: Double, amplitude: Double = 0.4) =
        FloatArray((seconds * rate).toInt()) { (amplitude * sin(2 * PI * hz * it / rate)).toFloat() }

    private fun run(signal: FloatArray, analyzer: ScopeAnalyzer = ScopeAnalyzer(), startNanos: Long = 1_000_000_000L): List<ScopeFrame> {
        val out = ArrayList<ScopeFrame>()
        var i = 0
        var ts = startNanos
        while (i < signal.size) {
            val end = min(signal.size, i + frame)
            analyzer.process(signal.copyOfRange(i, end), rate, ts)?.let { out += it }
            ts += frameNanos
            i = end
        }
        return out
    }

    @Test
    fun `a steady tone gives a still waveform and correct readings`() {
        val out = run(sine(441.3, 1.0))
        // 5 ms / 格的时间窗 960 个采样：第二帧起就有波形
        assertNull(out[0].trace)
        assertTrue(out.drop(1).all { it.trace != null && it.triggered })
        val m = out.last().measurements!!
        assertEquals(441.3, m.frequencyHz!!, 441.3 * 1e-3)
        assertEquals(0.8f, m.peakToPeak, 0.005f)
        assertEquals(20 * log10(0.4 / sqrt(2.0)), m.rmsDbfs.toDouble(), 0.1)
        assertTrue(m.triggered)
        // 0.4 FS 的峰：每格 0.5 FS（0.2 × 2 × 0.9 = 0.36 放不下）
        assertEquals(0.5f, out.last().scale, 0f)
    }

    @Test
    fun `consecutive frames start at the same phase`() {
        // 1 ms / 格：每个点不到一个采样，纯插值，直接看触发点准不准
        val a = ScopeAnalyzer().apply { timebase = Timebase.MS_1 }
        val out = run(sine(441.3, 1.0), a)
        val traces = out.drop(10).map { it.trace!! }
        for (t in traces) {
            var worst = 0f
            for (k in 0 until t.size) worst = maxOf(worst, abs(t.max[k] - traces[0].max[k]))
            assertTrue("帧间波形差 $worst", worst < 0.01f)
        }
    }

    @Test
    fun `readings update about five times a second`() {
        val out = run(sine(1000.0, 1.0))
        val distinct = out.mapNotNull { it.measurements }.distinctBy { System.identityHashCode(it) }
        // 1 秒 50 帧，每 10 帧汇总一次（第一帧还没有波形）
        assertTrue("汇总了 ${distinct.size} 次", distinct.size in 4..5)
        assertNull(out[5].measurements)
    }

    @Test
    fun `digital silence clears the trace and then says no signal`() {
        val a = ScopeAnalyzer()
        run(sine(1000.0, 0.5), a, startNanos = 1_000_000_000L)
        val silent = run(FloatArray(rate), a, startNanos = 1_500_000_000L)
        assertTrue(silent.all { it.trace == null })
        assertFalse(silent[5].noSignal)
        assertTrue(silent.last().noSignal)
        assertNull(silent.last().measurements)
        // 声音回来：重新攒缓冲
        val back = run(sine(1000.0, 0.1), a, startNanos = 2_500_000_000L)
        assertFalse(back.last().noSignal)
        assertNotNull(back.last().trace)
    }

    @Test
    fun `timestamps that do not move forward are skipped and gaps restart the buffer`() {
        val a = ScopeAnalyzer()
        a.timebase = Timebase.MS_20
        val chunk = sine(1000.0, 0.02)
        // 80 ms 的窗口要 4 帧以上
        for (k in 0 until 5) a.process(chunk, rate, 1_000_000_000L + k * frameNanos)
        assertNotNull(a.process(chunk, rate, 1_100_000_000L)!!.trace)
        // 重新订阅时重放的旧帧
        assertNull(a.process(chunk, rate, 1_100_000_000L))
        assertNull(a.process(chunk, rate, 1_000_000_000L))
        // 断了 1 秒：缓冲清空，一帧不够 80 ms
        val afterGap = a.process(chunk, rate, 2_100_000_000L)!!
        assertNull(afterGap.trace)
    }

    @Test
    fun `changing the timebase keeps the last readings until new ones arrive`() {
        val a = ScopeAnalyzer()
        val out = run(sine(500.0, 0.5), a)
        val before = out.last().measurements!!
        a.timebase = Timebase.MS_1
        val next = a.process(sine(500.0, 0.02), rate, 1_000_000_000L + out.size * frameNanos)!!
        assertEquals(Timebase.MS_1, next.timebase)
        assertNotNull(next.trace)
        assertTrue(next.measurements === before)
    }

    @Test
    fun `capture returns the buffer in time order`() {
        val a = ScopeAnalyzer()
        assertNull(a.capture())
        // 0.3 秒的递增序列：缓冲只留最近 0.2 秒
        val ramp = FloatArray((0.3 * rate).toInt()) { (it + 1) * 1e-5f }
        run(ramp, a)
        val c = a.capture()!!
        assertEquals(rate, c.sampleRateHz)
        val size = (ScopeMath.BUFFER_SECONDS * rate).toInt()
        assertArrayEquals(ramp.copyOfRange(ramp.size - size, ramp.size), c.samples, 0f)
    }

    @Test
    fun `a frozen capture can be redrawn with another timebase`() {
        val a = ScopeAnalyzer()
        run(sine(441.3, 0.5), a)
        val c = a.capture()!!
        for (tb in Timebase.entries) {
            val f = ScopeAnalyzer.render(c, tb)!!
            assertEquals(tb, f.timebase)
            assertTrue(f.triggered)
            assertEquals(441.3, f.measurements!!.frequencyHz!!, 441.3 * 1e-3)
            assertEquals(0.5f, f.scale, 0f)
        }
        // 留下的采样不够时间窗时没有波形
        assertNull(ScopeAnalyzer.render(ScopeCapture(FloatArray(1000), rate), Timebase.MS_20))
    }

    /** 像说「啊」：基频 [hz]，700、1100 Hz 附近的泛音最强，音高慢慢滑、有颤动，音量有起伏，带一点噪声。 */
    private fun voice(hz: Double, seconds: Double): FloatArray {
        val random = kotlin.random.Random(5)
        val partials = (1 until (5000 / hz).toInt()).map { k ->
            fun near(center: Double, gain: Double) = gain / (1 + ((k * hz - center) / 90).let { it * it })
            near(700.0, 1.0) + near(1100.0, 0.6) + near(2500.0, 0.15) + 0.03 / k
        }
        var phase = 0.0
        return FloatArray((rate * seconds).toInt()) { i ->
            val t = i.toDouble() / rate
            phase += 2 * PI * hz * (1 + 0.01 * sin(2 * PI * 0.7 * t) + 0.008 * sin(2 * PI * 5.5 * t)) / rate
            var v = 0.0
            for ((k, a) in partials.withIndex()) v += a * sin((k + 1) * phase)
            (0.1 * v * (1 + 0.25 * sin(2 * PI * 3 * t)) + 0.005 * (random.nextDouble() - 0.5)).toFloat()
        }
    }

    @Test
    fun `voices and instruments get a frequency although their periods cannot be counted`() {
        for (hz in listOf(100.0, 120.0, 140.0)) {
            val x = voice(hz, 1.0)
            assertNull(ScopeMath.analyze(x, (ScopeMath.BUFFER_SECONDS * rate).toInt(), rate, Timebase.MS_5)!!.frequencyHz)
            val live = run(x).last().measurements!!.frequencyHz!!
            assertEquals(hz, live, hz * 0.03)
            val frozen = ScopeAnalyzer.render(ScopeCapture(x.copyOf((ScopeMath.BUFFER_SECONDS * rate).toInt()), rate), Timebase.MS_5)!!
            assertEquals(hz, frozen.measurements!!.frequencyHz!!, hz * 0.03)
        }
    }

    /** 正常说话：音高一秒里上下滑 15%，底噪比人声低 20 dB。 */
    private fun speech(hz: Double, seconds: Double): FloatArray {
        val random = java.util.Random(3)
        fun near(f: Double, center: Double, gain: Double) = gain / (1 + ((f - center) / 90).let { it * it })
        val partials = (1 until (4500 / hz).toInt()).map { k -> near(k * hz, 600.0, 1.0) + near(k * hz, 1100.0, 0.6) + 0.05 / k }
        val rms = sqrt(partials.sumOf { it * it } / 2)
        var phase = 0.0
        return FloatArray((rate * seconds).toInt()) { i ->
            phase += 2 * PI * hz * (1 + 0.15 * sin(2 * PI * 1.2 * i / rate)) / rate
            var v = 0.0
            for ((k, a) in partials.withIndex()) v += a * sin((k + 1) * phase)
            (0.05 * (v / rms + 0.1 * random.nextGaussian())).toFloat()
        }
    }

    @Test
    fun `speech with a moving pitch keeps its frequency`() {
        for (hz in listOf(110.0, 200.0)) {
            val got = run(speech(hz, 3.0)).mapNotNull { it.measurements }.distinctBy { System.identityHashCode(it) }
            val near = got.count { m -> m.frequencyHz?.let { abs(it / hz - 1) < 0.25 } == true }
            assertTrue("$hz Hz：${got.map { it.frequencyHz }}", near >= got.size * 0.9)
        }
    }

    @Test
    fun `noise has no frequency`() {
        val random = kotlin.random.Random(9)
        val white = FloatArray(rate) { (random.nextFloat() - 0.5f) * 0.1f }
        assertTrue(run(white).all { it.measurements?.frequencyHz == null })
        // 房间里的噪声低频多
        var low = 0f
        val room = FloatArray(rate) { low = 0.98f * low + 0.02f * (random.nextFloat() - 0.5f); low }
        val got = run(room).mapNotNull { it.measurements }.distinct()
        assertTrue("${got.map { it.frequencyHz }}", got.count { it.frequencyHz != null } <= got.size / 3)
    }
}
