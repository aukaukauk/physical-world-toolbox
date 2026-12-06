package dev.toolbox.feature.gnsstime

import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.source.gnss.GnssClockData
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.location.GnssLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GnssTimeEngineTest {

    private val ms = 1_000_000L
    private val s = 1_000_000_000L
    private val start = 100 * s

    /** 开机时钟 100 s 时卫星 UTC 是 1_700_000_000 s（闰秒 18 时 GPS 时是下面这个）。 */
    private val utcAtStart = 1_700_000_000L * s
    private val gpsAtStart = 1_384_035_218L * s

    private fun utcAt(ert: Long) = utcAtStart + (ert - start)
    private fun gpsAt(ert: Long) = gpsAtStart + (ert - start)

    /**
     * 手机比卫星快 [fastNanos] 时，在开机时钟 [ert] 之后半毫秒采的墙上时钟：那一刻墙上时钟在毫秒正中，
     * 截断到毫秒的读数加回半毫秒正好是真值。
     */
    private fun sample(ert: Long, fastNanos: Long = 3 * ms): ClockSample {
        val at = ert + 500_000L
        return ClockSample(at, Math.floorDiv(utcAt(at) + fastNanos, ms))
    }

    private fun epoch(
        ert: Long,
        biasUncertainty: Double? = 20.0,
        leap: Int? = 18,
        chipErt: Long? = ert,
        timestamp: Long = chipErt ?: ert,
        fullBias: Boolean = true,
        status: GnssRawStatus = GnssRawStatus.RUNNING,
    ) = GnssMeasurementSnapshot(
        status = status,
        observations = emptyList(),
        agc = emptyList(),
        timestampNanos = timestamp,
        clock = GnssClockData(
            timeNanos = 0L,
            fullBiasNanos = if (fullBias) -gpsAt(ert) else null,
            biasNanos = 0.0,
            biasUncertaintyNanos = biasUncertainty,
            driftNanosPerSecond = -41.3,
            leapSecond = leap,
            elapsedRealtimeNanos = chipErt,
            elapsedRealtimeUncertaintyNanos = 2.5 * ms,
        ),
    )

    private fun status(ert: Long, status: GnssRawStatus) =
        GnssMeasurementSnapshot(status, emptyList(), emptyList(), timestampNanos = ert)

    private fun fix(ert: Long, timeMillis: Long = Math.floorDiv(utcAt(ert), ms)) = GnssLocation(
        latitude = 39.9, longitude = 116.4, accuracyMeters = 3f, altitudeMeters = null, verticalAccuracyMeters = null,
        mslAltitudeMeters = null, mslAltitudeAccuracyMeters = null, speedMetersPerSecond = null,
        speedAccuracyMetersPerSecond = null, bearingDegrees = null, bearingAccuracyDegrees = null,
        provider = "gps", timeMillis = timeMillis, timestampNanos = ert,
    )

    /** 定位成功后连续 [count] 个历元（每秒一个，从 [from] 起），手机快 [fastNanos]。 */
    private fun GnssTimeEngine.lockedEpochs(from: Long, count: Int, fastNanos: Long = 3 * ms) {
        repeat(count) {
            val t = from + it * s
            acceptFix(fix(t), t, sample(t, fastNanos))
            acceptEpoch(epoch(t), t + 50 * ms, sample(t + 50 * ms, fastNanos))
        }
    }

    @Test
    fun `starts waiting and counts the wait`() {
        val e = GnssTimeEngine(start)
        assertEquals(TimePhase.WAITING, e.reading(start).phase)
        val r = e.reading(start + 12 * s + 400 * ms)
        assertEquals(TimePhase.WAITING, r.phase)
        assertEquals(12, r.waitedSeconds)
        assertNull(r.offsetNanos)
        assertFalse(r.hasOffset)
    }

    @Test
    fun `replayed readings from before the start are dropped`() {
        val e = GnssTimeEngine(start)
        assertFalse(e.acceptEpoch(epoch(start - 10 * s), start + ms, sample(start + ms)))
        e.acceptFix(fix(start - 10 * s), start + ms, sample(start + ms))
        val r = e.reading(start + 2 * ms)
        assertNull(r.leapSeconds)
        assertNull(r.gpsWeek)
        assertEquals(TimePhase.WAITING, r.phase)
    }

    @Test
    fun `gps time without a fix is not locked yet but fills the receiver facts`() {
        val e = GnssTimeEngine(start)
        val t = start + 2 * s
        assertFalse(e.acceptEpoch(epoch(t), t, sample(t)))
        val r = e.reading(t)
        assertEquals(TimePhase.WAITING, r.phase)
        assertNull(r.offsetNanos)
        assertEquals(18, r.leapSeconds)
        assertTrue(r.leapReported)
        assertEquals(2288, r.gpsWeek)
        assertEquals(252_820.0, r.towSeconds!!, 1e-9)
        assertEquals(20.0, r.biasUncertaintyNanos!!, 0.0)
        assertEquals(-41.3, r.receiverDriftPpb!!, 0.0)
        assertEquals(true, r.paired)
        assertNull(e.lockedAnchor)
    }

    @Test
    fun `a fresh fix and a small uncertainty lock the clock`() {
        val e = GnssTimeEngine(start)
        e.lockedEpochs(start + s, 12)
        val now = start + 12 * s + 100 * ms
        val r = e.reading(now)
        assertEquals(TimePhase.LOCKED, r.phase)
        assertFalse(r.coarse)
        assertEquals(3 * ms, r.offsetNanos)
        assertEquals(0L, r.jitterNanos)
        assertEquals(2.5 * ms, r.pairUncertaintyNanos!!, 0.0)
        assertEquals(12, r.points.size)
        assertEquals(Math.floorDiv(utcAt(now), ms), r.satelliteUnixMillis)
        assertEquals(TimeAnchor(utcAt(start + 12 * s), start + 12 * s), e.lockedAnchor)
        assertEquals(start + 12 * s + 50 * ms, e.lastLockedNanos)
    }

    @Test
    fun `a large receiver clock uncertainty does not lock`() {
        val e = GnssTimeEngine(start)
        val t = start + s
        e.acceptFix(fix(t), t, sample(t))
        assertFalse(e.acceptEpoch(epoch(t, biasUncertainty = 5_000_000.0), t, sample(t)))
        assertEquals(TimePhase.WAITING, e.reading(t).phase)
        assertTrue(e.acceptEpoch(epoch(t + s, biasUncertainty = 900_000.0), t + s, sample(t + s)))
        assertTrue(e.acceptEpoch(epoch(t + 2 * s, biasUncertainty = null), t + 2 * s, sample(t + 2 * s)))
    }

    @Test
    fun `a stale fix does not lock`() {
        val e = GnssTimeEngine(start)
        e.acceptFix(fix(start + s), start + s, sample(start + s))
        val t = start + 7 * s
        assertFalse(e.acceptEpoch(epoch(t), t, sample(t)))
        assertEquals(TimePhase.WAITING, e.reading(t).phase)
    }

    @Test
    fun `losing the signal keeps the last offset and counts seconds`() {
        val e = GnssTimeEngine(start)
        e.lockedEpochs(start + s, 5)
        val last = start + 5 * s + 50 * ms
        assertEquals(TimePhase.LOCKED, e.reading(last + 5 * s).phase)
        val r = e.reading(last + 8 * s)
        assertEquals(TimePhase.LOST, r.phase)
        assertEquals(8, r.lostSeconds)
        assertEquals(3 * ms, r.offsetNanos)
        assertTrue(r.hasOffset)
        // 信号回来
        e.lockedEpochs(start + 20 * s, 1)
        assertEquals(TimePhase.LOCKED, e.reading(start + 20 * s + 100 * ms).phase)
    }

    @Test
    fun `an unpaired epoch falls back to the arrival time and says so`() {
        val e = GnssTimeEngine(start)
        val t = start + s
        e.acceptFix(fix(t), t, sample(t))
        // 芯片没给配对时刻：快照时间戳是收到回调的时刻
        e.acceptEpoch(epoch(t, chipErt = null, timestamp = t), t + 20 * ms, sample(t + 20 * ms))
        var r = e.reading(t + 30 * ms)
        assertEquals(false, r.paired)
        assertNull(r.pairUncertaintyNanos)
        assertEquals(3 * ms, r.offsetNanos)
        // 芯片给的时刻比现在还晚：不信，用现在
        val bad = start + 2 * s
        e.acceptEpoch(epoch(bad, chipErt = bad + 3 * s), bad, sample(bad))
        r = e.reading(bad)
        assertEquals(false, r.paired)
        assertEquals(TimeAnchor(utcAt(bad), bad), e.anchor)
        // 没配对的历元晚了回调延迟，不拿来排嘀声
        assertNull(e.lockedAnchor)
    }

    @Test
    fun `unpaired epochs late by the callback delay give no millisecond verdict, ticks or network diff`() {
        val e = GnssTimeEngine(start)
        repeat(12) {
            val t = start + (it + 1) * s
            e.acceptFix(fix(t), t, sample(t))
            // 芯片没给配对时刻，回调晚 200 ms 才到：手机其实只快 3 ms
            val arrival = t + 200 * ms
            e.acceptEpoch(epoch(t, chipErt = null, timestamp = arrival), arrival, sample(arrival))
        }
        val now = start + 12 * s + 300 * ms
        e.acceptNetworkTime(Math.floorDiv(utcAt(now), ms) + 4, now + 500_000L)
        val r = e.reading(now)
        assertEquals(TimePhase.LOCKED, r.phase)
        assertTrue(r.unpaired)
        assertEquals(203 * ms, r.offsetNanos)
        // 不按 1 毫秒说「快 203 毫秒」
        assertEquals(OffsetVerdict.UNPAIRED, GnssTimeMath.verdict(r.offsetNanos!!, r.jitterNanos, r.coarse, r.unpaired))
        assertNull(e.lockedAnchor)
        assertNull(r.networkDiffNanos)
        assertFalse(GnssTimeUiState(reading = r).canTick)
    }

    @Test
    fun `network time is hidden while the latest epoch is unpaired`() {
        val e = GnssTimeEngine(start)
        e.lockedEpochs(start + s, 3)
        val t = start + 4 * s
        e.acceptFix(fix(t), t, sample(t))
        e.acceptEpoch(epoch(t, chipErt = null, timestamp = t + 200 * ms), t + 200 * ms, sample(t + 200 * ms))
        e.acceptNetworkTime(Math.floorDiv(utcAt(t), ms) + 4, t + 500_000L)
        assertNull(e.reading(t + 300 * ms).networkDiffNanos)
        // 嘀声还按最后一个配对过的历元排
        assertEquals(TimeAnchor(utcAt(start + 3 * s), start + 3 * s), e.lockedAnchor)
    }

    @Test
    fun `ticks stop a minute after the last paired epoch while unpaired epochs keep the page locked`() {
        val e = GnssTimeEngine(start)
        e.lockedEpochs(start + s, 3)
        val lastPaired = start + 3 * s + 50 * ms
        assertEquals(lastPaired, e.lastPairedLockedNanos)
        // 嘀声在放，之后 61 秒芯片只给没配对的历元：页面还算已对上，嘀声的锚点却不再更新
        val steps = (4..64).map { i ->
            val t = start + i * s
            e.acceptFix(fix(t), t, sample(t))
            val arrival = t + 200 * ms
            assertTrue(e.acceptEpoch(epoch(t, chipErt = null, timestamp = arrival), arrival, sample(arrival)))
            assertEquals(arrival, e.lastLockedNanos)
            GnssTimeTick.step(
                ticking = true,
                pairedEpoch = e.lastPairedLockedNanos == arrival,
                timerTick = false,
                hasPlan = true,
                lastPairedNanos = e.lastPairedLockedNanos,
                nowNanos = arrival,
                autoStop = null,
            )
        }
        val r = e.reading(start + 64 * s + 300 * ms)
        assertEquals(TimePhase.LOCKED, r.phase)
        assertTrue(r.unpaired)
        assertEquals(lastPaired, e.lastPairedLockedNanos)
        assertEquals(TimeAnchor(utcAt(start + 3 * s), start + 3 * s), e.lockedAnchor)
        // 没配对的历元不重排；离最后一个配对过的历元超过 60 秒（第 63 秒那个历元）起停
        assertEquals(List(59) { TickStep(TickAction.NONE, null) }, steps.take(59))
        assertEquals(TickStep(TickAction.STOP, AutoStop.EXPIRED), steps[59])
        assertEquals(TickStep(TickAction.STOP, AutoStop.EXPIRED), steps.last())
    }

    @Test
    fun `a chip time on another time base is not taken for a replay`() {
        val e = GnssTimeEngine(start)
        val t = start + 3 * s
        e.acceptFix(fix(t), t, sample(t))
        // 芯片报的配对时刻比这次开始还早一小时：不可信，也不是重放，按没配对用收到的时刻
        assertTrue(e.acceptEpoch(epoch(t, chipErt = start - 3_600 * s), t, sample(t)))
        val r = e.reading(t)
        assertEquals(false, r.paired)
        assertEquals(2288, r.gpsWeek)
        assertEquals(TimePhase.LOCKED, r.phase)
        assertEquals(3 * ms, r.offsetNanos)
        // 刚订阅那一下送来的、早于开始的照样当重放丢掉
        val replay = GnssTimeEngine(start)
        assertFalse(replay.acceptEpoch(epoch(start - 3_600 * s), start + ms, sample(start + ms)))
        assertNull(replay.reading(start + 2 * ms).gpsWeek)
    }

    @Test
    fun `a system clock change restarts the window`() {
        val e = GnssTimeEngine(start)
        e.lockedEpochs(start + s, 10)
        e.lockedEpochs(start + 11 * s, 1, fastNanos = 203 * ms)
        val r = e.reading(start + 11 * s + 100 * ms)
        assertEquals(203 * ms, r.offsetNanos)
        assertEquals(1, r.points.size)
    }

    @Test
    fun `no raw measurements falls back to the fix time`() {
        val e = GnssTimeEngine(start)
        e.acceptEpoch(status(start + ms, GnssRawStatus.NOT_SUPPORTED), start + ms, null)
        e.acceptFix(fix(start + s), start + s + 10 * ms, sample(start + s + 10 * ms))
        val r = e.reading(start + s + 20 * ms)
        assertEquals(TimePhase.COARSE, r.phase)
        assertTrue(r.coarse)
        assertEquals(3 * ms, r.offsetNanos)
        assertNull(r.leapSeconds)
        assertNull(e.lockedAnchor)
        assertEquals(Math.floorDiv(utcAt(start + s + 20 * ms), ms), r.satelliteUnixMillis)
        // 定位也丢了：保留最后的值
        assertEquals(TimePhase.LOST, e.reading(start + 9 * s).phase)
        assertTrue(e.reading(start + 9 * s).coarse)
    }

    @Test
    fun `ten seconds without gps time also falls back to the fix time`() {
        val e = GnssTimeEngine(start)
        e.acceptEpoch(status(start + ms, GnssRawStatus.STARTING), start + ms, null)
        e.acceptFix(fix(start + 5 * s), start + 5 * s, sample(start + 5 * s))
        assertEquals(TimePhase.WAITING, e.reading(start + 5 * s).phase)
        // 历元来了但没有 fullBias，不算有 GPS 时
        e.acceptEpoch(epoch(start + 8 * s, fullBias = false), start + 8 * s, sample(start + 8 * s))
        e.acceptFix(fix(start + 11 * s), start + 11 * s, sample(start + 11 * s))
        assertEquals(TimePhase.COARSE, e.reading(start + 11 * s).phase)
    }

    @Test
    fun `fine time takes over from coarse and clears the coarse samples`() {
        val e = GnssTimeEngine(start)
        e.acceptEpoch(status(start + ms, GnssRawStatus.NOT_SUPPORTED), start + ms, null)
        e.acceptFix(fix(start + s, timeMillis = Math.floorDiv(utcAt(start + s), ms) - 300), start + s, sample(start + s))
        assertEquals(303 * ms, e.reading(start + s).offsetNanos)
        e.lockedEpochs(start + 2 * s, 1)
        val r = e.reading(start + 2 * s + 100 * ms)
        assertEquals(TimePhase.LOCKED, r.phase)
        assertFalse(r.coarse)
        assertEquals(3 * ms, r.offsetNanos)
        assertEquals(1, r.points.size)
    }

    @Test
    fun `an offset of one second without a reported leap second raises the hint`() {
        val e = GnssTimeEngine(start)
        repeat(3) {
            val t = start + (it + 1) * s
            e.acceptFix(fix(t), t, sample(t, 1_002 * ms))
            e.acceptEpoch(epoch(t, leap = null), t, sample(t, 1_002 * ms))
        }
        val r = e.reading(start + 3 * s)
        assertTrue(r.leapHint)
        assertFalse(r.leapReported)
        assertEquals(18, r.leapSeconds)

        val reported = GnssTimeEngine(start)
        reported.lockedEpochs(start + s, 3, fastNanos = 1_002 * ms)
        assertFalse(reported.reading(start + 3 * s).leapHint)
    }

    @Test
    fun `network time is compared with the running satellite clock`() {
        val e = GnssTimeEngine(start)
        e.acceptNetworkTime(0L, start)
        assertNull(e.reading(start).networkDiffNanos)
        e.lockedEpochs(start + s, 1)
        val t = start + 4 * s
        // 在毫秒正中读到的网络对时：截断后加回半毫秒
        e.acceptNetworkTime(Math.floorDiv(utcAt(t), ms) + 4, t + 500_000L)
        assertEquals(4 * ms, e.reading(t).networkDiffNanos)
        e.clearNetworkTime()
        assertNull(e.reading(t).networkDiffNanos)
    }

    @Test
    fun `network time is not compared with an unverified or coarse satellite time`() {
        // 有 GPS 时但还没定位：卫星时间还没对上
        val waiting = GnssTimeEngine(start)
        val t = start + 2 * s
        waiting.acceptEpoch(epoch(t), t, sample(t))
        waiting.acceptNetworkTime(Math.floorDiv(utcAt(t), ms) + 4, t)
        assertEquals(TimePhase.WAITING, waiting.reading(t).phase)
        assertNull(waiting.reading(t).networkDiffNanos)

        // 粗略模式：定位时间只准到 0.1 秒
        val coarse = GnssTimeEngine(start)
        coarse.acceptEpoch(status(start + ms, GnssRawStatus.NOT_SUPPORTED), start + ms, null)
        coarse.acceptFix(fix(start + s), start + s, sample(start + s))
        coarse.acceptNetworkTime(Math.floorDiv(utcAt(start + s), ms) + 4, start + s)
        assertEquals(TimePhase.COARSE, coarse.reading(start + s).phase)
        assertNull(coarse.reading(start + s).networkDiffNanos)
    }

    @Test
    fun `coarse samples within their own noise do not restart the window`() {
        val e = GnssTimeEngine(start)
        e.acceptEpoch(status(start + ms, GnssRawStatus.NOT_SUPPORTED), start + ms, null)
        repeat(6) {
            val t = start + (it + 1) * s
            // 定位时间时早时晚 80 ms
            e.acceptFix(fix(t, timeMillis = Math.floorDiv(utcAt(t), ms) - (it % 2) * 80), t, sample(t))
        }
        val r = e.reading(start + 6 * s)
        assertEquals(TimePhase.COARSE, r.phase)
        assertEquals(6, r.points.size)
        // 真改了时钟（差 2 秒）还是清空
        val t = start + 7 * s
        e.acceptFix(fix(t), t, sample(t, 2_003 * ms))
        assertEquals(1, e.reading(t).points.size)
    }

    @Test
    fun `unpaired epochs within their arrival noise do not restart the window`() {
        val e = GnssTimeEngine(start)
        repeat(6) {
            val t = start + (it + 1) * s
            e.acceptFix(fix(t), t, sample(t))
            // 没配对：用回调到达的时刻，晚 0 或 300 ms 不等，钟差跟着在 3 和 303 ms 之间跳
            val arrival = t + (it % 2) * 300 * ms
            e.acceptEpoch(epoch(t, chipErt = null, timestamp = arrival), arrival, sample(arrival))
        }
        val r = e.reading(start + 6 * s + 400 * ms)
        assertEquals(false, r.paired)
        assertEquals(6, r.points.size)
    }

    @Test
    fun `a locked epoch without a clock sample does not claim a reading yet`() {
        val e = GnssTimeEngine(start)
        val t = start + s
        e.acceptFix(fix(t), t, sample(t))
        assertTrue(e.acceptEpoch(epoch(t), t, null))
        var r = e.reading(t)
        assertEquals(TimePhase.WAITING, r.phase)
        assertFalse(r.hasOffset)
        assertEquals(t, e.lastLockedNanos)
        // 下一个历元采到了系统钟
        e.acceptFix(fix(t + s), t + s, sample(t + s))
        e.acceptEpoch(epoch(t + s), t + s, sample(t + s))
        r = e.reading(t + s)
        assertEquals(TimePhase.LOCKED, r.phase)
        assertTrue(r.hasOffset)
    }

    @Test
    fun `zone offset follows the satellite time`() {
        val e = GnssTimeEngine(start) { 8 * 3_600 }
        assertEquals(0, e.reading(start).zoneOffsetSeconds)
        e.lockedEpochs(start + s, 1)
        assertEquals(8 * 3_600, e.reading(start + s).zoneOffsetSeconds)
    }

    @Test
    fun `tick button and notices follow lock, speaker and route`() {
        val locked = GnssTimeUiState(reading = GnssTimeReading(phase = TimePhase.LOCKED, offsetNanos = 3 * ms))
        assertTrue(locked.canTick)
        assertTrue(locked.tickButtonEnabled)
        assertNull(locked.tickNotice)

        val waiting = GnssTimeUiState()
        assertFalse(waiting.canTick)
        assertFalse(waiting.tickButtonEnabled)

        val noSpeaker = locked.copy(hasSpeaker = false)
        assertFalse(noSpeaker.canTick)
        assertNull(noSpeaker.copy(route = OutputRoute.BLUETOOTH).tickNotice)

        val headphones = locked.copy(route = OutputRoute.WIRED)
        assertFalse(headphones.canTick)
        assertEquals(TickNotice.EXTERNAL, headphones.tickNotice)

        // 没配对：嘀声会晚回调延迟，不让放
        val unpaired = GnssTimeUiState(reading = GnssTimeReading(phase = TimePhase.LOCKED, offsetNanos = 3 * ms, paired = false))
        assertTrue(unpaired.reading.unpaired)
        assertFalse(unpaired.canTick)
        assertFalse(unpaired.tickButtonEnabled)

        // 正在放时总能停，哪怕已经丢了信号
        val lostWhileTicking = GnssTimeUiState(reading = GnssTimeReading(phase = TimePhase.LOST), ticking = true)
        assertFalse(lostWhileTicking.canTick)
        assertTrue(lostWhileTicking.tickButtonEnabled)

        assertEquals(TickNotice.EXPIRED, locked.copy(autoStop = AutoStop.EXPIRED, stopReason = StopReason.FOCUS_LOST).tickNotice)
        assertEquals(TickNotice.STOPPED, locked.copy(stopReason = StopReason.FOCUS_LOST).tickNotice)
        assertNull(locked.copy(stopReason = StopReason.FOCUS_LOST, ticking = true).tickNotice)

        // 放到一半改走耳机被停了：说已停；拔掉耳机回到扬声器后不再提
        val routedAway = locked.copy(route = OutputRoute.BLUETOOTH, autoStop = AutoStop.EXTERNAL)
        assertEquals(TickNotice.ROUTED_AWAY, routedAway.tickNotice)
        assertNull(locked.copy(autoStop = AutoStop.EXTERNAL).tickNotice)
    }
}
