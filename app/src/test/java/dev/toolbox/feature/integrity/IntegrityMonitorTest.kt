package dev.toolbox.feature.integrity

import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.GnssAgc
import dev.toolbox.core.source.gnss.GnssClockData
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssObservation
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.gnss.GnssSnapshot
import dev.toolbox.core.source.gnss.Satellite
import dev.toolbox.core.source.gnss.utcUnixNanosOf
import dev.toolbox.core.source.location.GnssLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntegrityMonitorTest {

    private val s = 1_000_000_000L
    private val start = 1_000 * s

    /** 第 [i] 秒的开机时钟。 */
    private fun at(i: Int): Long = start + i * s

    /** 八颗参与定位的卫星，最强五颗都是 [top]，其余弱得多（强度分散，不会被当成「几乎一样」）。 */
    private fun sky(top: Float): List<Satellite> =
        listOf(top, top, top, top, top, top - 12f, top - 17f, top - 22f).mapIndexed { i, c -> sat(i + 1, c) }

    private fun sat(svid: Int, cn0: Float, used: Boolean = true) =
        Satellite(Constellation.GPS, svid, cn0, 45f, 30f * svid, used, null, 1)

    private fun status(t: Long, satellites: List<Satellite>) = IntegrityEvent.Status(GnssSnapshot(satellites, t))

    /** 一条跟上了的 GPS L1 观测量，自己不带 AGC。 */
    private val tracked = GnssObservation(1, 5, 1_575.42e6, 40.0, 0.0, 0)

    /**
     * 一个原始观测量历元。[agcL1] 是整个历元的 L1 AGC（null 表示这一历元没有）；[satellites] 为 false 时
     * 观测量列表是空的（一颗星都没跟上），否则带一条不带 AGC 的观测量。
     */
    private fun raw(
        t: Long,
        agcL1: Double?,
        clock: GnssClockData? = null,
        status: GnssRawStatus = GnssRawStatus.RUNNING,
        satellites: Boolean = true,
    ) = IntegrityEvent.Raw(
        GnssMeasurementSnapshot(
            status = status,
            observations = if (satellites) listOf(tracked) else emptyList(),
            agc = agcL1?.let { listOf(GnssAgc(1, 1_575.42e6, it)) }.orEmpty(),
            timestampNanos = t,
            clock = clock,
        ),
    )

    /**
     * 第 [i] 秒：先来一个原始观测量历元（AGC 为 [agc]，null 表示这一历元没有 AGC），再来卫星状态。
     * 卫星状态里一颗星都没有时，原始观测量的列表也是空的。
     */
    private fun IntegrityMonitor.second(i: Int, agc: Double?, satellites: List<Satellite>): IntegrityUiState {
        val t = at(i)
        accept(raw(t, agc, satellites = satellites.isNotEmpty()), wallMillis = 0L, nowNanos = t)
        return accept(status(t, satellites), wallMillis = 0L, nowNanos = t)
    }

    private fun IntegrityMonitor.run(from: Int, until: Int, agc: Double?, top: Float): IntegrityUiState? {
        var last: IntegrityUiState? = null
        for (i in from until until) last = second(i, agc, sky(top))
        return last
    }

    private fun <T : Any> present(value: T?): T = value ?: throw AssertionError("expected a value")

    private inline fun <reified T : IntegrityReason> IntegrityUiState.reason(): T? = reasons.firstNotNullOfOrNull { it as? T }

    // ── 记录正常值 ──

    @Test
    fun learnsForThirtySecondsThenNormal() {
        val m = IntegrityMonitor(start)
        for (i in 0 until 29) {
            val st = m.second(i, -2.0, sky(42f))
            assertEquals(IntegrityLevel.LEARNING, st.level)
            assertEquals(29 - i, st.learningSecondsLeft)
            assertFalse(st.canReset)
        }
        val st = m.second(29, -2.0, sky(42f))
        assertEquals(IntegrityLevel.NORMAL, st.level)
        assertEquals(0, st.learningSecondsLeft)
        assertTrue(st.hasBaseline)
        assertTrue(st.canReset)
        assertEquals(-2.0, st.agcL1Db!!, 1e-9)
        assertEquals(0.0, st.agcL1DeltaDb!!, 1e-9)
        assertEquals(42.0, st.cn0TopDbHz!!, 1e-9)
    }

    @Test
    fun unknownBeforeAnySatelliteStatus() {
        val m = IntegrityMonitor(start)
        val st = m.accept(raw(at(0), -2.0), wallMillis = 0L, nowNanos = at(0))
        assertEquals(IntegrityLevel.UNKNOWN, st.level)
        assertFalse(st.canReset)
    }

    @Test
    fun withoutAnyBaselineItKeepsLearning() {
        // 室内只有两颗星（C/N0 进不了基线），手机又不报增益：没有任何正常值可比
        val m = IntegrityMonitor(start, rawSupported = false)
        val two = listOf(sat(1, 40f), sat(2, 38f))
        var st: IntegrityUiState? = null
        for (i in 0 until 60) {
            st = m.accept(status(at(i), two), wallMillis = 0L, nowNanos = at(i))
            assertEquals("第 $i 秒", IntegrityLevel.LEARNING, st.level)
            assertFalse("第 $i 秒", st.canReset)
        }
        assertEquals(0, st!!.learningSecondsLeft)
        assertFalse(st.hasBaseline)
        assertTrue(st.reasons.isEmpty())
    }

    @Test
    fun replayedNotSupportedFromBeforeStartStillCounts() {
        // 重新记录时共享流只重放注册那一下的「不支持」，时间早于新的开始时刻
        val m = IntegrityMonitor(start)
        val st = m.accept(raw(start - 5 * s, null, status = GnssRawStatus.NOT_SUPPORTED), wallMillis = 0L, nowNanos = start)
        assertFalse(st.agcAvailable)
        // 旧的正常读数照样丢掉
        val old = IntegrityMonitor(start)
        repeat(12) { old.accept(raw(start - (20 - it) * s, null), wallMillis = 0L, nowNanos = start) }
        assertTrue(old.accept(status(at(0), sky(42f)), wallMillis = 0L, nowNanos = at(0)).agcAvailable)
    }

    @Test
    fun ignoresEventsFromBeforeStart() {
        val m = IntegrityMonitor(start)
        val st = m.accept(status(start - s, sky(42f)), wallMillis = 0L, nowNanos = start)
        assertEquals(IntegrityLevel.UNKNOWN, st.level)
        assertNull(st.cn0TopDbHz)
    }

    // ── 增益和信噪比 ──

    @Test
    fun agcAndCn0DropTogetherIsJamming() {
        val m = IntegrityMonitor(start)
        m.run(0, 60, agc = -2.0, top = 42f)
        var found: IntegrityReason.Jamming? = null
        var level: IntegrityLevel? = null
        for (i in 60 until 65) {
            val st = m.second(i, -7.0, sky(30f))
            st.reason<IntegrityReason.Jamming>()?.let {
                found = it
                level = st.level
            }
        }
        val jamming = present(found)
        assertEquals(IntegrityLevel.SUSPICIOUS, level)
        assertEquals(5.0, jamming.agcDropDb, 0.5)
        assertEquals(12.0, jamming.cn0DropDb, 0.5)
    }

    @Test
    fun cn0DropWithSteadyAgcIsBlocked() {
        val m = IntegrityMonitor(start)
        m.run(0, 60, agc = -2.0, top = 42f)
        val st = m.run(60, 65, agc = -2.0, top = 30f)!!
        assertEquals(IntegrityLevel.NORMAL, st.level)
        val blocked = present(st.blocked)
        assertEquals(12.0, blocked.cn0DropDb, 0.5)
        assertEquals(BlockedAgc.STEADY, blocked.agc)
        assertTrue(st.shownReasons.isEmpty())
    }

    @Test
    fun agcDropAloneIsNotice() {
        val m = IntegrityMonitor(start)
        m.run(0, 60, agc = -2.0, top = 42f)
        val st = m.run(60, 65, agc = -7.0, top = 42f)!!
        assertEquals(IntegrityLevel.NOTICE, st.level)
        assertEquals(5.0, present(st.reason<IntegrityReason.AgcOnly>()).agcDropDb, 0.5)
        assertNull(st.reason<IntegrityReason.Jamming>())
    }

    @Test
    fun cn0DropWithoutAgcSaysItCannotTell() {
        val m = IntegrityMonitor(start)
        m.run(0, 60, agc = null, top = 42f)
        val st = m.run(60, 65, agc = null, top = 30f)!!
        assertEquals(IntegrityLevel.NORMAL, st.level)
        assertEquals(BlockedAgc.NOT_REPORTED, present(st.blocked).agc)
        assertFalse(st.agcAvailable)
    }

    @Test
    fun cn0DropWhileAgcReadingsStopIsNotCalledBlockedWithoutAgc() {
        // 手机报增益，正常值也记下了；之后观测量里不再有 AGC（比如卫星全被压掉），同时信噪比掉了
        val m = IntegrityMonitor(start)
        m.run(0, 60, agc = -2.0, top = 42f)
        var last: IntegrityReason.Blocked? = null
        for (i in 60 until 68) {
            val st = m.second(i, null, sky(30f))
            assertTrue("第 $i 秒", st.agcAvailable)
            val blocked = st.blocked
            if (blocked != null) {
                assertTrue("第 $i 秒", blocked.agc != BlockedAgc.NOT_REPORTED)
                last = blocked
            }
        }
        // 增益读数断了以后只能说分不出遮挡还是干扰
        assertEquals(BlockedAgc.MISSING, present(last).agc)
    }

    @Test
    fun agcReadingsStoppingForLongStillMeansMissingNotUnreported() {
        // 卫星全丢了二十秒：观测量历元照样每秒来，但列表是空的，没有 AGC
        val m = IntegrityMonitor(start)
        m.run(0, 60, agc = -2.0, top = 42f)
        var blockedSeconds = 0
        for (i in 60 until 80) {
            val st = m.second(i, null, emptyList())
            assertTrue("第 $i 秒", st.agcAvailable)
            st.blocked?.let {
                assertEquals("第 $i 秒", BlockedAgc.MISSING, it.agc)
                blockedSeconds++
            }
        }
        assertTrue(blockedSeconds >= 15)
        // 卫星跟上了但带的观测量里一直没有 AGC：这一轮见过增益，也不改口说手机不报
        for (i in 80 until 100) assertTrue("第 $i 秒", m.second(i, null, sky(42f)).agcAvailable)
    }

    @Test
    fun emptyEpochsSayNothingAboutAgcSupport() {
        // 刚打开时一颗星都没跟上：空的历元不能说明手机不报增益
        val m = IntegrityMonitor(start)
        var st: IntegrityUiState? = null
        for (i in 0 until 20) st = m.accept(raw(at(i), null, satellites = false), wallMillis = 0L, nowNanos = at(i))
        assertTrue(st!!.agcAvailable)
        // 跟上了卫星、观测量里却一直不带 AGC，十个历元后才说不报
        for (i in 20 until 29) st = m.accept(raw(at(i), null), wallMillis = 0L, nowNanos = at(i))
        assertTrue(st.agcAvailable)
        st = m.accept(raw(at(29), null), wallMillis = 0L, nowNanos = at(29))
        assertFalse(st.agcAvailable)
    }

    @Test
    fun jammingThatEndsWithAgcRecoveringFirstIsNotCalledBlocking() {
        // 干扰把卫星全压掉；第 80 秒干扰源关掉，增益马上回来，卫星第 85 秒才重新捕获
        val m = IntegrityMonitor(start)
        m.run(0, 60, agc = -2.0, top = 42f)
        var sawJamming = false
        for (i in 60 until 110) {
            val agc = if (i < 80) -7.0 else -2.0
            val satellites = if (i < 85) emptyList() else sky(42f)
            val st = m.second(i, agc, satellites)
            val jamming = st.reason<IntegrityReason.Jamming>()
            val blocked = st.reason<IntegrityReason.Blocked>()
            if (jamming != null) sawJamming = true
            assertTrue("第 $i 秒：干扰和遮挡不能同时列出", jamming == null || blocked == null)
            assertTrue("第 $i 秒：不能说增益没变、多半是遮挡", blocked?.agc != BlockedAgc.STEADY)
        }
        assertTrue(sawJamming)
    }

    @Test
    fun longJammingIsNotLearnedAsNormal() {
        val m = IntegrityMonitor(start)
        m.run(0, 60, agc = -2.0, top = 42f)
        m.run(60, 64, agc = -7.0, top = 30f)
        for (i in 64 until 64 + 300) {
            val st = m.second(i, -7.0, sky(30f))
            assertEquals("第 $i 秒", IntegrityLevel.SUSPICIOUS, st.level)
        }
        // 「重新记录正常值」换监视器的那条路在 IntegrityStatesTest 里测
    }

    @Test
    fun reasonStaysTenSecondsAfterConditionClears() {
        val m = IntegrityMonitor(start)
        m.run(0, 60, agc = -2.0, top = 42f)
        m.run(60, 80, agc = -7.0, top = 30f)
        // 恢复后「现在」要三秒才回到正常（5 秒中位数），第 81 秒是最后一次成立
        var st: IntegrityUiState? = null
        for (i in 80..91) {
            st = m.second(i, -2.0, sky(42f))
            assertNotNull("第 $i 秒", st.reason<IntegrityReason.Jamming>())
        }
        assertEquals(0.0, st!!.cn0DeltaDb!!, 1e-9)
        st = m.second(92, -2.0, sky(42f))
        assertNull(st.reason<IntegrityReason.Jamming>())
        assertEquals(IntegrityLevel.NORMAL, st.level)
    }

    @Test
    fun fewSatellitesStayOutOfTheCn0BaselineButAgcStillLearns() {
        val m = IntegrityMonitor(start)
        val two = listOf(sat(1, 40f), sat(2, 38f))
        var st: IntegrityUiState? = null
        for (i in 0 until 60) st = m.second(i, -2.0, two)
        assertEquals(IntegrityLevel.NORMAL, st!!.level)
        // 卡片上是两颗真实卫星的平均，不是检测用的补底值（21.6）
        assertEquals(39.0, st.cn0TopDbHz!!, 1e-9)
        assertNull(st.cn0DeltaDb)
        assertEquals(0.0, st.agcL1DeltaDb!!, 1e-9)
        assertTrue(st.reasons.isEmpty())
    }

    @Test
    fun emptySkyShowsNoCn0ButDetectionStillSeesTheDrop() {
        val m = IntegrityMonitor(start)
        m.run(0, 60, agc = -2.0, top = 42f)
        var st: IntegrityUiState? = null
        for (i in 60 until 70) st = m.second(i, -2.0, emptyList())
        // 没有可见卫星时这一格是「—」，不是底值 10 dB-Hz
        assertNull(st!!.cn0TopDbHz)
        // 检测照旧用补底值：掉了 32 dB
        assertEquals(10.0 - 42.0, st.cn0DeltaDb!!, 1e-9)
    }

    @Test
    fun restartedMonitorSaysLearningBeforeTheFirstStatus() {
        val m = IntegrityMonitor(start, restarted = true)
        val st = m.state()
        assertEquals(IntegrityLevel.LEARNING, st.level)
        assertEquals(IntegrityMath.LEARN_SECONDS, st.learningSecondsLeft)
        assertFalse(st.canReset)
        // 重放的旧快照照样丢掉，还是记录中
        val replayed = m.accept(status(start - s, sky(42f)), wallMillis = 0L, nowNanos = start)
        assertEquals(IntegrityLevel.LEARNING, replayed.level)
        assertEquals(IntegrityMath.LEARN_SECONDS, replayed.learningSecondsLeft)
        assertEquals(IntegrityMath.LEARN_SECONDS - 1, m.second(0, -2.0, sky(42f)).learningSecondsLeft)
        // 头一次打开的还是「还没有卫星数据」
        assertEquals(IntegrityLevel.UNKNOWN, IntegrityMonitor(start).state().level)
    }

    @Test
    fun agcBaselineKeepsFollowingWhileOnlyCn0IsDown() {
        val m = IntegrityMonitor(start)
        m.run(0, 60, agc = -2.0, top = 42f)
        // 进了室内：只剩两颗星，增益慢慢漂了 1 dB（还算「没变」）
        val two = listOf(sat(1, 40f), sat(2, 38f))
        var st: IntegrityUiState? = null
        for (i in 60 until 210) st = m.second(i, -3.0, two)
        // 增益的正常值跟上了，C/N0 的正常值还是进门前的
        assertEquals(0.0, st!!.agcL1DeltaDb!!, 1e-9)
        assertEquals(21.6 - 42.0, st.cn0DeltaDb!!, 1e-9)
        assertNotNull(st.blocked)
    }

    @Test
    fun agcAvailabilityFollowsTheEpochs() {
        val m = IntegrityMonitor(start)
        var st: IntegrityUiState? = null
        for (i in 0 until 12) st = m.accept(raw(at(i), null), wallMillis = 0L, nowNanos = at(i))
        assertFalse(st!!.agcAvailable)
        st = m.accept(raw(at(12), -2.0), wallMillis = 0L, nowNanos = at(12))
        assertTrue(st.agcAvailable)
    }

    @Test
    fun agcIsAssumedUntilTenEpochsWithoutIt() {
        val m = IntegrityMonitor(start)
        var st: IntegrityUiState? = null
        for (i in 0 until 9) st = m.accept(raw(at(i), null), wallMillis = 0L, nowNanos = at(i))
        assertTrue(st!!.agcAvailable)
    }

    @Test
    fun notSupportedOrNoSourceMeansNoAgc() {
        val m = IntegrityMonitor(start)
        val st = m.accept(raw(at(0), null, status = GnssRawStatus.NOT_SUPPORTED), wallMillis = 0L, nowNanos = at(0))
        assertFalse(st.agcAvailable)
        val none = IntegrityMonitor(start, rawSupported = false)
        assertFalse(none.accept(status(at(0), sky(42f)), wallMillis = 0L, nowNanos = at(0)).agcAvailable)
    }

    @Test
    fun staleAgcIsNotSampled() {
        val m = IntegrityMonitor(start)
        m.accept(raw(at(0), -2.0), wallMillis = 0L, nowNanos = at(0))
        var st: IntegrityUiState? = null
        for (i in 4 until 10) st = m.accept(status(at(i), sky(42f)), wallMillis = 0L, nowNanos = at(i))
        assertNull(st!!.agcL1Db)
    }

    // ── 信号强度一样得不自然 ──

    @Test
    fun uniformStrengthIsNotice() {
        val m = IntegrityMonitor(start)
        val flat = (1..10).map { sat(it, 44.0f + (it - 1) * 0.05f) }
        val st = m.accept(status(at(0), flat), wallMillis = 0L, nowNanos = at(0))
        assertEquals(IntegrityLevel.NOTICE, st.level)
        assertEquals(10, present(st.reason<IntegrityReason.Uniform>()).satellites)
        assertEquals(listOf<IntegrityReason>(IntegrityReason.Uniform(10, withAgcDrop = false)), st.shownReasons)
    }

    @Test
    fun spreadStrengthIsNotUniform() {
        val m = IntegrityMonitor(start)
        val spread = (1..10).map { sat(it, 30f + (it - 1) * 2f) }
        val st = m.accept(status(at(0), spread), wallMillis = 0L, nowNanos = at(0))
        assertNull(st.reason<IntegrityReason.Uniform>())
        assertEquals(IntegrityLevel.LEARNING, st.level)
    }

    @Test
    fun uniformWithAgcDropIsSuspicious() {
        val m = IntegrityMonitor(start)
        m.run(0, 60, agc = -2.0, top = 42f)
        val flat = (1..10).map { sat(it, 44.0f + (it - 1) * 0.05f) }
        var st: IntegrityUiState? = null
        for (i in 60 until 65) st = m.second(i, -7.0, flat)
        assertTrue(present(st!!.reason<IntegrityReason.Uniform>()).withAgcDrop)
        assertEquals(IntegrityLevel.SUSPICIOUS, st.level)
    }

    // ── 位置 ──

    private fun fix(t: Long, northMeters: Double, accuracy: Float? = 5f, speed: Float? = 0f, mock: Boolean = false) = IntegrityEvent.Fix(
        GnssLocation(
            latitude = 31.0 + northMeters / (IntegrityMath.EARTH_RADIUS_METERS * Math.PI / 180.0),
            longitude = 121.0,
            accuracyMeters = accuracy,
            altitudeMeters = null,
            verticalAccuracyMeters = null,
            mslAltitudeMeters = null,
            mslAltitudeAccuracyMeters = null,
            speedMetersPerSecond = speed,
            speedAccuracyMetersPerSecond = null,
            bearingDegrees = null,
            bearingAccuracyDegrees = null,
            provider = "gps",
            timeMillis = 0L,
            timestampNanos = t,
            isMock = mock,
        ),
    )

    private fun jumped(first: IntegrityEvent.Fix, second: IntegrityEvent.Fix): IntegrityReason.PositionJump? {
        val m = IntegrityMonitor(start)
        m.accept(first, wallMillis = 0L, nowNanos = first.timestampNanos)
        return m.accept(second, wallMillis = 0L, nowNanos = second.timestampNanos).reason()
    }

    @Test
    fun positionJumpWhileStill() {
        val jump = present(jumped(fix(at(0), 0.0), fix(at(1), 500.0)))
        assertEquals(1.0, jump.seconds, 1e-9)
        assertEquals(0.5, jump.kilometers, 1e-3)
        assertNull(jumped(fix(at(0), 0.0), fix(at(1), 200.0)))
    }

    @Test
    fun aircraftSpeedIsNotAJump() {
        assertNull(jumped(fix(at(0), 0.0, speed = 250f), fix(at(1), 260.0, speed = 250f)))
    }

    @Test
    fun unknownSpeedAllowsFourHundredMetersPerSecond() {
        assertNull(jumped(fix(at(0), 0.0, speed = null), fix(at(1), 600.0, speed = null)))
        assertNotNull(jumped(fix(at(0), 0.0, speed = null), fix(at(1), 1_500.0, speed = null)))
    }

    @Test
    fun fixesFarApartInTimeAreNotCompared() {
        assertNull(jumped(fix(at(0), 0.0), fix(at(6), 5_000.0)))
    }

    @Test
    fun positionJumpIsSuspiciousEvenWhileLearning() {
        val m = IntegrityMonitor(start)
        m.accept(status(at(0), sky(42f)), wallMillis = 0L, nowNanos = at(0))
        m.accept(fix(at(0), 0.0), wallMillis = 0L, nowNanos = at(0))
        val st = m.accept(fix(at(1), 900.0), wallMillis = 0L, nowNanos = at(1))
        assertEquals(IntegrityLevel.SUSPICIOUS, st.level)
    }

    @Test
    fun mockLocationIsNotice() {
        val m = IntegrityMonitor(start)
        val st = m.accept(fix(at(0), 0.0, mock = true), wallMillis = 0L, nowNanos = at(0))
        assertEquals(IntegrityLevel.NOTICE, st.level)
        assertEquals(listOf<IntegrityReason>(IntegrityReason.Mock), st.reasons)
    }

    // ── 时间 ──

    /** 开机时钟 [start] 时的 GPS 时（2023 年前后，随便取的）。 */
    private val gpsAtStart = 1_384_035_218L * s

    private fun clock(ert: Long, gpsShift: Long = 0L, uncertainty: Double = 20.0) = GnssClockData(
        timeNanos = 0L,
        fullBiasNanos = -(gpsAtStart + (ert - start) + gpsShift),
        biasNanos = 0.0,
        biasUncertaintyNanos = uncertainty,
        leapSecond = 18,
        elapsedRealtimeNanos = ert,
    )

    /** 卫星 UTC 对应的系统墙上时钟读数（毫秒），手机比卫星快 [fastNanos]。 */
    private fun wallFor(ert: Long, gpsShift: Long = 0L, fastNanos: Long = 0L): Long =
        Math.floorDiv(utcUnixNanosOf(gpsAtStart + (ert - start) + gpsShift, 18) + fastNanos, 1_000_000L)

    private fun epoch(m: IntegrityMonitor, i: Int, gpsShift: Long, uncertainty: Double = 20.0): IntegrityUiState {
        val t = at(i)
        return m.accept(raw(t, -2.0, clock(t, gpsShift, uncertainty)), wallMillis = wallFor(t, gpsShift), nowNanos = t)
    }

    @Test
    fun satelliteTimeJumpIsSuspicious() {
        val m = IntegrityMonitor(start)
        for (i in 0 until 5) assertTrue(epoch(m, i, 0L).reasons.isEmpty())
        val st = epoch(m, 5, 2 * s)
        assertEquals(2.0, present(st.reason<IntegrityReason.TimeJump>()).seconds, 1e-6)
        assertNull(st.reason<IntegrityReason.TimeVsSystem>())
    }

    @Test
    fun millisecondWobbleIsNotATimeJump() {
        val m = IntegrityMonitor(start)
        for (i in 0 until 5) epoch(m, i, 0L)
        assertTrue(epoch(m, 5, 3_000_000L).reasons.isEmpty())
    }

    @Test
    fun uncertainReceiverTimeIsNotCompared() {
        val m = IntegrityMonitor(start)
        epoch(m, 0, 0L, uncertainty = 5e8)
        // 第一个历元钟还不准，不算数；第二个历元起才开始比
        assertTrue(epoch(m, 1, 2 * s).reasons.isEmpty())
    }

    @Test
    fun satelliteTimeFarFromPhoneClockIsNotice() {
        val m = IntegrityMonitor(start)
        val t = at(0)
        val st = m.accept(raw(t, -2.0, clock(t)), wallMillis = wallFor(t, fastNanos = 37 * s), nowNanos = t)
        assertEquals(IntegrityLevel.NOTICE, st.level)
        assertEquals(37.0, present(st.reason<IntegrityReason.TimeVsSystem>()).seconds, 0.01)
    }

    // ── 卡片上显示什么 ──

    @Test
    fun cardShowsAtMostThreeReasonsHighestFirst() {
        val m = IntegrityMonitor(start)
        m.accept(fix(at(0), 0.0, mock = true), wallMillis = 0L, nowNanos = at(0))
        val t = at(0)
        m.accept(raw(t, -2.0, clock(t)), wallMillis = wallFor(t, fastNanos = 37 * s), nowNanos = t)
        m.accept(raw(at(1), -2.0, clock(at(1), 2 * s)), wallMillis = wallFor(at(1), fastNanos = 37 * s), nowNanos = at(1))
        val st = m.accept(fix(at(1), 900.0, mock = true), wallMillis = 0L, nowNanos = at(1))
        assertEquals(IntegrityLevel.SUSPICIOUS, st.level)
        assertEquals(4, st.reasons.size)
        assertEquals(3, st.shownReasons.size)
        // 可疑的两条在前（时间先跳的排第一），然后是最早出现的「留意」
        assertTrue(st.shownReasons[0] is IntegrityReason.TimeJump)
        assertTrue(st.shownReasons[1] is IntegrityReason.PositionJump)
        assertEquals(IntegrityReason.Mock, st.shownReasons[2])
    }
}
