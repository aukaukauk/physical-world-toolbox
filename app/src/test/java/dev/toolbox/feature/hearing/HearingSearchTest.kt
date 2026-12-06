package dev.toolbox.feature.hearing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HearingSearchTest {

    /** 一个能听到 [limitHz] 及以下的人从头答到尾；返回依次放过的频率和最后的状态。 */
    private fun simulate(limitHz: Int): Pair<List<Int>, HearingSearch> {
        var s = HearingSearch()
        val probes = mutableListOf<Int>()
        while (!s.finished) {
            probes += s.probeHz
            s = s.answer(s.probeHz <= limitHz)
        }
        return probes to s
    }

    @Test
    fun `not hearing 8 kHz ends right away below the floor`() {
        val s = HearingSearch().answer(false)
        assertEquals(HearingOutcome.BelowFloor, s.outcome)
        assertEquals(1, s.asked)
    }

    @Test
    fun `hearing everything walks up to the ceiling`() {
        val (probes, s) = simulate(Int.MAX_VALUE)
        assertEquals(listOf(8_000, 14_000, 17_000, 18_500, 19_250, 19_750), probes)
        assertEquals(HearingOutcome.Limit(19_750, 20_000, reachedCeiling = true), s.outcome)
    }

    @Test
    fun `a listener topping out at 15600 Hz`() {
        val (probes, s) = simulate(15_600)
        assertEquals(listOf(8_000, 14_000, 17_000, 15_500, 16_250, 16_000), probes)
        assertEquals(HearingOutcome.Limit(15_500, 16_000, reachedCeiling = false), s.outcome)
    }

    @Test
    fun `every answer sequence stays on the grid inside the bracket and ends within six questions`() {
        var leaves = 0
        fun walk(s: HearingSearch) {
            if (s.finished) {
                leaves++
                assertTrue("问了 ${s.asked} 次", s.asked <= HearingSearch.MAX_QUESTIONS)
                val outcome = s.outcome
                if (outcome is HearingOutcome.Limit) {
                    val span = outcome.highHz - outcome.lowHz
                    assertTrue("结束时区间 $span", span == 250 || span == 500)
                }
                return
            }
            val low = s.lowHz
            val high = s.highHz
            assertEquals(0, s.probeHz % HearingSearch.GRID_HZ)
            if (low == null || high == null) {
                assertEquals(HearingSearch.FLOOR_HZ, s.probeHz)
            } else {
                assertTrue("${s.probeHz} 不在 $low..$high 之间", s.probeHz > low && s.probeHz < high)
            }
            walk(s.answer(true))
            walk(s.answer(false))
        }
        walk(HearingSearch())
        assertTrue("一共 $leaves 种", leaves in 20..100)
    }

    @Test
    fun `simulated limits from 8 to 20 kHz land inside the reported bracket`() {
        for (limit in 8_000..20_000 step 50) {
            val (_, s) = simulate(limit)
            val outcome = s.outcome as HearingOutcome.Limit
            if (outcome.reachedCeiling) {
                assertTrue("上限 $limit", limit >= outcome.lowHz)
                continue
            }
            assertTrue("上限 $limit → $outcome", outcome.lowHz <= limit && limit < outcome.highHz)
        }
    }

    @Test
    fun `answering after the end changes nothing`() {
        val done = HearingSearch().answer(false)
        assertEquals(done, done.answer(true))
    }

    @Test
    fun `formatting`() {
        assertEquals("15.5", HearingFormat.khz(15_500))
        assertEquals("16.0", HearingFormat.khz(16_000))
        assertEquals("16.25", HearingFormat.khz(16_250))
        assertEquals("15.5", HearingFormat.outcome(HearingOutcome.Limit(15_500, 16_000, reachedCeiling = false)))
        assertEquals("16.25", HearingFormat.outcome(HearingOutcome.Limit(16_250, 16_500, reachedCeiling = false)))
        assertEquals("≥ 19.75", HearingFormat.outcome(HearingOutcome.Limit(19_750, 20_000, reachedCeiling = true)))
        assertNull(HearingFormat.outcome(HearingOutcome.BelowFloor))
        assertNull(HearingFormat.outcome(null))
    }

    @Test
    fun `every grid frequency is shown exactly`() {
        // 格子是 250 Hz：x.25、x.75 kHz 不能四舍五入成 x.3、x.8，「≥」后面也不能比确认过的高
        for (hz in HearingSearch.FLOOR_HZ..HearingSearch.CEIL_HZ step HearingSearch.GRID_HZ) {
            val shown = HearingFormat.khz(hz)
            assertEquals(shown, hz, Math.round(shown.toDouble() * 1000).toInt())
        }
    }

    @Test
    fun `probe rounds half up and keeps one grid step from both ends`() {
        assertEquals(19_750, HearingSearch.probeBetween(19_250, 20_000))
        assertEquals(16_000, HearingSearch.probeBetween(15_500, 16_250))
        assertEquals(8_250, HearingSearch.probeBetween(8_000, 8_500))
        assertFalse(HearingSearch().finished)
    }
}
