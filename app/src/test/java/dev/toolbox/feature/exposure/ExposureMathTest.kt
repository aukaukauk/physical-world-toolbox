package dev.toolbox.feature.exposure

import dev.toolbox.feature.light.LightMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow

class ExposureMathTest {

    private val f28 = ExposureMath.DEFAULT_APERTURE_INDEX

    @Test
    fun evMatchesLightMeter() {
        // 和测光表同一个常数：2.5 lux → EV 0，318 lux → EV ≈ 7.0
        assertEquals(0.0, ExposureMath.ev100(2.5f)!!, 1e-9)
        assertEquals(LightMath.ev(318f)!!, ExposureMath.ev100(318f)!!, 0.0)
        assertNull(ExposureMath.ev100(0f))
        assertNull(ExposureMath.ev100(Float.NaN))
    }

    @Test
    fun readingThatDisplaysAsZeroHasNoExposure() {
        // 平滑后逼近 0 的照度：页面写「0 lx」，就不能再给出 EV 和快门
        assertEquals("0", LightMath.formatLux(0.001f))
        assertNull(ExposureMath.ev100(0.001f))
        assertNull(ExposureMath.shutter(0.001f, 800, f28))
    }

    @Test
    fun isoShiftsEvByStops() {
        assertEquals(1.0, ExposureMath.ev(0.0, 200), 1e-12)
        assertEquals(3.0, ExposureMath.ev(0.0, 800), 1e-12)
    }

    @Test
    fun aperturesAreThirdStops() {
        assertEquals(25, ExposureMath.APERTURE_LABELS.size)
        assertEquals("2.8", ExposureMath.APERTURE_LABELS[f28])
        assertEquals(2.0.pow(1.5), ExposureMath.aperture(f28), 1e-12)
        // 每个印的数字和准确值差不到 5%（f/5.6 = 5.66，f/11 = 11.3，f/22 = 22.6）
        ExposureMath.APERTURE_LABELS.forEachIndexed { i, label ->
            val exact = ExposureMath.aperture(i)
            assertTrue("$label vs $exact", abs(label.toDouble() - exact) / exact < 0.05)
        }
        // 相邻两档差 1/3 档：f² 之比 2^(1/3)
        val r = ExposureMath.aperture(5).pow(2) / ExposureMath.aperture(4).pow(2)
        assertEquals(2.0.pow(1.0 / 3), r, 1e-12)
    }

    @Test
    fun designExampleIndoor() {
        // 设计稿的样例：318 lux、ISO 100、f/2.8 → 约 1/16 s → 标准档 1/15
        val s = ExposureMath.shutter(318f, 100, f28)!!
        assertEquals("1/15", s.label)
        assertEquals(ShutterRange.IN_RANGE, s.range)
    }

    @Test
    fun sunny16Rule() {
        // 晴天 16 法则：直射日光约 100 000 lux（EV₁₀₀ ≈ 15.3），f/16、ISO 100 → 1/ISO 附近（相差不到 1 档）
        val f16 = ExposureMath.APERTURE_LABELS.indexOf("16")
        val s = ExposureMath.shutter(100_000f, 100, f16)!!
        assertTrue(s.label, s.label in setOf("1/100", "1/125", "1/160"))
    }

    @Test
    fun nearestShutterPicksLogNearest() {
        assertEquals("1/60", ExposureMath.nearestShutter(1 / 64.0)!!.label)
        assertEquals("1/125", ExposureMath.nearestShutter(1 / 128.0)!!.label)
        assertEquals("1/250", ExposureMath.nearestShutter(1 / 250.0)!!.label)
        assertEquals("1", ExposureMath.nearestShutter(1.0)!!.label)
        assertEquals("0.5", ExposureMath.nearestShutter(0.5)!!.label)
        assertEquals("1/3", ExposureMath.nearestShutter(0.32)!!.label)
        assertEquals("2.5", ExposureMath.nearestShutter(2.5)!!.label)
        assertEquals("30", ExposureMath.nearestShutter(30.0)!!.label)
        assertEquals("1/8000", ExposureMath.nearestShutter(1 / 8000.0)!!.label)
        assertNull(ExposureMath.nearestShutter(0.0))
        assertNull(ExposureMath.nearestShutter(Double.NaN))
    }

    @Test
    fun everyStandardShutterRoundTrips() {
        // 从 30 s 到 1/8000 s 每一档的准确值都映射回自己，相邻档相差 1/3 档
        var previous: StandardShutter? = null
        for (k in -15..39) {
            val t = 2.0.pow(-k / 3.0)
            val s = ExposureMath.nearestShutter(t)!!
            assertEquals(t, s.seconds, 1e-12)
            assertEquals(ShutterRange.IN_RANGE, s.range)
            if (previous != null) {
                assertEquals(1.0 / 3, ln(previous.seconds / s.seconds) / ln(2.0), 1e-9)
                assertFalse(previous.label == s.label)
            }
            previous = s
        }
    }

    @Test
    fun outOfRangeIsFlaggedAndClamped() {
        val dark = ExposureMath.nearestShutter(120.0)!!
        assertEquals("30", dark.label)
        assertEquals(ShutterRange.TOO_DARK, dark.range)
        val bright = ExposureMath.nearestShutter(1 / 50_000.0)!!
        assertEquals("1/8000", bright.label)
        assertEquals(ShutterRange.TOO_BRIGHT, bright.range)
    }

    @Test
    fun doublingIsoHalvesShutter() {
        val a = ExposureMath.shutterSeconds(8.0, 100, f28)
        val b = ExposureMath.shutterSeconds(8.0, 200, f28)
        assertEquals(2.0, a / b, 1e-12)
    }

    @Test
    fun evRange() {
        assertTrue(ExposureMath.evInRange(-2.0))
        assertTrue(ExposureMath.evInRange(18.0))
        assertFalse(ExposureMath.evInRange(18.1))
    }

    @Test
    fun uiStateDerivesShutter() {
        val s = ExposureUiState(lux = 318f)
        assertEquals("1/15", s.shutter?.label)
        assertEquals(100, s.iso)
        assertNull(ExposureUiState().shutter)
        assertFalse(ExposureUiState(apertureIndex = 0).canOpenAperture)
    }
}
