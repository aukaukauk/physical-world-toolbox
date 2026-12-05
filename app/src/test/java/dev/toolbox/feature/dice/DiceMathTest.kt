package dev.toolbox.feature.dice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiceMathTest {

    /** 按顺序吐出 [values] 的随机数，并记下每次收到的上界。 */
    private class Scripted(vararg values: Int) {
        private val queue = ArrayDeque(values.toList())
        val bounds = mutableListOf<Int>()
        fun next(bound: Int): Int {
            bounds += bound
            return queue.removeFirst()
        }
    }

    @Test
    fun `roll adds one to each injected value`() {
        val r = Scripted(0, 5, 2)
        assertArrayEquals(intArrayOf(1, 6, 3), DiceMath.roll(DieKind.D6, 3, r::next))
        val coin = Scripted(0)
        val faces = DiceMath.roll(DieKind.COIN, 1, coin::next)
        assertArrayEquals(intArrayOf(1), faces)
        assertEquals(DiceMath.HEADS, faces[0])
    }

    @Test
    fun `roll asks for the number of sides once per die`() {
        val r = Scripted(0, 99, 41, 7)
        DiceMath.roll(DieKind.D100, 4, r::next)
        assertEquals(listOf(100, 100, 100, 100), r.bounds)
        val c = Scripted(1)
        DiceMath.roll(DieKind.COIN, 1, c::next)
        assertEquals(listOf(2), c.bounds)
        DieKind.entries.forEach { kind ->
            val s = Scripted(0, 0)
            DiceMath.roll(kind, 2, s::next)
            assertEquals(listOf(kind.sides, kind.sides), s.bounds)
        }
    }

    @Test
    fun `a fair source gives an even spread over the faces`() {
        val random = java.util.Random(1)
        val counts = IntArray(7)
        repeat(60_000) {
            val face = DiceMath.roll(DieKind.D6, 1, random::nextInt)[0]
            counts[face]++
        }
        assertEquals(0, counts[0])
        (1..6).forEach { face ->
            assertTrue("第 $face 面出现 ${counts[face]} 次", counts[face] in 9_600..10_400)
        }
    }

    @Test
    fun `tumble time grows with the shake and is clamped`() {
        assertEquals(600L, DiceMath.tumbleMillis(4f))
        assertEquals(1800L, DiceMath.tumbleMillis(14f))
        assertEquals(3000L, DiceMath.tumbleMillis(40f))
        assertEquals(600L, DiceMath.tumbleMillis(0f))
    }

    @Test
    fun `tumble steps add up, start at fifty and slow down`() {
        listOf(600L, 601L, 777L, 1460L, 1800L, 3000L, 50L, 120L).forEach { total ->
            val steps = DiceMath.tumbleSteps(total)
            assertEquals("total $total: $steps", total, steps.sum())
            assertEquals(DiceMath.TUMBLE_FIRST_STEP_MILLIS, steps.first())
            steps.dropLast(1).zipWithNext().forEach { (a, b) -> assertTrue("total $total: $steps", b >= a) }
            steps.dropLast(1).forEach { assertTrue("total $total: $steps", it <= DiceMath.TUMBLE_MAX_STEP_MILLIS) }
        }
    }

    @Test
    fun `tumble steps never end on a flash`() {
        listOf(600L, 777L, 1800L, 3000L).forEach { total ->
            val steps = DiceMath.tumbleSteps(total)
            assertTrue("total $total: $steps", steps.last() >= steps[steps.lastIndex - 1])
        }
        assertEquals(listOf(30L), DiceMath.tumbleSteps(30))
        assertEquals(emptyList<Long>(), DiceMath.tumbleSteps(0))
    }

    @Test
    fun `formats single, several and coin results`() {
        assertEquals("4", DiceMath.formatSum(listOf(4)))
        assertEquals("4 + 2 = 6", DiceMath.formatSum(listOf(4, 2)))
        assertEquals("4 + 2 + 6 = 12", DiceMath.formatSum(listOf(4, 2, 6)))
        assertEquals("4 + 2 + 6", DiceMath.formatTerms(listOf(4, 2, 6)))
        assertEquals("1", DiceMath.formatSum(listOf(1)))
        assertEquals(12, DiceMath.total(listOf(4, 2, 6)))
    }

    @Test
    fun `formats intensity in g and tumble seconds`() {
        assertEquals("1.0", DiceMath.formatIntensityG(9.80665f))
        assertEquals("0.4", DiceMath.formatIntensityG(4f))
        assertEquals("1.5", DiceMath.formatSeconds(1460))
        assertEquals("0.6", DiceMath.formatSeconds(600))
        assertEquals("3.0", DiceMath.formatSeconds(3000))
    }
}
