package dev.toolbox.feature.scope

import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 直接保留按时间排序的原始采样，对照滑动窗口和冻结快照。 */
class ScopeWindowTest {
    @Test fun liveAndFrozenWindowsKeepEverySampleAcrossRateAndFrameSizeChanges() {
        val random = Random(79975)
        val analyzer = ScopeAnalyzer()
        var timestamp = 20_000_000L
        for (rate in listOf(48_000, 8_000, 44_100, 96_000)) {
            val size = (ScopeMath.BUFFER_SECONDS * rate).toInt()
            var window = FloatArray(0)
            val first = FloatArray(size + 91) { random.nextFloat() - .5f }
            val frames = listOf(first.size, 19, rate / 50, size - 5, size, size + 3, 37, 108)
            var frozen: ScopeCapture? = null
            for ((i, n) in frames.withIndex()) {
                val samples = if (i == 0) first else FloatArray(n) { random.nextFloat() * 1.8f - .9f }
                analyzer.timebase = Timebase.entries[i % Timebase.entries.size]
                val live = requireNotNull(analyzer.process(samples, rate, timestamp))
                assertNull(analyzer.process(samples, rate, timestamp))
                timestamp += 20_000_000L
                val combined = window + samples
                window = combined.copyOfRange(combined.size - size, combined.size)
                val capture = requireNotNull(analyzer.capture())
                if (i == 0) frozen = capture
                assertEquals(rate, capture.sampleRateHz)
                assertArrayEquals(window, capture.samples, 0f)
                val expected = requireNotNull(ScopeMath.analyze(window, size, rate, analyzer.timebase))
                assertEquals(expected.triggered, live.triggered)
                val actual = requireNotNull(live.trace)
                assertArrayEquals(expected.trace.min, actual.min, 0f)
                assertArrayEquals(expected.trace.max, actual.max, 0f)
            }
            assertArrayEquals(first.copyOfRange(first.size - size, first.size), requireNotNull(frozen).samples, 0f)
        }
    }

    @Test fun discontinuityAndSilenceDiscardPreviousSamples() {
        val analyzer = ScopeAnalyzer()
        val signal = FloatArray(960) { if (it % 11 < 5) .65f else -.17f }
        analyzer.process(signal, 48_000, 1L)
        val later = signal.copyOfRange(43, 153)
        analyzer.process(later, 48_000, ScopeAnalyzer.MAX_FRAME_GAP_NANOS + 2)
        assertArrayEquals(later, requireNotNull(analyzer.capture()).samples, 0f)
        analyzer.process(FloatArray(960), 48_000)
        assertNull(analyzer.capture())
        analyzer.process(signal, 48_000)
        assertArrayEquals(signal, requireNotNull(analyzer.capture()).samples, 0f)
        analyzer.process(later, 44_100)
        val reset = requireNotNull(analyzer.capture())
        assertEquals(44_100, reset.sampleRateHz)
        assertArrayEquals(later, reset.samples, 0f)
    }
}
