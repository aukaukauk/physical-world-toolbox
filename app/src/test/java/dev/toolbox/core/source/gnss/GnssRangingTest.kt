package dev.toolbox.core.source.gnss

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GnssRangingTest {
    /** 第 2400 周（2026 年初）周内 345600.123456789 秒收到的历元。 */
    private val gpsTrue = 2400L * WEEK_NANOS + 345_600_123_456_789L
    private val timeNanos = 9_876_543_210_000L

    /** fullBias = timeNanos − GPS 时；bias 0.25 ns 也算进钟差。 */
    private val reference = ClockReference(timeNanos - gpsTrue, 0.25, 0, 0)
    private val travel = 72_000_000L

    private fun obs(
        type: Int,
        state: Int,
        rx: Long,
        uncertainty: Long = 10,
        offset: Double = 0.0,
        hz: Double = 1575.42e6,
    ) = GnssObservation(
        type, 5, hz, 40.0, 0.0, 0,
        state = state, receivedSvTimeNanos = rx, receivedSvTimeUncertaintyNanos = uncertainty, timeOffsetNanos = offset,
    )

    /** 期望的伪距：传播时间 + 观测量自己的时间偏移 − 固定的 bias（纳秒）× c。 */
    private fun meters(travelNanos: Long, offset: Double = 0.0) = (travelNanos + offset - 0.25) * 1e-9 * SPEED_OF_LIGHT_MPS

    private fun range(o: GnssObservation, at: Long = timeNanos, ref: ClockReference? = reference, leap: Int? = null) =
        pseudorangeOf(o, at, ref, leap)

    private val tow = RawState.CODE_LOCK or RawState.TOW_DECODED

    @Test fun gpsUsesTimeOfWeekAndReceiveSideTimeOffset() {
        val rx = Math.floorMod(gpsTrue, WEEK_NANOS) - travel
        val r = range(obs(RawConstellation.GPS, tow, rx))
        assertNull(r.issue)
        assertEquals(meters(travel), r.meters!!, 1e-6)
        assertEquals(21_585_056.9, r.meters!!, 1.0)
        // timeOffsetNanos 是接收时刻的偏移：加在接收这一边，伪距变长
        val shifted = range(obs(RawConstellation.GPS, RawState.TOW_KNOWN, rx, offset = 12.5))
        assertEquals(meters(travel, 12.5), shifted.meters!!, 1e-6)
        // QZSS、NavIC、SBAS 同样是 GPS 周内秒
        for (type in listOf(RawConstellation.QZSS, RawConstellation.IRNSS, RawConstellation.SBAS)) {
            assertEquals(meters(travel), range(obs(type, tow, rx)).meters!!, 1e-6)
        }
    }

    @Test fun weekRolloverBetweenTransmitAndReceive() {
        // 新的一周开始 30 ms 时收到，卫星发射时还在上一周的最后 42 ms
        val justAfter = 2401L * WEEK_NANOS + 30_000_000L
        val ref = ClockReference(timeNanos - justAfter, 0.25, 0, 0)
        val rx = WEEK_NANOS - 42_000_000L
        assertEquals(meters(travel), range(obs(RawConstellation.GPS, tow, rx), ref = ref).meters!!, 1e-6)
        // 反方向（卫星时间比接收时刻晚、跨周）不合理
        val ahead = range(obs(RawConstellation.GPS, tow, 40_000_000L), ref = ref)
        assertEquals(RangeIssue.IMPLAUSIBLE, ahead.issue)
    }

    @Test fun beidouIsFourteenSecondsBehindGps() {
        val rx = Math.floorMod(gpsTrue - BDS_GPS_OFFSET_NANOS, WEEK_NANOS) - travel
        assertEquals(meters(travel), range(obs(RawConstellation.BEIDOU, tow, rx, hz = 1561.098e6)).meters!!, 1e-6)
        // 当成 GPS 时间去算就差 14 秒，被合理性检查挡掉
        val asGps = Math.floorMod(gpsTrue, WEEK_NANOS) - travel
        assertEquals(RangeIssue.IMPLAUSIBLE, range(obs(RawConstellation.BEIDOU, tow, asGps)).issue)
        // 北斗周的翻转：BDT 周内 0.03 s 时
        val atBdsWeekStart = 2401L * WEEK_NANOS + BDS_GPS_OFFSET_NANOS + 30_000_000L
        val ref = ClockReference(timeNanos - atBdsWeekStart, 0.25, 0, 0)
        assertEquals(meters(travel), range(obs(RawConstellation.BEIDOU, tow, WEEK_NANOS - 42_000_000L), ref = ref).meters!!, 1e-6)
    }

    @Test fun glonassUsesMoscowTimeOfDayAndLeapSeconds() {
        val glo = RawState.CODE_LOCK or RawState.GLO_TOD_DECODED
        val tod = Math.floorMod(gpsTrue - 18 * NANOS_PER_SECOND + GLONASS_UTC_OFFSET_NANOS, DAY_NANOS)
        val o = obs(RawConstellation.GLONASS, glo, tod - travel, hz = 1602.5625e6)
        assertEquals(meters(travel), range(o).meters!!, 1e-6)
        assertEquals(meters(travel), range(o, leap = 18).meters!!, 1e-6)
        // 闰秒差一秒就差 3e8 米：不合理
        assertEquals(RangeIssue.IMPLAUSIBLE, range(o, leap = 17).issue)
        // GLO_TOD_KNOWN 也行；只有串同步（GLO_STRING_SYNC）不行
        assertNotNull(range(o.copy(state = RawState.GLO_TOD_KNOWN)).meters)
        assertEquals(RangeIssue.NO_TIME_OF_WEEK, range(o.copy(state = RawState.GLO_STRING_SYNC or tow)).issue)
        // 日的翻转：莫斯科时间 0 点过 30 ms
        val midnight = 2401L * WEEK_NANOS + DAY_NANOS + 18 * NANOS_PER_SECOND - GLONASS_UTC_OFFSET_NANOS + 30_000_000L
        val ref = ClockReference(timeNanos - midnight, 0.25, 0, 0)
        assertEquals(meters(travel), range(o.copy(receivedSvTimeNanos = DAY_NANOS - 42_000_000L), ref = ref).meters!!, 1e-6)
    }

    @Test fun galileoHundredMillisecondAmbiguity() {
        val second = RawState.GAL_E1BC_CODE_LOCK or RawState.GAL_E1C_2ND_CODE_LOCK
        for (t in listOf(travel, 115_000_000L, 25_000_000L + 50_000_000L)) {
            // 只锁到二次码：卫星时间只在 100 ms 之内
            val rx = Math.floorMod(gpsTrue - t, GALILEO_AMBIGUITY_NANOS)
            val r = range(obs(RawConstellation.GALILEO, second, rx))
            assertEquals(meters(t), r.meters!!, 1e-6)
            assertTrue(r.galileoAmbiguous)
        }
        // STATE_2ND_CODE_LOCK（E5a 等）同样
        val rx = Math.floorMod(gpsTrue - travel, GALILEO_AMBIGUITY_NANOS)
        assertTrue(range(obs(RawConstellation.GALILEO, RawState.SECOND_CODE_LOCK, rx)).galileoAmbiguous)
        // 有周内秒时同 GPS，不算模糊
        val full = range(obs(RawConstellation.GALILEO, tow, Math.floorMod(gpsTrue, WEEK_NANOS) - travel))
        assertEquals(meters(travel), full.meters!!, 1e-6)
        assertFalse(full.galileoAmbiguous)
        // 只有 E1BC 码锁（4 ms）：没有伪距
        assertEquals(RangeIssue.NO_TIME_OF_WEEK, range(obs(RawConstellation.GALILEO, RawState.GAL_E1BC_CODE_LOCK, rx)).issue)
    }

    @Test fun invalidStatesAndUncertaintiesGiveNoRange() {
        val rx = Math.floorMod(gpsTrue, WEEK_NANOS) - travel
        assertEquals(RangeIssue.NO_CLOCK, range(obs(RawConstellation.GPS, tow, rx), ref = null).issue)
        assertEquals(RangeIssue.NO_TIME_OF_WEEK, range(obs(RawConstellation.GPS, RawState.CODE_LOCK or RawState.BIT_SYNC, rx)).issue)
        assertEquals(RangeIssue.MSEC_AMBIGUOUS, range(obs(RawConstellation.GPS, tow or RawState.MSEC_AMBIGUOUS, rx)).issue)
        assertEquals(RangeIssue.UNCERTAIN, range(obs(RawConstellation.GPS, tow, rx, uncertainty = 501)).issue)
        assertNotNull(range(obs(RawConstellation.GPS, tow, rx, uncertainty = 500)).meters)
        assertEquals(RangeIssue.IMPLAUSIBLE, range(obs(RawConstellation.GPS, tow, rx + 60_000_000L)).issue)
        assertEquals(RangeIssue.IMPLAUSIBLE, range(obs(RawConstellation.GPS, tow, rx - 100_000_000L)).issue)
        assertEquals(RangeIssue.IMPLAUSIBLE, range(obs(RawConstellation.GPS, tow, rx, offset = Double.NaN)).issue)
        assertEquals(RangeIssue.UNSUPPORTED, range(obs(0, tow, rx)).issue)
        // withRange 把结果抄进观测量
        val filled = obs(RawConstellation.GPS, tow or RawState.MSEC_AMBIGUOUS, rx).withRange(timeNanos, reference, null)
        assertNull(filled.pseudorangeMeters)
        assertEquals(RangeIssue.MSEC_AMBIGUOUS, filled.rangeIssue)
    }

    @Test fun trackerKeepsFirstBiasAndResetsOnDiscontinuity() {
        val tracker = ClockReferenceTracker()
        assertNull(tracker.update(null))
        assertNull(tracker.update(GnssClockData(timeNanos)))
        val first = tracker.update(GnssClockData(timeNanos, fullBiasNanos = -100L, biasNanos = 0.5, hardwareClockDiscontinuityCount = 3))
        assertEquals(ClockReference(-100L, 0.5, 3, 0), first)
        // 之后的历元 fullBias 变了（钟在漂），基准不变
        assertSame(first, tracker.update(GnssClockData(timeNanos + 1, fullBiasNanos = -90L, biasNanos = 0.1, hardwareClockDiscontinuityCount = 3)))
        // 这一历元没有 fullBias：没有基准（没有伪距），但记住的基准不丢
        assertNull(tracker.update(GnssClockData(timeNanos + 2, hardwareClockDiscontinuityCount = 4)))
        assertSame(first, tracker.current)
        // 钟不连续：重取，序号加一
        val second = tracker.update(GnssClockData(timeNanos + 3, fullBiasNanos = -50L, biasNanos = Double.NaN, hardwareClockDiscontinuityCount = 4))
        assertEquals(ClockReference(-50L, 0.0, 4, 1), second)
    }

    @Test fun receiverTimePhaseAndDoppler() {
        assertEquals(gpsTrue, receiverGpsNanos(timeNanos, reference.copy(biasNanos = 0.4)))
        assertEquals(gpsTrue - 1, receiverGpsNanos(timeNanos, reference.copy(biasNanos = 0.6)))
        val l1 = 1575.42e6
        val lambda = SPEED_OF_LIGHT_MPS / l1
        assertEquals(0.19029, lambda, 1e-5)
        // ADR 远离为正，相位（周）同号
        assertEquals(1000.0 / lambda, carrierPhaseCycles(1000.0, RawState.ADR_VALID, l1)!!, 1e-6)
        assertNull(carrierPhaseCycles(1000.0, RawState.ADR_RESET, l1))
        assertNull(carrierPhaseCycles(Double.NaN, RawState.ADR_VALID, l1))
        assertNull(carrierPhaseCycles(1000.0, RawState.ADR_VALID, null))
        // 伪距率远离为正，多普勒接近为正：反号
        assertEquals(-500.0 / lambda, dopplerHz(500.0, l1)!!, 1e-6)
        assertTrue(dopplerHz(-300.0, l1)!! > 0)
        assertNull(dopplerHz(Double.NaN, l1))
        assertNull(dopplerHz(1.0, 0.0))
    }

    @Test fun wrapHalfFoldsIntoHalfPeriod() {
        assertEquals(10L, wrapHalf(10L, 100L))
        assertEquals(-40L, wrapHalf(60L, 100L))
        assertEquals(50L, wrapHalf(-50L, 100L))
        assertEquals(50L, wrapHalf(50L, 100L))
    }
}
