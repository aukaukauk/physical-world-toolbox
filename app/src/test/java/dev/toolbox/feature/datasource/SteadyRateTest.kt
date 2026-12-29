package dev.toolbox.feature.datasource

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SteadyRateTest {

    private fun SteadyRate.write(vararg hz: Float): List<Float?> = hz.map(::of)

    @Test
    fun `a rate between two numbers does not flicker`() {
        val rate = SteadyRate()
        assertEquals(List(7) { 63f }, rate.write(62.6f, 62.4f, 62.5f, 62.6f, 62.3f, 63.4f, 62.4f))
    }

    @Test
    fun `jitter around a number leaves it alone`() {
        val rate = SteadyRate()
        rate.of(100f)
        val written = (0 until 600).map { rate.of(if (it % 2 == 0) 98.6f else 101.5f) }
        assertEquals(setOf<Float?>(100f), written.toSet())
    }

    @Test
    fun `a large change is written at once`() {
        val rate = SteadyRate()
        assertEquals(listOf<Float?>(63f, 50f, 200f, 4.5f), rate.write(62.6f, 49.6f, 200.3f, 4.46f))
    }

    @Test
    fun `a small change that lasts is written within a second`() {
        val rate = SteadyRate()
        rate.of(100f)
        val written = (0 until 60).map { rate.of(101.2f) }
        assertEquals(101f, written.last())
        assertTrue(written.indexOf(101f) in 5..40)
        // 换过以后就停住，不再来回
        assertEquals(1, written.zipWithNext().count { (a, b) -> a != b })

        val slow = SteadyRate()
        slow.of(4.46f)
        assertEquals(4.6f, (0 until 60).map { slow.of(4.61f) }.last())
    }

    @Test
    fun `a rate creeping past ten does not stay in single digits`() {
        for ((from, to) in listOf(9.9f to 10.4f, 9.7f to 10.05f, 9.4f to 10.1f)) {
            val rate = SteadyRate()
            rate.of(from)
            assertEquals("$from → $to", 10f, (0 until 60).map { rate.of(to) }.last())
        }
    }

    @Test
    fun `nothing measured writes nothing and the next one starts afresh`() {
        val rate = SteadyRate()
        assertEquals(listOf(63f, null, null, 62f), rate.write(63f).plus(rate.of(null)).plus(rate.of(0f)).plus(rate.of(62.4f)))
    }
}
