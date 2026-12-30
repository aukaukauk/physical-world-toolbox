package dev.toolbox.feature.scope

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class CrossingThresholdTest {
    @Test fun `both sides of the five percent tolerance match the sorted reference`() {
        val random = Random(25692)
        repeat(5000) { k ->
            val count = random.nextInt(2, 124)
            var now = 0.0
            val crossings = DoubleArray(count + 1) { i ->
                if (i > 0) now += when (k % 6) {
                    0 -> random.nextDouble(1.0, 300.0)
                    1 -> random.nextDouble(99.0, 101.0)
                    2 -> random.nextDouble(94.99, 105.01)
                    3 -> listOf(95.0, 100.0, 100.0, 105.0).random(random)
                    4 -> random.nextDouble(0.0000005, 0.0000006)
                    else -> if (i == 2) 0.0 else 100.0
                }
                now
            }
            val d = DoubleArray(count) { crossings[it + 1] - crossings[it] }.sortedArray()
            val median = d[count / 2]
            val expected = if (median <= 0.0 || d.any { abs(it - median) > 0.05 * median }) null else 48000 * count / now
            assertEquals(expected, ScopeMath.frequencyFromCrossings(crossings, count + 1, 48000))
        }
    }
}
