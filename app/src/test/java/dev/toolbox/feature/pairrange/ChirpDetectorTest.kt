package dev.toolbox.feature.pairrange

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class ChirpDetectorTest {

    private val rate = 48_000
    private val back = (PairMath.BACK_SECONDS * rate).roundToInt()

    private fun assertOneAt(events: List<ChirpEvent>, position: Double, rate: Int = this.rate) {
        assertEquals("事件数：$events", 1, events.size)
        val found = events.single().timeSeconds * rate
        assertTrue("位置 $found，应为 $position", abs(found - position) < 0.2)
    }

    @Test
    fun `a single chirp in noise gives exactly one event at the right sample`() {
        val x = recording(rate, 1.0, listOf(12345.3 to 0.01), noise = 0.001)
        val events = detectAll(x, rate)
        assertOneAt(events, 12345.3)
        val e = events.single()
        assertEquals(0.01, e.amplitude, 0.001)
        assertTrue("信噪比 ${e.snrDb}", e.snrDb > 20)
    }

    @Test
    fun `a chirp on a block boundary is reported once at the right sample`() {
        val hop = PairMath.HOP
        for (p in listOf(back + hop - 1.0, back + hop - 0.5, back + hop.toDouble(), 2.0 * hop, 2.0 * hop + back + 0.4)) {
            val x = recording(rate, 0.5, listOf(p to 0.01), noise = 0.001)
            assertOneAt(detectAll(x, rate), p)
        }
    }

    @Test
    fun `a weaker direct path before a stronger reflection is reported`() {
        val p = 20_000.25
        val x = recording(rate, 1.0, listOf(p to 0.5, p + 48 to 1.0), noise = 0.001)
        assertOneAt(detectAll(x, rate), p)
    }

    @Test
    fun `an earlier peak that is too weak does not count as the first path`() {
        val p = 20_000.25
        val x = recording(rate, 1.0, listOf(p to 0.2, p + 48 to 1.0), noise = 0.001)
        assertOneAt(detectAll(x, rate), p + 48)
    }

    @Test
    fun `sixty seconds of noise give no events`() {
        val x = recording(rate, 60.0, emptyList(), noise = 0.01, seed = 9)
        assertEquals(emptyList<ChirpEvent>(), detectAll(x, rate))
    }

    @Test
    fun `results do not depend on how the recording is chunked`() {
        val x = recording(rate, 3.0, listOf(5_000.7 to 0.02, 40_321.2 to 0.3, 100_000.0 to 0.005), noise = 0.001)
        val a = detectAll(x, rate, chunk = 960)
        val b = detectAll(x, rate, chunk = 441)
        assertEquals(3, a.size)
        assertEquals(a, b)
    }

    @Test
    fun `works at 44_1 kHz`() {
        val r = 44_100
        val x = recording(r, 1.0, listOf(12345.3 to 0.01), noise = 0.001)
        assertOneAt(detectAll(x, r, chunk = 882), 12345.3, r)
    }

    @Test
    fun `reset starts counting samples again`() {
        val detector = ChirpDetector(rate)
        detector.push(FloatArray(10_000))
        assertEquals(10_000L, detector.receivedSamples)
        detector.reset()
        assertEquals(0L, detector.receivedSamples)
        val x = recording(rate, 0.5, listOf(6_000.0 to 0.01), noise = 0.001)
        val events = x.toList().chunked(960) { detector.push(it.toFloatArray()) }.flatten()
        assertOneAt(events, 6_000.0)
    }
}
