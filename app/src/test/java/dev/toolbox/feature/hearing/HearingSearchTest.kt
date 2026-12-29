package dev.toolbox.feature.hearing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class HearingSearchTest {

    /** 一个上限为 [limitHz] 的人答到结束：听得见基本答对，听不见一半靠蒙。 */
    private fun simulate(limitHz: Int, random: Random): HearingSearch {
        var s = HearingSearch()
        while (!s.finished) s = s.answer(random.nextDouble() < HearingEstimate.chanceCorrect(s.probeHz, limitHz))
        return s
    }

    @Test
    fun `starts at 8 kHz and climbs while the answers are right`() {
        var s = HearingSearch()
        assertEquals(8_000, s.probeHz)
        repeat(4) {
            val next = s.answer(true)
            assertTrue("${next.probeHz}", next.probeHz > s.probeHz)
            s = next
        }
    }

    @Test
    fun `a wrong answer lowers the next question`() {
        var s = HearingSearch()
        repeat(4) { s = s.answer(true) }
        assertTrue(s.answer(false).probeHz < s.probeHz)
    }

    @Test
    fun `always right ends at the ceiling`() {
        var s = HearingSearch()
        while (!s.finished) s = s.answer(true)
        assertEquals(HearingOutcome.Limit(20_000, reachedCeiling = true), s.outcome)
    }

    @Test
    fun `always wrong ends below the floor`() {
        var s = HearingSearch()
        while (!s.finished) s = s.answer(false)
        assertEquals(HearingOutcome.BelowFloor, s.outcome)
    }

    @Test
    fun `questions stay on the grid and in range and the test ends in time`() {
        val random = Random(1)
        repeat(300) {
            var s = HearingSearch()
            while (!s.finished) {
                assertTrue("${s.probeHz}", s.probeHz in 8_000..20_000 && s.probeHz % HearingEstimate.STEP_HZ == 0)
                s = s.answer(random.nextBoolean())
            }
            assertTrue("${s.answers.size}", s.answers.size in HearingSearch.MIN_QUESTIONS..HearingSearch.MAX_QUESTIONS)
        }
    }

    @Test
    fun `guessing does not push the result far off`() {
        val random = Random(7)
        for (limit in listOf(9_000, 12_000, 15_300, 17_800, 19_000)) {
            val errors = List(300) {
                when (val o = simulate(limit, random).outcome!!) {
                    HearingOutcome.BelowFloor -> limit - 7_500
                    is HearingOutcome.Limit -> abs(o.hz - limit)
                }
            }.sorted()
            assertTrue("$limit 的中位误差 ${errors[150]}", errors[150] <= 300)
            assertTrue("$limit 的九成误差 ${errors[270]}", errors[270] <= 1_000)
        }
    }

    @Test
    fun `chance runs from almost sure down to a coin flip`() {
        assertEquals(0.97, HearingEstimate.chanceCorrect(8_000, 15_000), 1e-3)
        assertEquals(0.5, HearingEstimate.chanceCorrect(20_000, 15_000), 1e-3)
    }

    @Test
    fun `quantiles of no answers spread over the whole range`() {
        val e = HearingEstimate.of(emptyList())
        assertEquals(14_000, e.quantile(0.5))
        assertTrue(e.quantile(0.1) < e.quantile(0.9))
        assertEquals(21_000, e.quantile(1.1))
    }

    @Test
    fun `answering after the end changes nothing`() {
        var s = HearingSearch()
        while (!s.finished) s = s.answer(false)
        assertSame(s, s.answer(true))
    }

    @Test
    fun `formatting`() {
        assertEquals("15.5", HearingFormat.khz(15_500))
        assertEquals("16.0", HearingFormat.khz(16_000))
        assertEquals("15.3", HearingFormat.outcome(HearingOutcome.Limit(15_300)))
        assertEquals("≥ 20.0", HearingFormat.outcome(HearingOutcome.Limit(20_000, reachedCeiling = true)))
        assertNull(HearingFormat.outcome(HearingOutcome.BelowFloor))
        assertNull(HearingFormat.outcome(null))
    }

    @Test
    fun `every grid frequency is shown exactly`() {
        for (hz in HearingSearch.FLOOR_HZ..HearingSearch.CEIL_HZ step HearingEstimate.STEP_HZ) {
            assertEquals(hz, Math.round(HearingFormat.khz(hz).toDouble() * 1000).toInt())
        }
    }
}
