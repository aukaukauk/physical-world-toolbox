package dev.toolbox.feature.readerprobe

import dev.toolbox.core.nfc.hce.PollFrame
import dev.toolbox.feature.nfc.compareHexPreviews
import dev.toolbox.feature.nfc.hexPreview
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PollingTrackerTest {
    private fun period(times: List<Long>) = PollingTracker.cyclePeriodMicros(times.size) { times[it] }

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
        assertEquals(ReaderGuess.PAYMENT, s.guess)
        assertEquals(20, s.total)
    }

    @Test fun `adding F frames adds F to the types`() {
        val frames = alternatingAb(20) + frame('F', sensf, 20 * 76_000L)
        val s = PollingTracker().feed(frames).snapshot(0L)
        assertEquals(listOf('A', 'B', 'F'), s.types)
        assertEquals(ReaderGuess.UNIVERSAL, s.guess)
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
    }

    @Test fun `two frames are not enough for a period`() {
        val s = PollingTracker().feed(alternatingAb(2)).snapshot(0L)
        assertNull(s.periodMicros)
        // 帧太少，可能还没听全一轮：先不猜
        assertNull(s.guess)
    }

    @Test fun `a long gap among the cycle starts does not move the median`() {
        val starts = listOf(0L, 152_000, 304_000, 5_304_000, 5_456_000, 5_608_000, 5_760_000)
        assertEquals(152_000L, period(starts))
    }

    @Test fun `a timestamp going backwards drops that gap`() {
        val starts = listOf(0L, 152_000, 304_000, 250_000, 402_000, 554_000)
        assertEquals(152_000L, period(starts))
    }

    @Test fun `the period uses only the last 15 gaps`() {
        val slow = (0..20).map { it * 300_000L }
        val fast = (1..15).map { slow.last() + it * 100_000L }
        assertEquals(100_000L, period(slow + fast))
    }

    @Test fun `field on frames become the cycle start once there are three`() {
        val frames = (0 until 3).flatMap { r ->
            val base = r * 200_000L
            listOf(frame('O', t = base), frame('B', reqb, base + 5_000), frame('A', reqa, base + 10_000), frame('A', reqa, base + 15_000))
        }
        assertEquals(listOf(0, 4, 8), PollingTracker.cycleStarts(frames))
    }

    @Test fun `without field frames the most common card type starts a cycle, ties go to A`() {
        val frames = listOf(frame('B', reqb, t = 0), frame('A', reqa, t = 1), frame('B', reqb, t = 2), frame('A', reqa, t = 3))
        assertEquals(listOf(1, 3), PollingTracker.cycleStarts(frames))
        val moreB = frames + frame('B', reqb, t = 4)
        assertEquals(listOf(0, 2, 4), PollingTracker.cycleStarts(moreB))
        assertTrue(PollingTracker.cycleStarts(listOf(frame('X', t = 0))).isEmpty())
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
        val stale = tracker.snapshot(nowNanos = 3_000_000_000L)
        assertTrue(stale.quiet)
        // 读数和收到的帧仍然留着
        assertEquals(listOf('A', 'B'), stale.types)
        assertEquals(2, stale.kinds.size)
    }

    @Test fun `keeps only the newest 200 frames but counts all`() {
        val tracker = PollingTracker()
        tracker.add((0 until 150).map { frame('A', reqa, it * 1_000L) }, 0L)
        tracker.add((150 until 250).map { frame('B', reqb, it * 1_000L) }, 0L)
        val s = tracker.snapshot(0L)
        assertEquals(250, s.total)
        // 最早留下的是第 50 帧，仍然是 A
        assertEquals(listOf('A', 'B'), s.types)
    }

    @Test fun `old frames beyond 200 are dropped`() {
        val tracker = PollingTracker()
        tracker.add(listOf(frame('F', sensf, 0)), 0L)
        tracker.add((1..200).map { frame('A', reqa, it.toLong()) }, 0L)
        assertEquals(listOf('A'), tracker.snapshot(0L).types)
    }

    @Test fun `each kind of frame is listed once in a fixed order`() {
        val round = listOf(
            frame('O', t = 0), frame('U', "6A02C801", 5), frame('F', sensf, 10), frame('B', reqb, 20), frame('A', "52", 30), frame('A', reqa, 40), frame('X', t = 50),
        )
        val expected = listOf(
            FrameKind('A', FrameLabel(FrameName.REQA), "26"),
            FrameKind('A', FrameLabel(FrameName.WUPA), "52"),
            FrameKind('B', FrameLabel(FrameName.REQB), "05 00 00"),
            FrameKind('F', FrameLabel(FrameName.SENSF_REQ, 0xFFFF), "06 00 FF FF 01 00"),
            FrameKind('U', FrameLabel(FrameName.ECP), "6A 02 C8 01"),
        )
        assertEquals(expected, PollingTracker.kinds(round + round))
        assertEquals(expected, PollingTracker.kinds(round.reversed()))
        // 每帧数据都不一样的读卡器不会把列表撑满
        val changing = (0 until 30).map { frame('U', "%02X".format(it), it.toLong()) }
        assertEquals(PollingTracker.MAX_KINDS, PollingTracker.kinds(changing).size)
    }

    @Test fun `only field switches gives no kinds and no types`() {
        val s = PollingTracker().feed((0 until 8).map { frame(if (it % 2 == 0) 'O' else 'X', t = it * 50_000L) }).snapshot(0L)
        assertTrue(s.hasFrames)
        assertTrue(s.kinds.isEmpty() && s.types.isEmpty())
        assertNull(s.guess)
    }

    @Test fun `guess for each combination`() {
        assertEquals(ReaderGuess.ACCESS, PollingTracker.guess(listOf('A')))
        assertEquals(ReaderGuess.PAYMENT, PollingTracker.guess(listOf('A', 'B')))
        assertEquals(ReaderGuess.UNIVERSAL, PollingTracker.guess(listOf('A', 'B', 'F')))
        assertEquals(ReaderGuess.UNIVERSAL, PollingTracker.guess(listOf('F')))
        assertNull(PollingTracker.guess(listOf('B')))
        assertNull(PollingTracker.guess(emptyList()))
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

    @Test fun `preview order includes truncation and unsigned bytes`() {
        val rng = Random(2107)
        val inputs = buildList {
            for (size in listOf(0, 1, 2, 62, 63, 64, 65, 66, 128)) {
                add(ByteArray(size) { if (it < 64) -128 else size.toByte() })
                add(rng.nextBytes(size))
            }
            for (v in listOf(0, 1, 0x7f, 0x80, 0xfe, 0xff)) add(byteArrayOf(v.toByte()))
        }
        for (a in inputs) for (b in inputs) {
            val shown = hexPreview(a).compareTo(hexPreview(b)).compareTo(0)
            assertEquals(shown, compareHexPreviews(a, b).compareTo(0))
        }
    }

    @Test fun `bounded kinds keep the same rows as full display sorting`() {
        val rng = Random(814)
        val order = "ABFU"
        repeat(60) { batch ->
            val pool = if (batch % 4 == 0) "F" else "ABFUOXZ"
            val frames = List(PollingTracker.MAX_FRAMES) { i ->
                val data = when (i % 5) {
                    0 -> ByteArray(68) { if (it < 64) 0 else i.toByte() }
                    1 -> byteArrayOf(6, 0, -1, -1)
                    else -> rng.nextBytes(rng.nextInt(85))
                }
                PollFrame(pool.random(rng), data, i * 1_000L, i)
            }
            val expected = frames.filter { it.type in order }
                .map { FrameKind(it.type, describe(it), hexPreview(it.data)) }.distinct()
                .sortedWith(compareBy({ order.indexOf(it.type) }, { it.hex })).take(PollingTracker.MAX_KINDS)
            assertEquals(expected, PollingTracker.kinds(frames))
        }
    }

    @Test fun `quiet tick updates only the current snapshot and clear forgets cached data`() {
        val tracker = PollingTracker().feed(alternatingAb(8))
        val first = tracker.snapshot(0)
        val due = PollingTracker.QUIET_NANOS
        assertEquals(first, tracker.snapshot(due))
        val quiet = tracker.snapshot(due + 1)
        assertEquals(first.copy(quiet = true), quiet)
        tracker.add(listOf(frame('F', sensf, 5_000_000)), due + 2)
        val last = tracker.snapshot(due + 2)
        assertEquals(listOf('F'), last.types)
        assertFalse(last.quiet)
        assertEquals(listOf('A', 'B'), first.types)
        tracker.clear()
        assertEquals(ProbeSummary(), tracker.snapshot(due + 4))
        assertEquals(9, last.total)
    }

    @Test fun `median of even and odd counts`() {
        assertNull(PollingTracker.median(intArrayOf(), 0))
        assertEquals(140, PollingTracker.median(intArrayOf(160, 120, 140, 0), 3))
        assertEquals(130, PollingTracker.median(intArrayOf(120, 140), 2))
    }
}
