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
            if (s.completed.isNotEmpty() || s.notice != null) events.add(s)
        }
        return events
    }

    @Test fun aPermanentGapDetectedAfterTheSecondSoundCannotEnterTheHistory() {
        for (loss in listOf(20L, 40L, 100L, 200L)) {
            for (at in 31..50) {
                val events = run { if (it >= at) loss * 1_000_000 else 0 }
                assertTrue(events.all { it.completed.isEmpty() })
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
                assertEquals(listOf(.41, .09, .05), v.completed)
            } else {
                assertTrue(v.completed.isEmpty())
            }
        }
    }

    @Test fun continuousModePublishesAllRecoveredIntervalsAndKeepsTiming() {
        val engine = AcousticTimerEngine(mode = { TimerMode.CONTINUOUS })
        for (i in 0..80) {
            val sample = when (i) {
                30, 52, 58 -> first
                50, 56, 60, 74 -> next
                else -> background
            }
            val shift = if (i in 50..64) 16_000_000L else 0L
            val result = engine.process(sample, rate, (i + 1) * 20_000_000L + shift)!!
            if (i >= 30) assertEquals(TimerPhase.TIMING, result.phase)
            val expected = when (i) {
                65 -> listOf(.41, .03, .09, .03, .05)
                74 -> listOf(.28)
                else -> emptyList()
            }
            assertEquals("frame=$i", expected, result.completed)
        }
    }

    @Test fun continuousModeDiscardsAnUnconfirmedIntervalAfterMissingAudio() {
        val engine = AcousticTimerEngine(mode = { TimerMode.CONTINUOUS })
        var interrupted = 0
        for (i in 0..110) {
            val sample = when (i) {
                30 -> first
                50 -> next
                else -> background
            }
            val shift = if (i >= 50) 20_000_000L else 0L
            val result = engine.process(sample, rate, (i + 1) * 20_000_000L + shift)!!
            assertTrue(result.completed.isEmpty())
            if (result.notice == TimerNotice.INTERRUPTED) interrupted++
        }
        assertEquals(1, interrupted)
    }

    @Test fun recoveredResultsAreNumberedAndPrependedTogether() {
        val old = List(50) { TimerRecord(50 - it, .123) }
        val all = timerHistory(old, listOf(.41, .09, .05))
        assertEquals(50, all.size)
        assertEquals(listOf(53, 52, 51, 50), all.take(4).map { it.number })
        assertEquals(listOf(.05, .09, .41, .123), all.take(4).map { it.seconds })
        assertEquals(4, all.last().number)
        assertEquals(1, timerHistory(emptyList(), listOf(.42)).single().number)
    }

    @Test fun theSecondOnsetDefinesTheLimitEvenInsideABuffer() {
        val boundary = run(stop = 30_030, edge = true) { 0 }
        assertEquals(600.0, boundary.single().completed.single(), 0.0)
        val late = run(stop = 30_030) { 0 }
        assertFalse(late.any { it.completed.isNotEmpty() })
        assertEquals(TimerNotice.TIMEOUT, late.single().notice)
        assertEquals(TimerPhase.TIMING, late.single().phase)
    }
}
