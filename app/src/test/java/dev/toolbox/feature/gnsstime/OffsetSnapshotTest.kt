package dev.toolbox.feature.gnsstime

import kotlin.math.roundToLong
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class OffsetSnapshotTest {
    @Test fun `a published window survives appends compactions jumps and clear`() {
        val clock = OffsetTracker()
        val samples = ArrayList<OffsetPoint>()
        val readings = ArrayList<Long>()
        val snapshots = ArrayList<Pair<List<OffsetPoint>, List<OffsetPoint>>>()
        val random = Random(102)
        var time = -2_000_000_000L
        var step = 100_000_000L
        repeat(8_300) { i ->
            if (i == 6_200) step = 35_000_000_000L
            if (i == 6_600) {
                clock.clear()
                samples.clear()
                readings.clear()
                assertNull(clock.medianNanos)
                assertNull(clock.jitterNanos)
                assertNull(clock.driftMsPerHour())
                assertEquals(emptyList<OffsetPoint>(), clock.points)
            }
            time += step
            val jump = i in 7130..7957
            val value = random.nextLong(-720_000L, 720_000L) + if (jump) 80_000_000L else 0L
            val resets = i == 7130 || i == 7958
            assertEquals(resets, clock.add(time, value))
            if (resets) {
                samples.clear()
                readings.clear()
            }
            readings.add(value)
            samples.add(OffsetPoint(time, value))
            while (time - samples.first().ertNanos > GnssTimeMath.DRIFT_WINDOW_NANOS) samples.removeAt(0)
            if (i % 31 == 0 || resets || i in 6600..6602) {
                val current = clock.points
                snapshots.add(samples.toList() to current)
                val sorted = readings.takeLast(30).sorted()
                val recent = readings.takeLast(10).sorted()
                val mid = (recent[(recent.size - 1) / 2] + recent[recent.size / 2]) / 2
                fun pct(p: Double): Double {
                    val pos = (sorted.size - 1) * p
                    val a = pos.toInt()
                    return sorted[a] + (sorted[minOf(a + 1, sorted.size - 1)] - sorted[a]) * (pos - a)
                }
                val jitter = if (sorted.size < 3) null else ((pct(.9) - pct(.1)) / 2).roundToLong()
                repeat(2) {
                    assertEquals(mid, clock.medianNanos)
                    assertEquals(jitter, clock.jitterNanos)
                    assertEquals(GnssTimeMath.driftMsPerHour(samples), clock.driftMsPerHour())
                }
            }
        }
        clock.clear()
        for ((expected, snapshot) in snapshots) {
            assertEquals(expected, snapshot)
            assertThrows(IndexOutOfBoundsException::class.java) { snapshot[-1] }
            assertThrows(IndexOutOfBoundsException::class.java) { snapshot[snapshot.size] }
        }
    }

    @Test fun `bucket boundaries odd and even medians and late epochs keep encounter order`() {
        val rng = Random(17)
        repeat(128) { i ->
            val points = List(i * 2) { n -> OffsetPoint(n - 70L, rng.nextLong(-9_000, 9_000)) }
            val bucket = listOf(1L, 5L, 8L, 64L, 1234L)[i % 5]
            for (data in listOf(points, points.shuffled(rng), points.reversed())) {
                val expected = data.groupBy { Math.floorDiv(it.ertNanos, bucket) }.values.map { group ->
                    val a = group.map { it.offsetNanos }.sorted()
                    OffsetPoint(group.last().ertNanos, (a[(a.size - 1) / 2] + a[a.size / 2]) / 2)
                }
                assertEquals(expected, offsetTrend(data, bucket))
            }
        }
    }
}
