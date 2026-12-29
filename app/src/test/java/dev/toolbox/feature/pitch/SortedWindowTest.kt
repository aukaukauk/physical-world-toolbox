package dev.toolbox.feature.pitch

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class SortedWindowTest {

    @Test
    fun `stays sorted while values come and go`() {
        val capacity = 50
        val random = Random(1)
        val window = SortedWindow(capacity)
        val inside = ArrayDeque<Double>()
        repeat(3_000) {
            if (inside.size == capacity || (inside.isNotEmpty() && random.nextInt(3) == 0)) window.remove(inside.removeFirst())
            // 只有三十种值：相等的很多
            val value = random.nextInt(30) * 1.5
            window.add(value)
            inside.addLast(value)
            assertArrayEquals(inside.sorted().toDoubleArray(), window.values.copyOf(window.size), 0.0)
        }
    }

    @Test
    fun `can be emptied and used again`() {
        val window = SortedWindow(3)
        for (value in listOf(3.0, 1.0, 2.0)) window.add(value)
        window.clear()
        assertEquals(0, window.size)
        window.add(5.0)
        window.add(4.0)
        assertArrayEquals(doubleArrayOf(4.0, 5.0), window.values.copyOf(window.size), 0.0)
    }
}
