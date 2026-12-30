package dev.toolbox.feature.metronome

import java.util.concurrent.CyclicBarrier
import kotlin.concurrent.thread
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreparedScheduleTest {
    @Test fun branchesKeepTheirOriginalTiming() {
        val clock = MetronomeClock(44_100, 123, Meter.FOUR_FOUR)
        val snapshots = ArrayList<Pair<BeatSchedule, List<TempoSegment>>>()
        val random = Random(843)
        var frame = 0L
        repeat(10_000) { i ->
            if (i % 25 == 0) snapshots.add(clock.schedule to clock.schedule.segments)
            val before = clock.schedule
            val nextBeat = before.beatAt(frame - 1) + 1
            val first = before.frameOf(nextBeat)
            clock.requestBpm(random.nextInt(50, 221))
            val meter = Meter.entries.random(random)
            clock.requestMeter(meter)
            clock.advance(frame)
            assertEquals(first, clock.schedule.frameOf(nextBeat))
            assertEquals(meter, clock.schedule.meterOf(nextBeat))
            assertTrue(clock.schedule.segments.size <= 4)
            frame += random.nextLong(0, 41_000)
        }
        for ((old, expected) in snapshots) assertEquals(expected, old.segments)
    }

    @Test fun newAccentsAndSubdivisionsSurviveEditsToTheSameUpcomingBeat() {
        val clock = MetronomeClock(48_000, 120, Meter.FOUR_FOUR)
        val accents = Meter.SEVEN_EIGHT.accents.toMutableList()
        accents[1] = Accent.MUTE
        val expected = accents.toList()
        clock.requestMeter(Meter.SEVEN_EIGHT, accents)
        accents[1] = Accent.NORMAL
        clock.requestDivision(Division.THREE)
        clock.requestBpm(91)
        clock.advance(1000)
        val first = clock.schedule
        clock.requestBpm(117)
        clock.advance(2000)
        val next = clock.schedule
        assertEquals(1, next.ticksOf(0))
        assertEquals(3, next.ticksOf(1))
        assertEquals(expected, next.segments.last().accents)
        assertEquals(expected, (1L..7L).map(next::accentOf))
        for (tick in 0..2) assertEquals(next.segments.last().frameOf(1, tick), next.frameOf(1, tick))
        assertEquals(MetronomeMath.framesPerBeat(91.0, 48_000), first.segments.last().framesPerBeat, 0.0)
        assertEquals(MetronomeMath.framesPerBeat(117.0, 48_000), next.segments.last().framesPerBeat, 0.0)
    }

    @Test fun simultaneousChangesRetainAllParameters() {
        val clock = MetronomeClock(48_000, 120, Meter.TWO_FOUR)
        val gate = CyclicBarrier(4)
        val writers = List(3) { id ->
            thread {
                repeat(500) { i ->
                    gate.await()
                    when (id) {
                        0 -> clock.requestBpm(60 + i % 60)
                        1 -> clock.requestMeter(Meter.entries[i % Meter.entries.size])
                        else -> clock.requestDivision(Division.entries[i % Division.entries.size])
                    }
                    gate.await()
                }
            }
        }
        val schedules = List(500) {
            gate.await()
            gate.await()
            clock.advance(0L)
            clock.schedule
        }
        writers.forEach { it.join() }
        for ((i, schedule) in schedules.withIndex()) {
            val meter = Meter.entries[i % Meter.entries.size]
            assertEquals(meter, schedule.meterOf(0))
            assertEquals(meter.accents, schedule.segments.single().accents)
            assertEquals(Division.entries[i % Division.entries.size].ticks, schedule.ticksOf(0))
            assertEquals(MetronomeMath.framesPerBeat((60 + i % 60).toDouble(), 48_000), schedule.segments.last().framesPerBeat, 0.0)
        }
    }
}
