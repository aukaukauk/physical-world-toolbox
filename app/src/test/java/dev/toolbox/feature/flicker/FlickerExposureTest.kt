package dev.toolbox.feature.flicker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlickerExposureTest {

    private val limits = FlickerExposureLimits.of(
        exposureRange = 10_000L..500_000_000L,
        isoRange = 50..6400,
        maxAnalogIso = 1600,
    )!!

    @Test
    fun startsShortWithMaximumAnalogGain() {
        assertEquals(FlickerExposure(250_000, 1600), limits.start)
        assertEquals(1_000_000, limits.longestNanos)
    }

    @Test
    fun limitsFollowTheDevice() {
        // 最短曝光比 1/4000 s 还长的设备：从它的最短值开始，最长不短于最短
        val slow = FlickerExposureLimits.of(400_000L..2_000_000L, 100..800, null)!!
        assertEquals(400_000, slow.shortestNanos)
        assertEquals(1_000_000, slow.longestNanos)
        assertEquals(800, slow.isoAnalogMax)
        val odd = FlickerExposureLimits.of(2_000_000L..3_000_000L, 100..800, 3200)!!
        assertEquals(2_000_000, odd.shortestNanos)
        assertEquals(2_000_000, odd.longestNanos)
        assertEquals(800, odd.isoAnalogMax)
        assertNull(FlickerExposureLimits.of(null, 100..800, 800))
        assertNull(FlickerExposureLimits.of(10_000L..1_000_000L, null, 800))
    }

    @Test
    fun darkSceneRaisesAnalogGainThenExposureThenDigitalGain() {
        var e = FlickerExposure(250_000, 1000)
        e = limits.adjust(0.01, e)!!
        assertEquals(FlickerExposure(250_000, 1600), e)
        e = limits.adjust(0.01, e)!!
        assertEquals(FlickerExposure(500_000, 1600), e)
        e = limits.adjust(0.01, e)!!
        assertEquals(FlickerExposure(1_000_000, 1600), e)
        e = limits.adjust(0.01, e)!!
        assertEquals(FlickerExposure(1_000_000, 2560), e)
        e = limits.adjust(0.01, limits.adjust(0.01, e)!!)!!
        assertEquals(FlickerExposure(1_000_000, 6400), e)
        assertTrue(limits.maxed(e))
        assertNull(limits.adjust(0.01, e))
    }

    @Test
    fun brightSceneUndoesInTheReverseOrder() {
        var e = FlickerExposure(1_000_000, 6400)
        e = limits.adjust(0.9, e)!!
        assertEquals(3840, e.iso)
        e = limits.adjust(0.9, limits.adjust(0.9, e)!!)!!
        assertEquals(FlickerExposure(1_000_000, 1600), e)
        e = limits.adjust(0.9, e)!!
        assertEquals(FlickerExposure(500_000, 1600), e)
        e = limits.adjust(0.9, e)!!
        assertEquals(FlickerExposure(250_000, 1600), e)
        e = limits.adjust(0.9, e)!!
        assertEquals(FlickerExposure(250_000, 960), e)
        assertFalse(limits.maxed(e))
        // 一直很亮：最后停在最低 ISO
        repeat(10) { e = limits.adjust(0.9, e) ?: e }
        assertEquals(FlickerExposure(250_000, 50), e)
        assertNull(limits.adjust(0.9, e))
    }

    @Test
    fun levelInsideTheBandIsLeftAlone() {
        assertNull(limits.adjust(0.2, limits.start))
        // 加一步、减一步都会落回区间里，不会来回振荡
        assertTrue(FlickerExposureLimits.LOW_LEVEL * 1.6 < FlickerExposureLimits.HIGH_LEVEL)
        assertTrue(FlickerExposureLimits.HIGH_LEVEL * 0.6 > FlickerExposureLimits.LOW_LEVEL)
    }

    @Test
    fun readoutPrefersTheReportedSkew() {
        assertEquals(28_000_000L to false, RollingShutter.readout(28_000_000, 37_300_000))
        // 没有报告：帧时长超出 1/30 s 的部分算作帧间空白
        assertEquals(30_000_000L to true, RollingShutter.readout(null, 37_300_000))
        assertEquals(27_000_000L to true, RollingShutter.readout(0, 30_000_000))
        assertNull(RollingShutter.readout(null, null))
    }

    @Test
    fun rowTimeScalesWithTheCrop() {
        assertEquals(62_500.0, RollingShutter.rowTimeNanos(30_000_000, 480, 3000, 3000), 1e-9)
        // 数码变焦 2×：分析帧只覆盖一半的行
        assertEquals(31_250.0, RollingShutter.rowTimeNanos(30_000_000, 480, 1500, 3000), 1e-9)
        assertEquals(62_500.0, RollingShutter.rowTimeNanos(30_000_000, 480, null, 3000), 1e-9)
        assertEquals(62_500.0, RollingShutter.rowTimeNanos(30_000_000, 480, 1500, 0), 1e-9)
        assertEquals(0.0, RollingShutter.rowTimeNanos(30_000_000, 0, 1500, 3000), 0.0)
    }

    @Test
    fun uiStateFlags() {
        assertTrue(FlickerUiState(running = true).collecting)
        assertFalse(FlickerUiState(running = true, verdict = FlickerVerdict.None).collecting)
        assertNull(FlickerUiState().upperLimitHz)
        assertEquals(FlickerMath.MAX_HZ, FlickerUiState(exposureNanos = 250_000).upperLimitHz!!, 0.0)
        assertEquals(764.0, FlickerUiState(exposureNanos = 1_000_000).upperLimitHz!!, 1.0)
        val r = FlickerResult(100.0, 0.3, 0.1, 0.15, 0.9)
        assertEquals(r, FlickerUiState(verdict = FlickerVerdict.Detected(r)).result)
        assertNull(FlickerUiState(verdict = FlickerVerdict.TooDark).result)
        assertEquals("30.2", FlickerMath.formatMillis(30_200_000))
    }
}
