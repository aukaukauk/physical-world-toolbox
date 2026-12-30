package dev.toolbox.feature.actimer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerContinuityTest {
    private val rate = 16_000
    private val background = FloatArray(rate / 50) { if (it % 2 == 0) .0004f else -.0004f }
    private val first = background.copyOf().apply { this[10] = .6f }
    private val next = background.copyOf().apply { this[170] = .6f }

    private fun run(stop: Int = 50, edge: Boolean = false, shift: (Int) -> Long): List<TimerSnapshot> {
        val engine = AcousticTimerEngine()
        val events = ArrayList<TimerSnapshot>()
        for (i in 0..stop + 55) {
            val samples = when (i) {
                30 -> first
                stop -> if (edge) first else next
                else -> background
            }
            val s = engine.process(samples, rate, (i + 1) * 20_000_000L + shift(i))!!
            if (s.completedSeconds != null || s.notice != null) events.add(s)
        }
        return events
    }

    @Test fun aPermanentGapDetectedAfterTheSecondSoundCannotEnterTheHistory() {
        for (loss in listOf(20L, 40L, 100L, 200L)) {
            for (at in 31..50) {
                val events = run { if (it >= at) loss * 1_000_000 else 0 }
                assertTrue(events.all { it.completedSeconds == null && it.earlierSeconds.isEmpty() })
                assertEquals(TimerNotice.INTERRUPTED, events.single().notice)
            }
        }
    }

    @Test fun delayedButContinuousSamplesRetainEveryMeasurement() {
        val e = AcousticTimerEngine()
        for (i in 0..80) {
            val v = e.process(
                when (i) {
                    30, 52, 58 -> first
                    50, 56, 60 -> next
                    else -> background
                },
                rate,
                (i + 1) * 20_000_000L + if (i in 50..64) 16_000_000L else 0L,
            )!!
            if (i == 65) {
                assertEquals(listOf(.41, .09), v.earlierSeconds)
                assertEquals(.05, v.completedSeconds!!, 1e-12)
            } else {
                assertTrue(v.earlierSeconds.isEmpty())
                assertEquals(null, v.completedSeconds)
            }
        }
    }

    @Test fun recoveredResultsAreNumberedAndPrependedTogether() {
        val old = List(50) { TimerRecord(50 - it, .123) }
        val all = timerHistory(old, listOf(.41, .09), .05)
        assertEquals(50, all.size)
        assertEquals(listOf(53, 52, 51, 50), all.take(4).map { it.number })
        assertEquals(listOf(.05, .09, .41, .123), all.take(4).map { it.seconds })
        assertEquals(4, all.last().number)
        assertEquals(1, timerHistory(emptyList(), emptyList(), .42).single().number)
    }

    @Test fun theSecondOnsetDefinesTheLimitEvenInsideABuffer() {
        val boundary = run(stop = 30_030, edge = true) { 0 }
        assertEquals(600.0, boundary.single().completedSeconds!!, 0.0)
        val late = run(stop = 30_030) { 0 }
        assertFalse(late.any { it.completedSeconds != null })
        assertEquals(TimerNotice.TIMEOUT, late.single().notice)
        assertEquals(TimerPhase.TIMING, late.single().phase)
    }
}
