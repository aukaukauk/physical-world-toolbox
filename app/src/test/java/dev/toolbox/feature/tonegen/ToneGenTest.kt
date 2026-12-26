package dev.toolbox.feature.tonegen

import dev.toolbox.core.audio.OutputRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class ToneGenTest {

    private val rate = 48_000

    /** 按音频线程的样子分块渲染（每块 [block] 帧），拼成一整段。 */
    private fun render(gen: ToneGenerator, frames: Int, block: Int = 192, startFrame: Long = 0): FloatArray {
        val out = FloatArray(frames)
        val buf = FloatArray(block)
        var done = 0
        while (done < frames) {
            val n = minOf(block, frames - done)
            gen.render(buf, n, startFrame + done)
            buf.copyInto(out, done, 0, n)
            done += n
        }
        return out
    }

    /** 上升过零点（线性插值到小数采样位置）。 */
    private fun risingCrossings(x: FloatArray): List<Double> = buildList {
        for (i in 1 until x.size) {
            if (x[i - 1] < 0f && x[i] >= 0f) add(i - 1 + x[i - 1] / (x[i - 1] - x[i]).toDouble())
        }
    }

    private fun measuredHz(x: FloatArray): Double {
        val c = risingCrossings(x)
        return (c.size - 1) / ((c.last() - c.first()) / rate)
    }

    // ── 频率准确度 ──

    @Test
    fun `sine frequency is accurate over one second`() {
        for (hz in listOf(20.0, 440.0, 1000.0, 9876.5)) {
            val gen = ToneGenerator(rate).apply { frequency = hz }
            val measured = measuredHz(render(gen, rate))
            assertEquals("$hz Hz", hz, measured, maxOf(0.005, hz * 5e-6))
        }
    }

    @Test
    fun `square, triangle and sawtooth keep the fundamental`() {
        for (shape in listOf(Waveform.SQUARE, Waveform.TRIANGLE, Waveform.SAWTOOTH)) {
            val gen = ToneGenerator(rate).apply {
                frequency = 1000.0
                waveform = shape
            }
            // 跳过第一个缓冲里从正弦换过来的交叉淡变
            val x = render(gen, rate + 960).copyOfRange(960, rate + 960)
            assertEquals(shape.name, 1000.0, measuredHz(x), 0.01)
        }
    }

    @Test
    fun `output stays within full scale`() {
        for (shape in Waveform.entries) {
            val gen = ToneGenerator(rate).apply {
                frequency = 7_000.0
                waveform = shape
            }
            val x = render(gen, 4_800)
            assertTrue(shape.name, x.all { abs(it) <= 1.3f })
        }
    }

    // ── 相位连续 ──

    @Test
    fun `changing frequency keeps the phase continuous`() {
        val gen = ToneGenerator(rate).apply { frequency = 440.0 }
        val first = render(gen, 1_000)
        // 相位一直累加：1000 帧之后正好走了 1000 × 440 / 48000 周
        val expected = (1_000 * 440.0 / rate) % 1.0
        assertEquals(expected, gen.nextPhase, 1e-9)

        gen.frequency = 880.0
        val second = render(gen, 1_000, startFrame = 1_000)
        val joined = first + second
        // 正弦相邻两个采样最多差 2π·f/fs；换频率的那一刻也不超过新频率下的这个值（相位重置会跳到接近 1）
        val bound = 2 * PI * 880.0 / rate + 1e-6
        for (i in 1 until joined.size) {
            assertTrue("跳变在 $i", abs(joined[i] - joined[i - 1]) <= bound)
        }
        // 换频率后的第一个采样就是按换之前累加到的相位接着算的
        assertEquals(sin(2 * PI * expected), second[0].toDouble(), 1e-6)
    }

    @Test
    fun `switching waveform crossfades instead of jumping`() {
        val gen = ToneGenerator(rate).apply { frequency = 200.0 }
        val a = render(gen, 480)
        gen.waveform = Waveform.TRIANGLE
        val b = render(gen, 960, startFrame = 480)
        val joined = a + b
        // 200 Hz 的正弦和三角波相邻采样都只差百分之几；切换处没有台阶
        for (i in 1 until joined.size) assertTrue(abs(joined[i] - joined[i - 1]) < 0.05f)
    }

    // ── PolyBLEP ──

    @Test
    fun `polyBlep only touches the samples next to the step`() {
        val dt = 0.05
        assertEquals(0.0, ToneMath.polyBlep(0.5, dt), 0.0)
        assertEquals(0.0, ToneMath.polyBlep(dt, dt), 1e-12)
        assertEquals(0.0, ToneMath.polyBlep(1 - dt, dt), 1e-12)
        // 紧挨着跳变：修正量接近 ±1，抵消理想阶跃
        assertEquals(-1.0, ToneMath.polyBlep(1e-9, dt), 1e-6)
        assertEquals(1.0, ToneMath.polyBlep(1 - 1e-9, dt), 1e-6)
        assertEquals(0.0, ToneMath.polyBlep(0.3, 0.0), 0.0)
    }

    @Test
    fun `ideal shapes start at zero going up`() {
        for (shape in Waveform.entries) {
            // 方波在 0 处就是跳变后的 +1
            if (shape != Waveform.SQUARE) assertEquals(shape.name, 0.0, ToneMath.shape(shape, 0.0), 1e-12)
            assertTrue(shape.name, ToneMath.shape(shape, 0.1) > 0)
            assertTrue(shape.name, ToneMath.shape(shape, 0.6) < 0)
        }
        assertEquals(1.0, ToneMath.shape(Waveform.TRIANGLE, 0.25), 1e-12)
        assertEquals(-1.0, ToneMath.shape(Waveform.TRIANGLE, 0.75), 1e-12)
    }

    // ── 步进、音名、输入、格式 ──

    @Test
    fun `steps move by a semitone and snap to notes`() {
        assertEquals(466.16, ToneMath.step(440.0, up = true), 0.01)
        assertEquals(415.30, ToneMath.step(440.0, up = false), 0.01)
        assertEquals(466.16, ToneMath.step(450.0, up = true), 0.01)
        assertEquals(440.0, ToneMath.step(450.0, up = false), 0.01)
        // 差不到 1 音分算在音上
        assertEquals(466.16, ToneMath.step(440.2, up = true), 0.01)
        // 再往上一个半音（约 21.1 kHz）超出范围：夹到 20 kHz
        assertEquals(ToneMath.MAX_HZ, ToneMath.step(19_950.0, up = true), 0.0)
        assertEquals(ToneMath.MIN_HZ, ToneMath.step(20.5, up = false), 0.0)
    }

    @Test
    fun `nearest note names and cents`() {
        assertEquals(NoteName("A", 4, 0), ToneMath.nearestNote(440.0))
        assertEquals("C4", ToneMath.nearestNote(261.63)?.label)
        assertEquals("C♯5", ToneMath.nearestNote(554.37)?.label)
        assertEquals("B3", ToneMath.nearestNote(246.94)?.label)
        assertEquals(47, ToneMath.nearestNote(452.0)?.cents)
        assertEquals(-12, ToneMath.nearestNote(437.0)?.cents)
        assertNull(ToneMath.nearestNote(0.0))
        assertNull(ToneMath.nearestNote(Double.NaN))
    }

    @Test
    fun `typed frequency is validated and rounded`() {
        assertEquals(1000.0, ToneMath.parseHz("1000")!!, 0.0)
        assertEquals(1234.6, ToneMath.parseHz(" 1234.56 ")!!, 1e-9)
        // 超出范围的夹到两头
        assertEquals(20.0, ToneMath.parseHz("10")!!, 0.0)
        assertEquals(20_000.0, ToneMath.parseHz("20001")!!, 0.0)
        assertNull(ToneMath.parseHz("."))
        assertNull(ToneMath.parseHz("abc"))
        assertNull(ToneMath.parseHz(""))
    }

    @Test
    fun `formats and warnings`() {
        assertEquals("440.0", ToneMath.formatHz(440.0))
        assertEquals("2.27 ms", ToneMath.formatPeriod(440.0))
        assertEquals("500 µs", ToneMath.formatPeriod(2_000.0))
        assertEquals("−7", ToneMath.formatCents(-7))
        assertEquals("+12", ToneMath.formatCents(12))
        assertEquals(listOf(ToneWarning.HIGH_FREQUENCY), ToneMath.warnings(12_000.0, -12, onSpeaker = true))
        assertEquals(listOf(ToneWarning.LOW_ON_SPEAKER, ToneWarning.LOUD), ToneMath.warnings(100.0, -3, onSpeaker = true))
        assertEquals(emptyList<ToneWarning>(), ToneMath.warnings(100.0, -12, onSpeaker = false))
    }

    @Test
    fun `output device stays blank until the system answers`() {
        assertNull(ToneGenUiState(routeKnown = false).shownRoute)
        assertEquals(OutputRoute.WIRED, ToneGenUiState(route = OutputRoute.WIRED).shownRoute)
    }
}
