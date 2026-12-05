package dev.toolbox.feature.doppler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.log10

class DopplerAnalyzerTest {

    /** 两秒的单频声，按 20 ms 一帧推入，返回全部谱帧。 */
    private fun frames(rate: Int, carrier: Double, offset: Double, removeCarrier: Boolean, amplitude: Double = 0.1): List<BasebandFrame> {
        val analyzer = DopplerAnalyzer(rate, carrier, removeCarrier)
        val tone = ToneSource(rate)
        val out = mutableListOf<BasebandFrame>()
        repeat(100) { out += analyzer.push(tone.next(frameSize(rate), carrier + offset, amplitude)) }
        return out
    }

    private fun strongest(frame: BasebandFrame): Int {
        var best = 0
        for (b in -128..127) if (frame.at(b) > frame.at(best)) best = b
        return best
    }

    private fun dbfs(power: Double) = 10 * log10(power)

    // 下面这一组的数只在 48 kHz、18 kHz 下成立（镜像正好落在直流）

    @Test
    fun `a tone exactly ten bins up reads its amplitude squared`() {
        val f = frames(48_000, 18_000.0, 10 * DopplerMath.binHz(48_000), removeCarrier = false).last()
        assertEquals(0.01, f.at(10), 0.01 * 0.05)
        assertTrue("镜像侧比主峰低 60 dB 以上", f.at(-10) < f.at(10) * 1e-6)
        assertEquals(10, strongest(f))
    }

    @Test
    fun `removing the carrier leaves nothing of a still tone`() {
        val f = frames(48_000, 18_000.0, 0.0, removeCarrier = true).last()
        for (b in -128..127) assertTrue("bin $b: ${dbfs(f.at(b))}", dbfs(f.at(b)) < -100)
        assertEquals(0.1, f.carrierAmplitude, 0.1 * 0.01)
    }

    @Test
    fun `without removing, the still tone sits at bin zero and the carrier amplitude is reported`() {
        val f = frames(48_000, 18_000.0, 0.0, removeCarrier = false).last()
        assertEquals(0, strongest(f))
        assertEquals(0.01, f.at(0), 0.01 * 0.05)
        assertEquals(0.1, f.carrierAmplitude, 0.1 * 0.01)
    }

    @Test
    fun `frames come every 1024 input samples`() {
        val all = frames(48_000, 18_000.0, 0.0, removeCarrier = false)
        assertTrue(all.size > 50)
        for (k in 1 until all.size) {
            assertEquals(1024.0 / 48_000, all[k].timeSeconds - all[k - 1].timeSeconds, 1e-9)
        }
        assertEquals(DopplerMath.binHz(48_000), all[0].binHz, 0.0)
    }

    // 镜像谱线的位置：减掉直流以后只剩它，钉住免得以后当成 bug

    @Test
    fun `at 44_1 kHz the 20 kHz image sits at bin minus 6`() {
        val f = frames(44_100, 20_000.0, 0.0, removeCarrier = true).last()
        assertEquals(-6, strongest(f))
        val level = dbfs(f.at(-6))
        assertTrue("$level", level in -90.0..-80.0)
    }

    @Test
    fun `at 48 kHz the 20 kHz image sits at bin 85`() {
        val f = frames(48_000, 20_000.0, 0.0, removeCarrier = true).last()
        assertEquals(85, strongest(f))
        val level = dbfs(f.at(85))
        assertTrue("$level", level in -97.0..-87.0)
    }
}
