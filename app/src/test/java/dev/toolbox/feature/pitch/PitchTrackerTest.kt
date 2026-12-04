package dev.toolbox.feature.pitch

import dev.toolbox.core.source.audio.MicAudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** [PitchAnalyzer] + [PitchTracker]：读数稳不稳、音名会不会来回跳、声音停了怎么说。 */
class PitchTrackerTest {

    private val rate = 48_000
    private val frame = 960
    private val dt = frame.toDouble() / rate

    private fun pitched(hz: Double, clarity: Float = 0.97f) =
        PitchFrame(PitchFrameStatus.PITCHED, PitchEstimate(hz, clarity), clarity, dt)

    private fun quiet() = PitchFrame(PitchFrameStatus.QUIET, null, null, dt)

    private fun unclear() = PitchFrame(PitchFrameStatus.UNCLEAR, null, 0.4f, dt)

    /** 频率随时间变化的音（相位累加），[hz] 给出第 i 个采样的瞬时频率。 */
    private fun sweep(seconds: Double, amplitude: Double = 0.2, hz: (Int) -> Double): FloatArray {
        var phase = 0.0
        return FloatArray((seconds * rate).toInt()) { i ->
            phase += 2 * PI * hz(i) / rate
            (amplitude * (sin(phase) + 0.4 * sin(2 * phase + 0.5) + 0.2 * sin(3 * phase + 1.1))).toFloat()
        }
    }

    private fun run(signal: FloatArray, tracker: PitchTracker = PitchTracker(), analyzer: PitchAnalyzer = PitchAnalyzer()): List<PitchOutput> {
        val out = ArrayList<PitchOutput>()
        var i = 0
        while (i < signal.size) {
            val end = min(signal.size, i + frame)
            analyzer.process(signal.copyOfRange(i, end), rate, MicAudioSource.VOICE_RECOGNITION)?.let { out += tracker.update(it) }
            i = end
        }
        return out
    }

    @Test
    fun `a steady tone reads as its note with zero cents`() {
        val out = run(sweep(1.0) { 440.0 })
        val last = out.last().reading
        assertNotNull(last)
        assertEquals(69, last!!.midi)
        assertTrue("偏差 ${last.centsShown}", abs(last.centsShown) <= 1)
        assertEquals(440.0, last.frequencyHz, 0.1)
        assertTrue(last.clarity > 0.9f)
        // 不到 0.2 秒就有读数（缓冲 85 ms + 两帧确认）
        val first = out.indexOfFirst { it.reading != null }
        assertTrue("第 $first 帧才有读数", first in 0..10)
        // 有了读数之后一直有，音名不变
        assertTrue(out.drop(first).all { it.reading?.midi == 69 && it.status == PitchStatus.PITCHED })
    }

    @Test
    fun `note name does not flicker near the boundary`() {
        // A4 高 49 音分，再加 ±6 音分、5 Hz 的颤音：一直在 A4 和 A♯4 的分界上来回
        val out = run(sweep(2.0) { i -> 440.0 * 2.0.pow((49 + 6 * sin(2 * PI * 5 * i / rate)) / 1200) })
        val notes = out.mapNotNull { it.reading?.midi }
        assertTrue(notes.isNotEmpty())
        val changes = notes.zipWithNext().count { (a, b) -> a != b }
        assertEquals("音名换了 $changes 次：$notes", 0, changes)
    }

    @Test
    fun `cents text does not jitter on a steady tone`() {
        val out = run(sweep(2.0) { 440.0 * 2.0.pow(12.4 / 1200) })
        val shown = out.mapNotNull { it.reading?.centsShown }.drop(10)
        assertTrue(shown.isNotEmpty())
        assertTrue("偏差显示 $shown", shown.distinct().size == 1)
        assertEquals(12, shown.first())
    }

