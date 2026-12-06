package dev.toolbox.feature.readerprobe

import dev.toolbox.core.nfc.hce.PollFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PollingTrackerTest {
    private fun frame(type: Char, data: String = "", t: Long, gain: Int = -1) = PollFrame(type, data.hexToByteArray(), t, gain)

    private val reqa = "26"
    private val reqb = "050000"
    private val sensf = "0600FFFF0100"

    /** A、B 交替，每 76 ms 一帧。 */
    private fun alternatingAb(count: Int, from: Long = 0L): List<PollFrame> = (0 until count).map { i ->
        val t = from + i * 76_000L
        if (i % 2 == 0) frame('A', reqa, t) else frame('B', reqb, t)
    }

    private fun PollingTracker.feed(frames: List<PollFrame>, arrival: Long = 0L) = apply { add(frames, arrival) }

    @Test fun `alternating A and B every 76 ms gives a 152 ms cycle`() {
        val s = PollingTracker().feed(alternatingAb(20)).snapshot(0L)
        assertEquals(listOf('A', 'B'), s.types)
        assertEquals(152_000.0, s.periodMicros!!.toDouble(), 1_000.0)
        assertEquals(listOf('A', 'B'), s.order)
        // 20 帧落在 3 秒的窗里
        assertEquals(20 / 3.0, s.framesPerSecond, 1e-9)
        assertNull(s.field)
        assertEquals(listOf(Clue.A_AND_B), s.clues)
        assertEquals(20, s.total)
    }

    @Test fun `adding F frames adds F to the types`() {
        val frames = alternatingAb(20) + frame('F', sensf, 20 * 76_000L)
        val s = PollingTracker().feed(frames).snapshot(0L)
        assertEquals(listOf('A', 'B', 'F'), s.types)
        assertEquals(listOf(Clue.FELICA), s.clues)
    }

    @Test fun `a pulsed field cycle of 230 ms with jitter`() {
        val jitter = listOf(-5, 3, -2, 5, 0, -4, 4, -1, 2, -3, 1, -5)
        val frames = ArrayList<PollFrame>()
        repeat(12) { round ->
            val base = round * 230_000L + jitter[round] * 1_000L
            frames += frame('O', t = base)
            frames += frame('A', reqa, base + 10_000)
            frames += frame('B', reqb, base + 30_000)
            frames += frame('F', sensf, base + 50_000)
            frames += frame('X', t = base + 80_000)
        }
        val s = PollingTracker().feed(frames).snapshot(0L)
        assertEquals(230_000.0, s.periodMicros!!.toDouble(), 5_000.0)
        assertEquals(listOf('A', 'B', 'F'), s.order)
        assertEquals(FieldMode.PULSED, s.field)
    }

    @Test fun `two frames are not enough for a period`() {
        val s = PollingTracker().feed(alternatingAb(2)).snapshot(0L)
        assertNull(s.periodMicros)
        assertNull(s.order)
    }

    @Test fun `a long gap among the cycle starts does not move the median`() {
        val starts = listOf(0L, 152_000, 304_000, 5_304_000, 5_456_000, 5_608_000, 5_760_000)
        assertEquals(152_000L, PollingTracker.cyclePeriodMicros(starts))
    }

    @Test fun `a timestamp going backwards drops that gap`() {
        val starts = listOf(0L, 152_000, 304_000, 250_000, 402_000, 554_000)
        assertEquals(152_000L, PollingTracker.cyclePeriodMicros(starts))
    }

    @Test fun `the period uses only the last 15 gaps`() {
        val slow = (0..20).map { it * 300_000L }
        val fast = (1..15).map { slow.last() + it * 100_000L }
        assertEquals(100_000L, PollingTracker.cyclePeriodMicros(slow + fast))
    }

    @Test fun `field on frames become the cycle start once there are three`() {
        val frames = (0 until 3).flatMap { r ->
            val base = r * 200_000L
            listOf(frame('O', t = base), frame('B', reqb, base + 5_000), frame('A', reqa, base + 10_000), frame('A', reqa, base + 15_000))
        }
        assertEquals(listOf(0, 4, 8), PollingTracker.cycleStarts(frames))
        val s = PollingTracker().feed(frames).snapshot(0L)
        assertEquals(listOf('B', 'A'), s.order)
    }

    @Test fun `without field frames the most common card type starts a cycle, ties go to A`() {
        val frames = listOf(frame('B', reqb, t = 0), frame('A', reqa, t = 1), frame('B', reqb, t = 2), frame('A', reqa, t = 3))
        assertEquals(listOf(1, 3), PollingTracker.cycleStarts(frames))
        val moreB = frames + frame('B', reqb, t = 4)
        assertEquals(listOf(0, 2, 4), PollingTracker.cycleStarts(moreB))
        assertTrue(PollingTracker.cycleStarts(listOf(frame('X', t = 0))).isEmpty())
    }

    @Test fun `field mode`() {
        val withOff = PollingTracker().feed(listOf(frame('O', t = 0), frame('A', reqa, 10), frame('X', t = 20))).snapshot(0L)
        assertEquals(FieldMode.PULSED, withOff.field)
        val onOnly = PollingTracker().feed(listOf(frame('O', t = 0), frame('A', reqa, 10))).snapshot(0L)
        assertEquals(FieldMode.STEADY, onOnly.field)
        val none = PollingTracker().feed(listOf(frame('A', reqa, 0))).snapshot(0L)
        assertNull(none.field)
    }

    @Test fun `gain is the median of reported values`() {
        val none = PollingTracker().feed(listOf(frame('A', reqa, 0, -1), frame('A', reqa, 10, -1))).snapshot(0L)
        assertNull(none.gain)
        val some = PollingTracker().feed(
            listOf(frame('A', reqa, 0, 120), frame('A', reqa, 10, -1), frame('A', reqa, 20, 140), frame('A', reqa, 30, 160)),
        ).snapshot(0L)
        assertEquals(140, some.gain)
    }

    @Test fun `only frames within 3 seconds of the newest count as recent`() {
        val old = listOf(frame('F', sensf, 0))
        val s = PollingTracker().feed(old + alternatingAb(4, from = 3_500_000L)).snapshot(0L)
        assertEquals(listOf('A', 'B'), s.types)
        assertEquals(5, s.total)
    }

    @Test fun `no reader nearby once the last batch is older than 1_5 seconds`() {
        val tracker = PollingTracker().feed(alternatingAb(10), arrival = 1_000_000_000L)
        val fresh = tracker.snapshot(nowNanos = 2_000_000_000L)
        assertFalse(fresh.quiet)
        assertTrue(fresh.framesPerSecond > 0)
        val stale = tracker.snapshot(nowNanos = 3_000_000_000L)
        assertTrue(stale.quiet)
        assertEquals(0.0, stale.framesPerSecond, 0.0)
        // 读数和帧列表仍然留着
        assertEquals(listOf('A', 'B'), stale.types)
        assertEquals(10, stale.rows.size)
    }

    @Test fun `keeps only the newest 200 frames but counts all`() {
        val tracker = PollingTracker()
        tracker.add((0 until 150).map { frame('A', reqa, it * 1_000L) }, 0L)
        tracker.add((150 until 250).map { frame('B', reqb, it * 1_000L) }, 0L)
        val s = tracker.snapshot(0L)
        assertEquals(250, s.total)
        // 最早留下的是第 50 帧，仍然是 A
        assertEquals(listOf('A', 'B'), s.types)
        assertEquals(PollingTracker.MAX_ROWS, s.rows.size)
        // 每毫秒一帧：留下的 200 帧只覆盖 0.2 秒，按实际覆盖的时长算
        assertEquals(1000.0, s.framesPerSecond, 10.0)
    }

    @Test fun `frames per second is not capped when 200 frames span less than 3 seconds`() {
        // A、B 交替，每 6 ms 一帧，共 6 秒：每秒约 167 帧
        val fast = (0 until 1000).map { i -> if (i % 2 == 0) frame('A', reqa, i * 6_000L) else frame('B', reqb, i * 6_000L) }
        assertEquals(1_000_000.0 / 6_000, PollingTracker().feed(fast).snapshot(0L).framesPerSecond, 2.0)
        // 每 40 ms 一轮「场开 A B 场关」，共 6 秒：寻卡帧每秒 50 个，场开关不算
        val rounds = (0 until 150).flatMap { r ->
            val base = r * 40_000L
            listOf(frame('O', t = base), frame('A', reqa, base + 10_000), frame('B', reqb, base + 20_000), frame('X', t = base + 30_000))
        }
        assertEquals(50.0, PollingTracker().feed(rounds).snapshot(0L).framesPerSecond, 1.0)
    }

    @Test fun `old frames beyond 200 are dropped`() {
        val tracker = PollingTracker()
        tracker.add(listOf(frame('F', sensf, 0)), 0L)
        tracker.add((1..200).map { frame('A', reqa, it.toLong()) }, 0L)
        assertEquals(listOf('A'), tracker.snapshot(0L).types)
    }

    @Test fun `rows are newest first with the gap to the previous frame`() {
        val s = PollingTracker().feed(listOf(frame('A', reqa, 0), frame('B', reqb, 76_000), frame('A', "52", 60_000))).snapshot(0L)
        val rows = s.rows
        assertEquals(3, rows.size)
        assertEquals('A', rows[0].type)
        assertEquals(FrameLabel(FrameName.WUPA), rows[0].label)
        // 时间戳倒退：不给间隔
        assertNull(rows[0].gapMicros)
        assertEquals(76_000L, rows[1].gapMicros)
        assertEquals("050000", rows[1].hex)
        assertNull(rows[2].gapMicros)
    }

    @Test fun `at most 40 rows`() {
        val s = PollingTracker().feed(alternatingAb(100)).snapshot(0L)
        assertEquals(40, s.rows.size)
        assertEquals(99 * 76_000L - 98 * 76_000L, s.rows.first().gapMicros)
    }

    @Test fun `clear forgets everything`() {
        val tracker = PollingTracker().feed(alternatingAb(10), arrival = 5L)
        tracker.clear()
        val s = tracker.snapshot(10_000_000_000L)
        assertFalse(s.hasFrames)
        assertFalse(s.quiet)
        assertEquals(ProbeSummary(), s)
    }

    @Test fun `describe recognises the standard polling frames`() {
        assertEquals(FrameLabel(FrameName.REQA), describe(frame('A', "26", 0)))
        assertEquals(FrameLabel(FrameName.WUPA), describe(frame('A', "52", 0)))
        assertEquals(FrameLabel(FrameName.WUPB), describe(frame('B', "050008", 0)))
        assertEquals(FrameLabel(FrameName.REQB), describe(frame('B', "050000", 0)))
        assertEquals(FrameLabel(FrameName.SENSF_REQ, 0xFFFF), describe(frame('F', "0600FFFF0100", 0)))
        assertEquals(FrameLabel(FrameName.SENSF_REQ, 0xFFFF), describe(frame('F', "00FFFF0100", 0)))
        assertEquals(FrameLabel(FrameName.SENSF_REQ, 0x0003), describe(frame('F', "06000003010F", 0)))
        assertEquals(FrameLabel(FrameName.ECP), describe(frame('U', "6A02C801", 0)))
        assertEquals(FrameLabel(FrameName.FIELD_ON), describe(frame('O', t = 0)))
        assertEquals(FrameLabel(FrameName.FIELD_OFF), describe(frame('X', t = 0)))
    }

    @Test fun `describe does not guess`() {
        assertEquals(FrameLabel(FrameName.OTHER), describe(frame('A', "", 0)))
        assertEquals(FrameLabel(FrameName.OTHER), describe(frame('A', "9320", 0)))
        assertEquals(FrameLabel(FrameName.OTHER), describe(frame('B', "0500", 0)))
        assertEquals(FrameLabel(FrameName.OTHER), describe(frame('F', "06", 0)))
        assertEquals(FrameLabel(FrameName.OTHER), describe(frame('U', "", 0)))
        assertEquals(FrameLabel(FrameName.OTHER), describe(frame('U', "7F", 0)))
        assertEquals(FrameLabel(FrameName.OTHER), describe(frame('Z', "26", 0)))
    }

    @Test fun `clues for each combination`() {
        assertEquals(listOf(Clue.ONLY_A), PollingTracker.clues(listOf('A'), ecp = false))
        assertEquals(listOf(Clue.A_AND_B), PollingTracker.clues(listOf('A', 'B'), ecp = false))
        assertEquals(listOf(Clue.FELICA), PollingTracker.clues(listOf('A', 'B', 'F'), ecp = false))
        assertEquals(listOf(Clue.A_AND_B, Clue.ECP), PollingTracker.clues(listOf('A', 'B'), ecp = true))
        assertEquals(listOf(Clue.NONE_MATCH), PollingTracker.clues(listOf('B'), ecp = false))
        assertEquals(listOf(Clue.NONE_MATCH), PollingTracker.clues(emptyList(), ecp = false))
    }

    @Test fun `an ECP frame adds the clue and counts in the round order`() {
        val frames = (0 until 4).flatMap { r ->
            val base = r * 150_000L
            listOf(frame('A', reqa, base), frame('B', reqb, base + 50_000), frame('U', "6A02C801", base + 100_000))
        }
        val s = PollingTracker().feed(frames).snapshot(0L)
        assertEquals(listOf('A', 'B'), s.types)
        assertEquals(listOf(Clue.A_AND_B, Clue.ECP), s.clues)
        assertEquals(listOf('A', 'B', 'U'), s.order)
        assertEquals(150_000L, s.periodMicros)
    }

    @Test fun `median of even and odd counts`() {
        assertNull(PollingTracker.median(emptyList()))
        assertEquals(140, PollingTracker.median(listOf(160, 120, 140)))
        assertEquals(130, PollingTracker.median(listOf(120, 140)))
    }
}
