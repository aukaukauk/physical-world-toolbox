package dev.toolbox.feature.ruler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RulerMathTest {

    /** 406.4 dpi = 每毫米 16 像素，算起来整齐。 */
    private fun display(ydpi: Float = 406.4f, densityDpi: Int = 420, w: Int = 1080, h: Int = 2400) =
        RulerDisplay(xdpi = ydpi, ydpi = ydpi, densityDpi = densityDpi, widthPx = w, heightPx = h)

    @Test
    fun `dpi and pixels per millimetre convert both ways`() {
        assertEquals(10f, RulerMath.pxPerMmFromDpi(254f)!!, 1e-5f)
        assertEquals(16f, RulerMath.pxPerMmFromDpi(406.4f)!!, 1e-5f)
        assertEquals(254f, RulerMath.dpiOf(10f), 1e-4f)
        // 1 英寸 = 25.4 mm：一英寸长的像素数就是 dpi
        assertEquals(420f, RulerMath.pxPerMmFromDpi(420f)!! * RulerMath.MM_PER_INCH, 1e-3f)
    }

    @Test
    fun `implausible reported densities are not used`() {
        for (bad in listOf(0f, -400f, 50f, 3000f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertNull("dpi $bad", RulerMath.pxPerMmFromDpi(bad))
        }
    }

    @Test
    fun `scale uses ydpi until calibrated`() {
        val system = RulerMath.scaleFor(display(), null)
        assertEquals(ScaleSource.SYSTEM, system.source)
        assertEquals(16f, system.pxPerMm, 1e-5f)
        assertEquals(406.4f, system.dpi, 1e-3f)
        assertNull(system.calibratedPxPerMm)

        val calibrated = RulerMath.scaleFor(display(), 16.4f)
        assertEquals(ScaleSource.CALIBRATED, calibrated.source)
        assertEquals(16.4f, calibrated.pxPerMm, 1e-5f)
        assertEquals(16.4f, calibrated.calibratedPxPerMm!!, 1e-5f)
        // 系统报告的值照样带着，给页面比较
        assertEquals(406.4f, calibrated.systemDpi, 1e-3f)
    }

    @Test
    fun `a corrupt stored calibration is ignored`() {
        // 和 ydpi、densityDpi 都差两倍以上
        assertEquals(ScaleSource.SYSTEM, RulerMath.scaleFor(display(), 40f).source)
        assertEquals(ScaleSource.SYSTEM, RulerMath.scaleFor(display(), Float.NaN).source)
        assertEquals(ScaleSource.SYSTEM, RulerMath.scaleFor(display(), 0f).source)
    }

    @Test
    fun `bogus ydpi falls back to the density bucket, then to a default`() {
        val bucket = RulerMath.scaleFor(display(ydpi = 0f, densityDpi = 440), null)
        assertEquals(ScaleSource.FALLBACK, bucket.source)
        assertEquals(440f / 25.4f, bucket.pxPerMm, 1e-4f)

        val nothing = RulerMath.scaleFor(display(ydpi = Float.NaN, densityDpi = 0), null)
        assertEquals(ScaleSource.FALLBACK, nothing.source)
        assertEquals(400f / 25.4f, nothing.pxPerMm, 1e-4f)

        // 校准在兜底之前
        assertEquals(ScaleSource.CALIBRATED, RulerMath.scaleFor(display(ydpi = 0f, densityDpi = 440), 17f).source)
    }

    @Test
    fun `calibrating against a bank card`() {
        // 卡片长边 85.60 mm 对上了离零线 1404 像素的横线 → 每毫米 16.40 像素，约 416.6 dpi
        val pxPerMm = RulerMath.calibrate(1404f, CalibrationReference.CARD_LONG.mm!!, display())!!
        assertEquals(16.402f, pxPerMm, 1e-3f)
        assertEquals(416.6f, RulerMath.dpiOf(pxPerMm), 0.1f)
        // 系统报告的长度短了 2.5%
        assertEquals(0.0251f, RulerMath.deviation(pxPerMm, 16f), 1e-3f)
        // 短边同理
        assertEquals(16f, RulerMath.calibrate(16f * 53.98f, CalibrationReference.CARD_SHORT.mm!!, display())!!, 1e-4f)
    }

    @Test
    fun `calibration far from every reported density is rejected`() {
        // 横线几乎没拖：10 mm 对 40 像素 → 4 px/mm，约 102 dpi，比 ydpi 和 densityDpi 都小一半以上
        assertNull(RulerMath.calibrate(40f, 10f, display()))
        // 超出可信范围
        assertNull(RulerMath.calibrate(1f, 85.6f, display()))
        assertNull(RulerMath.calibrate(0f, 85.6f, display()))
        assertNull(RulerMath.calibrate(100f, 0f, display()))
        assertNull(RulerMath.calibrate(Float.NaN, 85.6f, display()))
    }

    @Test
    fun `a phone that reports a wrong ydpi can still be calibrated`() {
        // ydpi 报成 160，真实约 420 dpi：和 ydpi 差 2.6 倍，但和界面密度档 420 一致
        val wrong = display(ydpi = 160f, densityDpi = 420)
        assertEquals(ScaleSource.SYSTEM, RulerMath.scaleFor(wrong, null).source)
        val pxPerMm = RulerMath.calibrate(85.6f * 16.5f, 85.6f, wrong)
        assertEquals(16.5f, pxPerMm!!, 1e-4f)
        assertEquals(ScaleSource.CALIBRATED, RulerMath.scaleFor(wrong, pxPerMm).source)
        // 系统什么都不可信时只看绝对范围
        assertTrue(RulerMath.isPlausibleCalibration(16.5f, display(ydpi = 0f, densityDpi = 0)))
        assertFalse(RulerMath.isPlausibleCalibration(100f, display(ydpi = 0f, densityDpi = 0)))
    }

    @Test
    fun `the display key ignores rotation`() {
        assertEquals("1080x2400", RulerMath.displayKey(1080, 2400))
        assertEquals("1080x2400", RulerMath.displayKey(2400, 1080))
        assertEquals("1080x2400", display(w = 2400, h = 1080).key)
        // 换分辨率档位是另一块「屏」
        assertEquals("1440x3200", RulerMath.displayKey(1440, 3200))
    }

    @Test
    fun `references that do not fit are skipped`() {
        // 16 px/mm：卡片长边要 85.6 × 16 × 1.08 ≈ 1479 像素
        assertEquals(CalibrationReference.CARD_LONG, RulerMath.defaultReference(1500f, 16f))
        assertEquals(CalibrationReference.CARD_SHORT, RulerMath.defaultReference(1400f, 16f))
        assertEquals(CalibrationReference.CUSTOM, RulerMath.defaultReference(900f, 16f))
        assertTrue(RulerMath.fits(85.6f, 1480f, 16f))
        assertFalse(RulerMath.fits(85.6f, 1470f, 16f))
        assertEquals(100f, RulerMath.maxLengthMm(1600f, 16f), 1e-4f)
        assertEquals(0f, RulerMath.maxLengthMm(Float.NaN, 16f), 0f)
    }

    @Test
    fun `custom length steps by half a millimetre and is clamped`() {
        assertEquals(50.5f, RulerMath.stepCustom(50f, 1), 0f)
        assertEquals(48.5f, RulerMath.stepCustom(50f, -3), 0f)
        // 多次步进不累积误差
        var mm = 10f
        repeat(181) { mm = RulerMath.stepCustom(mm, 1) }
        assertEquals(100.5f, mm, 0f)
        assertEquals(RulerMath.MIN_CUSTOM_MM, RulerMath.stepCustom(10f, -1), 0f)
        assertEquals(RulerMath.MAX_CUSTOM_MM, RulerMath.stepCustom(199.5f, 5), 0f)
    }

    @Test
    fun `millimetre ticks label whole centimetres`() {
        val ticks = RulerMath.ticks(RulerUnit.MM, 25.9f)
        assertEquals(26, ticks.size)
        assertEquals(RulerTick(0f, TickLevel.MAJOR, 0), ticks[0])
        assertEquals(RulerTick(5f, TickLevel.HALF, null), ticks[5])
        assertEquals(RulerTick(7f, TickLevel.MINOR, null), ticks[7])
        assertEquals(RulerTick(20f, TickLevel.MAJOR, 2), ticks[20])
        assertEquals(listOf(0, 1, 2), ticks.mapNotNull { it.label })
        assertTrue(RulerMath.ticks(RulerUnit.MM, Float.NaN).isEmpty())
        assertTrue(RulerMath.ticks(RulerUnit.MM, -1f).isEmpty())
    }

    @Test
    fun `inch ticks go down to a sixteenth`() {
        // 两英寸 = 50.8 mm：0..32 共 33 条（浮点误差不能丢掉最后一条）
        val ticks = RulerMath.ticks(RulerUnit.INCH, 50.8f)
        assertEquals(33, ticks.size)
        assertEquals(TickLevel.MINOR, ticks[1].level)
        assertEquals(TickLevel.EIGHTH, ticks[2].level)
        assertEquals(TickLevel.QUARTER, ticks[4].level)
        assertEquals(TickLevel.HALF, ticks[8].level)
        assertEquals(TickLevel.MAJOR, ticks[16].level)
        assertEquals(25.4f, ticks[16].mm, 1e-4f)
        assertEquals(listOf(0, 1, 2), ticks.mapNotNull { it.label })
    }

    @Test
    fun `readings are formatted per unit`() {
        assertEquals("63.5", RulerMath.formatLength(63.49f, RulerUnit.MM))
        assertEquals("2.50", RulerMath.formatLength(63.5f, RulerUnit.INCH))
        assertEquals("0.0", RulerMath.formatLength(-2f, RulerUnit.MM))
        assertEquals("—", RulerMath.formatLength(Float.NaN, RulerUnit.MM))
        assertEquals("85.60", RulerMath.formatReference(85.6f))
        assertEquals("416.6", RulerMath.formatDpi(416.6f))
        assertEquals("—", RulerMath.formatDpi(Float.POSITIVE_INFINITY))
    }

    @Test
    fun `percent uses an explicit sign and a true minus`() {
        assertEquals("+2.5%", RulerMath.formatPercent(0.0251f))
        assertEquals("−1.9%", RulerMath.formatPercent(-0.019f))
        assertEquals("0.0%", RulerMath.formatPercent(0.0004f))
        assertEquals("0.0%", RulerMath.formatPercent(-0.0004f))
        assertEquals("—", RulerMath.formatPercent(Float.NaN))
    }
}