    @Test
    fun `a single octave glitch is ignored`() {
        val t = PitchTracker()
        repeat(10) { t.update(pitched(440.0)) }
        val glitch = t.update(pitched(880.0))
        assertEquals(69, glitch.reading?.midi)
        repeat(5) { assertEquals(69, t.update(pitched(440.0)).reading?.midi) }
    }

    @Test
    fun `a new note takes over within a few frames`() {
        val t = PitchTracker()
        repeat(10) { t.update(pitched(440.0)) }
        val after = (1..3).map { t.update(pitched(523.25)).reading?.midi }
        assertEquals(72, after.last())
        // 跳过去，不是慢慢滑过去：一换音名偏差就接近 0
        assertTrue(abs(t.update(pitched(523.25)).reading!!.cents) < 2.0)
    }

    @Test
    fun `reading is held briefly after the sound stops, then the status explains`() {
        val t = PitchTracker()
        repeat(10) { t.update(pitched(220.0)) }
        // 0.3 秒内还在
        repeat(15) { assertNotNull(t.update(quiet()).reading) }
        // 0.6 秒之后没了，说「声音太小」
        var last: PitchOutput? = null
        repeat(15) { last = t.update(quiet()) }
        assertNull(last!!.reading)
        assertEquals(PitchStatus.QUIET, last.status)
    }

    @Test
    fun `status follows the majority of recent frames`() {
        val t = PitchTracker()
        repeat(20) { t.update(quiet()) }
        // 偶尔一帧不清晰不改口
        assertEquals(PitchStatus.QUIET, t.update(unclear()).status)
        repeat(20) { t.update(unclear()) }
        assertEquals(PitchStatus.UNCLEAR, t.update(unclear()).status)
    }

    @Test
    fun `changing the reference re-labels the note`() {
        val t = PitchTracker()
        repeat(10) { t.update(pitched(442.0)) }
        val at440 = t.update(pitched(442.0)).reading!!
        assertEquals(69, at440.midi)
        assertEquals(8, at440.centsShown)
        t.referenceHz = 442.0
        val at442 = t.update(pitched(442.0)).reading!!
        assertEquals(69, at442.midi)
        assertTrue(abs(at442.centsShown) <= 1)
    }

    @Test
    fun `locked reading follows a reference change`() {
        val r = PitchReading(frequencyHz = 442.0, midi = 69, cents = 7.85, centsShown = 8, clarity = 0.95f)
        val moved = r.withReference(442.0)
        assertEquals(69, moved.midi)
        assertEquals(0, moved.centsShown)
    }

    @Test
    fun `digital silence is reported as no signal`() {
        val tracker = PitchTracker()
        val out = run(sweep(0.5) { 330.0 } + FloatArray(rate), tracker)
        assertEquals(PitchStatus.NO_SIGNAL, out.last().status)
        assertNull(out.last().reading)
    }

    @Test
    fun `quiet hiss is too quiet and loud noise is unclear`() {
        val random = Random(3)
        // 约 −80 dBFS 的噪声：按「语音识别」的标称灵敏度约 32 dB，太小
        val hiss = FloatArray(rate) { (random.nextFloat() - 0.5f) * 0.0003f }
        assertEquals(PitchStatus.QUIET, run(hiss).last().status)
        val noise = FloatArray(rate) { (random.nextFloat() - 0.5f) * 0.3f }
        val out = run(noise)
        assertEquals(PitchStatus.UNCLEAR, out.last().status)
        assertTrue(out.all { it.reading == null })
    }

    @Test
    fun `stale frames after a resubscribe are skipped`() {
        val a = PitchAnalyzer()
        val chunk = FloatArray(frame) { 0.1f * sin(2 * PI * 440 * it / rate).toFloat() }
        assertNotNull(a.process(chunk, rate, MicAudioSource.VOICE_RECOGNITION, 1_000_000_000L))
        assertNull(a.process(chunk, rate, MicAudioSource.VOICE_RECOGNITION, 1_000_000_000L))
        assertNotNull(a.process(chunk, rate, MicAudioSource.VOICE_RECOGNITION, 1_020_000_000L))
    }
}
