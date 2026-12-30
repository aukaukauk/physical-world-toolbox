package dev.toolbox.feature.battery

import dev.toolbox.ui.components.TimeSeriesBuffer
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PowerWindowTest {
    @Test fun `published windows survive gaps rewinds and skipped renders`() {
        val random = Random(88)
        val trail = PowerTrail(capacity = 87, windowMillis = 14_000)
        val canvas = TimeSeriesBuffer(53)
        val old = ArrayList<Triple<PowerTrailSnapshot, LongArray, FloatArray>>()
        var t = 0L
        repeat(12_000) { i ->
            t += when {
                i % 2309 == 0 -> -20_000_000_000L
                i % 611 == 0 -> 3_001_000_000L
                i % 154 == 0 -> 0L
                else -> random.nextLong(75_000_000L, 200_000_000L)
            }
            if (i % 1703 == 0) trail.clear()
            trail.add(t, if (i % 201 < 5) null else random.nextFloat() * 50 - 25f)
            val view = trail.snapshot()
            if (i % 23 == 0) old.add(Triple(view, view.timesMillis, view.watts))
            if (i % 12 != 1 && i % 29 != 8) return@repeat
            canvas.setFrom(view)
            assertEquals(minOf(view.size, 53), canvas.size)
            val base = view.size - canvas.size
            for (j in 0 until canvas.size) {
                assertEquals(view.timeAt(base + j), canvas.timeAt(j))
                assertEquals(view.wattsAt(base + j).toRawBits(), canvas.valueAt(0, j).toRawBits())
            }
        }
        trail.clear()
        for ((view, times, watts) in old) {
            for (i in times.indices) {
                assertEquals(times[i], view.timeAt(i))
                assertEquals(watts[i].toRawBits(), view.wattsAt(i).toRawBits())
            }
            assertThrows(IndexOutOfBoundsException::class.java) { view.timeAt(view.size) }
            assertThrows(IndexOutOfBoundsException::class.java) { view.wattsAt(-1) }
        }
    }
}
