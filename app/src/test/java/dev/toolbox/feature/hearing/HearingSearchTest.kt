package dev.toolbox.feature.hearing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class HearingSearchTest {

    /** 一个上限为 [limitHz] 的人答到结束：听得见就答对，听不见时有 [guessing] 的比例硬猜，其余说不知道。 */
    private fun simulate(limitHz: Int, guessing: Double, random: Random): HearingSearch {
        var s = HearingSearch()
        while (!s.finished) {
            val correct = HearingEstimate.chance(HearingReply.CORRECT, s.probeHz, limitHz, guessing)
            val wrong = HearingEstimate.chance(HearingReply.WRONG, s.probeHz, limitHz, guessing)
            val r = random.nextDouble()
            s = s.answer(if (r < correct) HearingReply.CORRECT else if (r < correct + wrong) HearingReply.WRONG else HearingReply.UNSURE)
        }
        return s
    }

    private fun errors(limitHz: Int, guessing: Double, random: Random): List<Int> = List(200) {
        when (val o = simulate(limitHz, guessing, random).outcome!!) {
            HearingOutcome.BelowFloor -> limitHz - 7_500
            is HearingOutcome.Limit -> abs(o.hz - limitHz)
        }
    }.sorted()

    @Test
    fun `starts at 8 kHz and climbs while the answers are right`() {
        var s = HearingSearch()
        assertEquals(8_000, s.probeHz)
        repeat(4) {
            val next = s.answer(HearingReply.CORRECT)
            assertTrue("${next.probeHz}", next.probeHz > s.probeHz)
            s = next
        }
    }

    @Test
    fun `a wrong answer lowers the next question`() {
        var s = HearingSearch()
        repeat(4) { s = s.answer(HearingReply.CORRECT) }
        assertTrue(s.answer(HearingReply.WRONG).probeHz < s.probeHz)
    }

    @Test
    fun `always right ends at the ceiling`() {
        var s = HearingSearch()
        while (!s.finished) s = s.answer(HearingReply.CORRECT)
        assertEquals(HearingOutcome.Limit(20_000, reachedCeiling = true), s.outcome)
    }

    @Test
    fun `always wrong ends below the floor`() {
        var s = HearingSearch()
        while (!s.finished) s = s.answer(HearingReply.WRONG)
        assertEquals(HearingOutcome.BelowFloor, s.outcome)
    }

    @Test
    fun `questions stay on the grid and in range and the test ends in time`() {
        val random = Random(1)
        repeat(300) {
            var s = HearingSearch()
            while (!s.finished) {
                assertTrue("${s.probeHz}", s.probeHz in 8_000..20_000 && s.probeHz % HearingEstimate.STEP_HZ == 0)
                s = s.answer(HearingReply.entries.random(random))
            }
            assertTrue("${s.answers.size}", s.answers.size in HearingSearch.MIN_QUESTIONS..HearingSearch.MAX_QUESTIONS)
        }
    }

    @Test
    fun `not knowing lowers the next question and always not knowing ends below the floor`() {
        var s = HearingSearch()
        repeat(4) { s = s.answer(HearingReply.CORRECT) }
        assertTrue(s.answer(HearingReply.UNSURE).probeHz < s.probeHz)
        var never = HearingSearch()
        while (!never.finished) never = never.answer(HearingReply.UNSURE)
        assertEquals(HearingOutcome.BelowFloor, never.outcome)
    }

    @Test
    fun `guessing does not push the result far off`() {
        val random = Random(7)
        for (limit in listOf(9_000, 12_000, 15_300, 17_800, 19_000)) {
            val errors = errors(limit, guessing = 1.0, random)
            assertTrue("$limit 的中位误差 ${errors[100]}", errors[100] <= 300)
            assertTrue("$limit 的九成误差 ${errors[180]}", errors[180] <= 1_200)
        }
    }

    @Test
    fun `saying so instead of guessing gives a closer result with fewer questions`() {
        val random = Random(7)
        for (limit in listOf(9_000, 12_000, 15_300, 17_800, 19_000)) {
            val errors = errors(limit, guessing = 0.0, random)
            assertTrue("$limit 的九成误差 ${errors[180]}", errors[180] <= 600)
        }
        val honest = List(100) { simulate(15_300, 0.0, random).answers.size }.average()
        val guesser = List(100) { simulate(15_300, 1.0, random).answers.size }.average()
        assertTrue("$honest / $guesser", honest < guesser - 5)
    }

    @Test
    fun `chances of the three replies add up to one`() {
        for (hz in listOf(8_000, 15_000, 20_000)) {
            for (g in listOf(0.0, 0.5, 1.0)) {
                assertEquals(1.0, HearingReply.entries.sumOf { HearingEstimate.chance(it, hz, 15_000, g) }, 1e-9)
            }
        }
        assertEquals(0.5, HearingEstimate.chance(HearingReply.CORRECT, 20_000, 15_000, guessing = 1.0), 1e-3)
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
        while (!s.finished) s = s.answer(HearingReply.WRONG)
        assertSame(s, s.answer(HearingReply.CORRECT))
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
