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

        val calibrated = RulerMath.scaleFor(display(), 16.4f)
        assertEquals(ScaleSource.CALIBRATED, calibrated.source)
        assertEquals(16.4f, calibrated.pxPerMm, 1e-5f)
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
    fun `calibration stays near one of the reported densities`() {
        // ydpi 是 16 px/mm，densityDpi 420 约 16.54 px/mm：各往外放 1.6 倍
        val range = RulerMath.calibrationRange(display())
        assertEquals(10f, range.start, 1e-3f)
        assertEquals(420f / 25.4f * 1.6f, range.endInclusive, 1e-3f)
        assertTrue(RulerMath.isPlausibleCalibration(16.4f, display()))
        assertFalse(RulerMath.isPlausibleCalibration(4f, display()))
        assertFalse(RulerMath.isPlausibleCalibration(Float.NaN, display()))
    }

    @Test
    fun `a phone that reports a wrong ydpi can still be calibrated`() {
        // ydpi 报成 160，真实约 420 dpi：和 ydpi 差 2.6 倍，但和界面密度档 420 一致
        val wrong = display(ydpi = 160f, densityDpi = 420)
        assertEquals(ScaleSource.SYSTEM, RulerMath.scaleFor(wrong, null).source)
        assertEquals(ScaleSource.CALIBRATED, RulerMath.scaleFor(wrong, 16.5f).source)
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
    fun `the usable length follows the scale`() {
        assertEquals(100f, RulerMath.maxLengthMm(1600f, 16f), 1e-4f)
        assertEquals(0f, RulerMath.maxLengthMm(Float.NaN, 16f), 0f)
    }

    @Test
    fun `a touch grabs the nearer line`() {
        assertEquals(RulerEdge.TOP, RulerMath.edgeAt(5f, 20f, 70f))
        assertEquals(RulerEdge.TOP, RulerMath.edgeAt(44f, 20f, 70f))
        assertEquals(RulerEdge.BOTTOM, RulerMath.edgeAt(46f, 20f, 70f))
        // 两条叠在一起：上面拖上面那条，下面拖下面那条，总能分开
        assertEquals(RulerEdge.TOP, RulerMath.edgeAt(29f, 30f, 30f))
        assertEquals(RulerEdge.BOTTOM, RulerMath.edgeAt(31f, 30f, 30f))
    }

    @Test
    fun `the reading moves out when the lines get close`() {
        fun spot(top: Float, bottom: Float) = RulerMath.readoutSpot(top, bottom, height = 100f, gap = 10f, area = 1000f)
        assertEquals(ReadoutSpot.INSIDE, spot(100f, 220f))
        assertEquals(ReadoutSpot.BELOW, spot(100f, 219f))
        assertEquals(ReadoutSpot.BELOW, spot(800f, 890f))
        assertEquals(ReadoutSpot.ABOVE, spot(800f, 891f))
        assertEquals(110f, RulerMath.readoutTop(ReadoutSpot.INSIDE, 100f, 220f, 100f, 10f), 0f)
        assertEquals(229f, RulerMath.readoutTop(ReadoutSpot.BELOW, 100f, 219f, 100f, 10f), 0f)
        assertEquals(690f, RulerMath.readoutTop(ReadoutSpot.ABOVE, 800f, 891f, 100f, 10f), 0f)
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
    }
}
