package dev.toolbox.feature.battery

import dev.toolbox.core.source.battery.BatteryPlugged
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatteryState
import dev.toolbox.core.source.battery.BatteryStatus
import dev.toolbox.core.source.battery.CurrentDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryToolModelTest {

    private val sec = 1_000_000_000L

    private fun sample(
        t: Long,
        ma: Float? = -400f,
        v: Float? = 4.0f,
        level: Int? = 76,
        temp: Float? = 30f,
        dir: CurrentDirection = CurrentDirection.DISCHARGING,
    ) = BatterySample(t, ma, v, level, temp, dir)

    // ── 功率的正负号 ──

    @Test
    fun `signed power follows the current`() {
        assertEquals(-1.6f, signedPower(4.0f, -400f)!!, 1e-4f)
        assertEquals(2.0f, signedPower(4.0f, 500f)!!, 1e-4f)
        assertEquals(0f, signedPower(4.0f, 0f)!!, 0f)
        assertNull(signedPower(null, 100f))
        assertNull(signedPower(4f, null))
    }

    // ── 本次统计 ──

    @Test
    fun `session integrates charge and energy over contiguous readings`() {
        var s = SessionStats()
        // 放电 400 mA、4 V，每秒一条，共 3600 秒 → 400 mAh、1.6 Wh
        for (i in 0..3600) s = s.add(sample(i * sec))
        assertEquals(3600 * sec, s.coveredNanos)
        assertEquals(400.0, s.drainedMilliAmpHours, 1e-6)
        assertEquals(1.6, s.drainedWattHours, 1e-6)
        assertEquals(0.0, s.chargedMilliAmpHours, 0.0)
        assertEquals(-1.6f, s.averageWatts!!, 1e-4f)
        assertEquals(1.6f, s.peakDrainWatts!!, 1e-4f)
        assertNull(s.peakChargeWatts)
        assertEquals(0, s.interruptions)
    }

    @Test
    fun `gaps are skipped and counted`() {
        var s = SessionStats()
        s = s.add(sample(0))
        s = s.add(sample(1 * sec))
        // 退到后台一分钟
        s = s.add(sample(61 * sec, ma = 600f, dir = CurrentDirection.CHARGING))
        s = s.add(sample(62 * sec, ma = 600f, dir = CurrentDirection.CHARGING))
        assertEquals(2 * sec, s.coveredNanos)
        assertEquals(1, s.interruptions)
        // 第一段 1 秒放电 400 mA；中断不积分；第二段 1 秒充电 600 mA
        assertEquals(400.0 / 3600, s.drainedMilliAmpHours, 1e-9)
        assertEquals(600.0 / 3600, s.chargedMilliAmpHours, 1e-9)
        assertEquals(2.4f, s.peakChargeWatts!!, 1e-4f)
        // 平均功率按有功率的时间加权：(−1.6 + 2.4) / 2
        assertEquals(0.4f, s.averageWatts!!, 1e-4f)
    }

    @Test
    fun `session tracks level change and temperature range, tolerates missing values`() {
        var s = SessionStats()
        assertTrue(s.isEmpty)
        assertNull(s.averageWatts)
        assertNull(s.levelChange)
        s = s.add(sample(0, level = 80, temp = 29.5f))
        s = s.add(sample(sec, ma = null, level = null, temp = null))
        s = s.add(sample(2 * sec, level = 78, temp = 31.0f))
        assertFalse(s.isEmpty)
        assertEquals(-2, s.levelChange)
        assertEquals(29.5f, s.minCelsius!!, 0f)
        assertEquals(31.0f, s.maxCelsius!!, 0f)
        // 中间那条没有电流：它后面那一秒不积分电荷
        assertEquals(400.0 / 3600, s.drainedMilliAmpHours, 1e-9)
    }

    @Test
    fun `time going backwards does not integrate`() {
        var s = SessionStats().add(sample(10 * sec)).add(sample(5 * sec))
        assertEquals(0L, s.coveredNanos)
        s = s.add(sample(6 * sec))
        assertEquals(sec, s.coveredNanos)
    }

    // ── 平均电流 ──

    @Test
    fun `current trend needs thirty seconds and resets on direction change or gap`() {
        val trend = CurrentTrend()
        for (i in 0..29) trend.add(sample(i * sec, ma = -300f))
        assertNull(trend.averageMilliAmps)
        trend.add(sample(30 * sec, ma = -300f))
        assertEquals(-300f, trend.averageMilliAmps!!, 1e-3f)
        // 插上电源：从头攒
        trend.add(sample(31 * sec, ma = 900f, dir = CurrentDirection.CHARGING))
        assertNull(trend.averageMilliAmps)
        for (i in 32..61) trend.add(sample(i * sec, ma = 900f, dir = CurrentDirection.CHARGING))
        assertEquals(900f, trend.averageMilliAmps!!, 1e-3f)
        // 中断：从头攒
        trend.add(sample(100 * sec, ma = 900f, dir = CurrentDirection.CHARGING))
        assertNull(trend.averageMilliAmps)
        assertEquals(0L, trend.coveredNanos)
    }

    @Test
    fun `current trend keeps only the last five minutes`() {
        val trend = CurrentTrend()
        for (i in 0..299) trend.add(sample(i * sec, ma = -100f))
        for (i in 300..900) trend.add(sample(i * sec, ma = -500f))
        assertEquals(-500f, trend.averageMilliAmps!!, 1e-3f)
        assertEquals(300 * sec, trend.coveredNanos)
    }

    @Test
    fun `current trend skips readings without current`() {
        val trend = CurrentTrend()
        trend.add(sample(0, ma = null))
        assertEquals(0L, trend.coveredNanos)
    }

    @Test
    fun `level trend needs two points and two minutes`() {
        var t = LevelTrend()
        t = t.add(sample(0, level = 80))
        t = t.add(sample(60 * sec, level = 78))
        assertNull(t.percentPerHour) // 不到两分钟
        t = t.add(sample(600 * sec, level = 79))
        assertNull(t.percentPerHour) // 只变了 1
        t = t.add(sample(720 * sec, level = 78))
        // 12 分钟掉 2% → 每小时 −10%
        assertEquals(-10f, t.percentPerHour!!, 1e-3f)
        // 换方向重新开始
        t = t.add(sample(721 * sec, level = 78, dir = CurrentDirection.CHARGING))
        assertNull(t.percentPerHour)
    }

    // ── 估算 ──

    private fun input(
        dir: CurrentDirection = CurrentDirection.DISCHARGING,
        status: BatteryStatus? = BatteryStatus.DISCHARGING,
        level: Int? = 50,
        counter: Int? = 2_000_000,
        avg: Float? = -500f,
        collecting: Boolean = false,
        rate: Float? = null,
        system: Long? = null,
    ) = EstimateInput(dir, status, level, counter, avg, collecting, rate, system)

    @Test
    fun `remaining charge accepts micro and milli amp hours by plausible capacity`() {
        // 2,000,000 µAh 在 50% → 满电 4000 mAh，像手机
        assertEquals(2000.0, BatteryEstimator.remainingMilliAmpHours(2_000_000, 50)!!, 1e-9)
        // 2000 按微安时算满电只有 4 mAh，按毫安时算 4000 mAh
        assertEquals(2000.0, BatteryEstimator.remainingMilliAmpHours(2000, 50)!!, 1e-9)
        // 两种都不像
        assertNull(BatteryEstimator.remainingMilliAmpHours(50, 50))
        assertNull(BatteryEstimator.remainingMilliAmpHours(2_000_000, null))
        assertNull(BatteryEstimator.remainingMilliAmpHours(2_000_000, 2))
        assertNull(BatteryEstimator.remainingMilliAmpHours(null, 50))
        assertNull(BatteryEstimator.remainingMilliAmpHours(0, 50))
    }

    @Test
    fun `empty time is remaining charge over average discharge`() {
        val e = BatteryEstimator.estimate(input()) as BatteryEstimate.Time
        assertEquals(EstimateTarget.EMPTY, e.target)
        assertEquals(EstimateBasis.CURRENT, e.basis)
        // 2000 mAh ÷ 500 mA = 4 小时
        assertEquals(4 * 3_600_000L, e.millis)
        assertFalse(e.capped)
    }

    @Test
    fun `full time is missing charge over average charge current`() {
        val e = BatteryEstimator.estimate(
            input(dir = CurrentDirection.CHARGING, status = BatteryStatus.CHARGING, avg = 1000f, system = 999L),
        ) as BatteryEstimate.Time
        assertEquals(EstimateTarget.FULL, e.target)
        assertEquals(EstimateBasis.CURRENT, e.basis)
        // 满电 4000，还差 2000 mAh ÷ 1000 mA = 2 小时
        assertEquals(2 * 3_600_000L, e.millis)
    }

    @Test
    fun `falls back to level rate, then to the system estimate`() {
        val byLevel = BatteryEstimator.estimate(input(counter = null, avg = null, rate = -10f)) as BatteryEstimate.Time
        assertEquals(EstimateBasis.LEVEL, byLevel.basis)
        assertEquals(5 * 3_600_000L, byLevel.millis) // 50% ÷ 10%/h

        val bySystem = BatteryEstimator.estimate(
            input(dir = CurrentDirection.CHARGING, status = BatteryStatus.CHARGING, counter = null, avg = null, system = 1_800_000L),
        ) as BatteryEstimate.Time
        assertEquals(EstimateBasis.SYSTEM, bySystem.basis)
        assertEquals(1_800_000L, bySystem.millis)
    }

    @Test
    fun `pending reasons`() {
        assertEquals(
            BatteryEstimate.Pending(EstimateTarget.EMPTY, EstimatePending.COLLECTING),
            BatteryEstimator.estimate(input(avg = null, collecting = true)),
        )
        assertEquals(
            BatteryEstimate.Pending(EstimateTarget.EMPTY, EstimatePending.WAITING_FOR_LEVEL),
            BatteryEstimator.estimate(input(counter = null, avg = -500f)),
        )
        // 充电状态，但平均电流是负的（耗电比充电器给的多）
        assertEquals(
            BatteryEstimate.Pending(EstimateTarget.FULL, EstimatePending.NO_NET_FLOW),
            BatteryEstimator.estimate(input(dir = CurrentDirection.CHARGING, status = BatteryStatus.CHARGING, avg = -50f)),
        )
        // 电流太小
        assertEquals(
            BatteryEstimate.Pending(EstimateTarget.EMPTY, EstimatePending.NO_NET_FLOW),
            BatteryEstimator.estimate(input(avg = -5f)),
        )
    }

    @Test
    fun `full, not applicable and capped`() {
        assertEquals(BatteryEstimate.Full, BatteryEstimator.estimate(input(status = BatteryStatus.FULL)))
        assertEquals(
            BatteryEstimate.Full,
            BatteryEstimator.estimate(input(dir = CurrentDirection.CHARGING, status = BatteryStatus.CHARGING, level = 100, avg = 100f)),
        )
        assertEquals(
            BatteryEstimate.NotApplicable,
            BatteryEstimator.estimate(input(dir = CurrentDirection.UNKNOWN, status = BatteryStatus.NOT_CHARGING)),
        )
        // 2000 mAh ÷ 21 mA ≈ 95 小时 → 超过两天
        val capped = BatteryEstimator.estimate(input(avg = -21f)) as BatteryEstimate.Time
        assertTrue(capped.capped)
        assertEquals(ESTIMATE_CAP_MILLIS, capped.millis)
    }

    // ── 充电器 ──

    @Test
    fun `charger rating from broadcast extras`() {
        val pd = chargerRating(BatteryState(maxChargingMicroAmps = 3_000_000, maxChargingMicroVolts = 9_000_000))!!
        assertEquals(27f, pd.watts, 1e-3f)
        assertFalse(pd.assumedVolts)
        val usb = chargerRating(BatteryState(maxChargingMicroAmps = 500_000))!!
        assertEquals(2.5f, usb.watts, 1e-3f)
        assertTrue(usb.assumedVolts)
        // 报成毫安的
        assertEquals(10f, chargerRating(BatteryState(maxChargingMicroAmps = 2000, maxChargingMicroVolts = 5_000_000))!!.watts, 1e-3f)
        assertNull(chargerRating(BatteryState()))
        // 不像充电器
        assertNull(chargerRating(BatteryState(maxChargingMicroAmps = 40)))
    }

    // ── 写法 ──

    @Test
    fun `duration text`() {
        assertEquals(DurationText.UnderMinute, durationText(20_000L))
        assertEquals(DurationText.Minutes(1), durationText(45_000L))
        assertEquals(DurationText.Minutes(59), durationText(59 * 60_000L))
        assertEquals(DurationText.HoursMinutes(1, 0), durationText(60 * 60_000L))
        assertEquals(DurationText.HoursMinutes(3, 25), durationText((3 * 60 + 25) * 60_000L))
        assertEquals(DurationText.OverDays(2), durationText(ESTIMATE_CAP_MILLIS, capped = true))
    }

    @Test
    fun `clock text`() {
        assertEquals("0:00", clockText(0))
        assertEquals("3:25", clockText(205 * sec))
        assertEquals("1:02:03", clockText(3723 * sec))
    }

    @Test
    fun `signed level change`() {
        assertEquals("+3", BatteryFormat.signedInt(3))
        assertEquals("−1", BatteryFormat.signedInt(-1))
        assertEquals("0", BatteryFormat.signedInt(0))
        assertEquals("−1.70", BatteryFormat.watts(-1.7f))
    }

    // ── 曲线 ──

    @Test
    fun `power trail breaks at gaps and missing current`() {
        val trail = PowerTrail(capacity = 16, windowMillis = 600_000L)
        trail.add(0, 1f)
        trail.add(sec, 2f)
        trail.add(10 * sec, 3f) // 中断 9 秒：先插一个断点
        var snap = trail.snapshot()
        assertEquals(4, snap.size)
        assertTrue(snap.watts[2].isNaN())
        assertEquals(1_001L, snap.timesMillis[2])
        assertEquals(3f, snap.watts[3], 0f)
        trail.add(11 * sec, null) // 这一条没有电流：断开一次
        trail.add(12 * sec, null) // 连续没有不重复插
        trail.add(13 * sec, 4f)
        snap = trail.snapshot()
        assertEquals(6, snap.size)
        assertTrue(snap.watts[4].isNaN())
        assertEquals(4f, snap.watts[5], 0f)
    }

    @Test
    fun `power trail keeps the window plus one point and clears on time reversal`() {
        val trail = PowerTrail(capacity = 64, windowMillis = 10_000L)
        for (i in 0..20) trail.add(i * sec, i.toFloat())
        val snap = trail.snapshot()
        // 窗口 [10 s, 20 s]：正好在左边缘的 10 s 就是「左边那一个点」，共 11 个
        assertEquals(11, snap.size)
        assertEquals(10_000L, snap.timesMillis[0])
        trail.add(5 * sec, 1f)
        assertEquals(1, trail.snapshot().size)
    }

    @Test
    fun `power trail overwrites the oldest when full`() {
        val trail = PowerTrail(capacity = 4, windowMillis = 600_000L)
        for (i in 0..5) trail.add(i * 250_000_000L, i.toFloat())
        val snap = trail.snapshot()
        assertEquals(4, snap.size)
        assertEquals(2f, snap.watts[0], 0f)
        assertEquals(5f, snap.watts[3], 0f)
    }

    // ── 会话 ──

    @Test
    fun `session wires statistics, estimate and trail together`() {
        val session = BatterySession()
        val state = BatteryState(
            levelPercent = 50,
            status = BatteryStatus.DISCHARGING,
            plugged = BatteryPlugged.NONE,
            voltageVolts = 4f,
        )
        var view: SessionView? = null
        for (i in 0..120) {
            view = session.add(BatteryReading(-500f, state, i * 250_000_000L, chargeCounterMicroAmpHours = 2_000_000))
        }
        val v = view!!
        assertEquals(30 * sec, v.stats.coveredNanos)
        assertEquals(121, v.trail.size)
        val e = v.estimate as BatteryEstimate.Time
        assertEquals(EstimateBasis.CURRENT, e.basis)
        assertEquals(4 * 3_600_000L, e.millis)
        session.resetStats()
        val after = session.add(BatteryReading(-500f, state, 121 * 250_000_000L, chargeCounterMicroAmpHours = 2_000_000))
        assertEquals(0L, after.stats.coveredNanos)
        // 趋势和曲线不清
        assertTrue(after.estimate is BatteryEstimate.Time)
        assertEquals(122, after.trail.size)
    }

    @Test
    fun `the curve window grows with the data up to ten minutes`() {
        assertEquals(TRAIL_MIN_WINDOW_MILLIS, trailWindowMillis(null, null))
        assertEquals(TRAIL_MIN_WINDOW_MILLIS, trailWindowMillis(1_000L, 3_000L))
        assertEquals(90_000L, trailWindowMillis(1_000L, 91_000L))
        assertEquals(TRAIL_WINDOW_MILLIS, trailWindowMillis(0L, 700_000L))
    }
}
