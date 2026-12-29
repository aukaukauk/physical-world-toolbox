package dev.toolbox.feature.colortemp

import dev.toolbox.core.camera.ColorCalibration
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.random.Random

class ColorTempMathTest {

    @Test
    fun standardIlluminantsHaveKnownCct() {
        // CIE 15:2004 的标准光源；CCT / Duv 参考值来自 Ohno 2014
        val a = ColorTempMath.cct(0.44757, 0.40745)
        assertEquals(2856.0, a.kelvin, 10.0)
        assertEquals(0.0, a.duv, 0.0005)
        val d50 = ColorTempMath.cct(0.34567, 0.35850)
        assertEquals(5003.0, d50.kelvin, 10.0)
        assertEquals(0.0033, d50.duv, 0.0005)
        val d65 = ColorTempMath.cct(0.31271, 0.32902)
        assertEquals(6504.0, d65.kelvin, 15.0)
        assertEquals(0.0032, d65.duv, 0.0005)
    }

    @Test
    fun duvSignAndRoundTripOffTheLocus() {
        for (t in listOf(2000.0, 2700.0, 4000.0, 5500.0, 8000.0, 10000.0)) {
            val p = ColorTempMath.planckUv(t)
            // 轨迹的法线方向（数值求切线再转 90°），朝 v 增大的一侧
            val q = ColorTempMath.planckUv(t * 1.001)
            var nu = -(q[1] - p[1])
            var nv = q[0] - p[0]
            val len = hypot(nu, nv)
            nu /= len
            nv /= len
            if (nv < 0) {
                nu = -nu
                nv = -nv
            }
            for (duv in listOf(-0.01, 0.0, 0.006)) {
                val r = ColorTempMath.nearestOnLocus(p[0] + duv * nu, p[1] + duv * nv)
                assertEquals("T=$t duv=$duv", t, r.kelvin, t * 0.002)
                assertEquals("T=$t duv=$duv", duv, r.duv, 2e-4)
            }
        }
    }

    /** 直接照定义找：每 2 mired 算一次轨迹上的点，再在最近的那一格两边黄金分割。 */
    private fun nearestByStepping(u: Double, v: Double): Cct {
        fun distance2(mired: Double): Double {
            val p = ColorTempMath.planckUv(1e6 / mired)
            return (u - p[0]) * (u - p[0]) + (v - p[1]) * (v - p[1])
        }
        val lo = 1e6 / ColorTempMath.MAX_K
        val hi = 1e6 / ColorTempMath.MIN_K
        var best = lo
        var bestD = Double.MAX_VALUE
        var m = lo
        while (m <= hi) {
            val d = distance2(m)
            if (d < bestD) {
                bestD = d
                best = m
            }
            m += 2.0
        }
        var a = (best - 2.0).coerceAtLeast(lo)
        var b = (best + 2.0).coerceAtMost(hi)
        val r = (sqrt(5.0) - 1) / 2
        while (b - a > 1e-6) {
            val c = b - r * (b - a)
            val d = a + r * (b - a)
            if (distance2(c) < distance2(d)) b = d else a = c
        }
        val kelvin = 1e6 / ((a + b) / 2)
        val p = ColorTempMath.planckUv(kelvin)
        return Cct(kelvin, hypot(u - p[0], v - p[1]) * if (v < p[1]) -1 else 1)
    }

    @Test
    fun nearestPointMatchesSteppingAlongTheLocus() {
        val random = Random(7)
        // 白光附近、两头以外都要有
        repeat(300) {
            val u = 0.15 + random.nextDouble() * 0.25
            val v = 0.27 + random.nextDouble() * 0.12
            val expected = nearestByStepping(u, v)
            val actual = ColorTempMath.nearestOnLocus(u, v)
            assertEquals("($u, $v)", expected.kelvin, actual.kelvin, expected.kelvin * 1e-6)
            assertEquals("($u, $v)", expected.duv, actual.duv, 1e-9)
        }
    }

    @Test
    fun chromaticityConversionsRoundTrip() {
        val uv = ColorTempMath.xyToUv(0.3127, 0.3290)
        val xy = ColorTempMath.uvToXy(uv[0], uv[1])
        assertEquals(0.3127, xy[0], 1e-9)
        assertEquals(0.3290, xy[1], 1e-9)
        assertNull(ColorTempMath.xyzToXy(doubleArrayOf(0.0, 0.0, 0.0)))
    }

    @Test
    fun matrixInverse() {
        val m = doubleArrayOf(2.0, 0.5, 0.1, 0.3, 1.5, -0.2, 0.0, 0.4, 1.2)
        val product = ColorTempMath.mul(m, ColorTempMath.invert(m)!!)
        assertArrayEquals(ColorTempMath.IDENTITY, product, 1e-12)
        assertNull(ColorTempMath.invert(DoubleArray(9)))
    }

    /** 一台假想相机：XYZ → 原生 RGB 的矩阵在标准 A 和 D65 下各一个（数值随意但可逆、和真实相机量级相当）。 */
    private val calibration = ColorCalibration(
        illuminant1 = 17,
        colorMatrix1 = listOf(0.92, -0.26, -0.11, -0.43, 1.28, 0.16, -0.08, 0.21, 0.58),
        calibration1 = listOf(1.02, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.97),
        illuminant2 = 21,
        colorMatrix2 = listOf(0.71, -0.15, -0.07, -0.47, 1.31, 0.18, -0.10, 0.22, 0.66),
        calibration2 = listOf(1.02, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.97),
    )

    @Test
    fun neutralPointIsMappedBackToTheIlluminant() {
        // 按同一套插值规则生成「相机看到的光源颜色」，应当准确还原光源色度和色温
        for (t in listOf(2400.0, 2850.0, 3500.0, 4500.0, 5500.0, 6500.0, 9000.0)) {
            val uv = ColorTempMath.planckUv(t)
            val xy = ColorTempMath.uvToXy(uv[0], uv[1])
            val xyz = ColorTempMath.xyToXyz(xy[0], xy[1])
            val neutral = ColorTempMath.apply(ColorTempMath.xyzToCamera(calibration, t), xyz).map { it * 0.37 }.toDoubleArray()
            val back = ColorTempMath.neutralToXy(neutral, calibration)
            assertNotNull(back)
            assertEquals(xy[0], back!![0], 1e-5)
            assertEquals(xy[1], back[1], 1e-5)
            assertEquals(t, ColorTempMath.cct(back[0], back[1]).kelvin, t * 0.002)
        }
    }

    @Test
    fun neutralFromWhiteBalanceGains() {
        val n = ColorTempMath.neutralFromGains(listOf(2.0f, 1.0f, 1.0f, 1.6f))!!
        // 增益是 Float，1.6f 本身就不精确
        assertArrayEquals(doubleArrayOf(0.5, 1.0, 0.625), n, 1e-6)
        assertNull(ColorTempMath.neutralFromGains(listOf(0f, 1f, 1f, 1f)))
        assertNull(ColorTempMath.neutralToXy(doubleArrayOf(1.0, -1.0, 1.0), calibration))
    }

    @Test
    fun singleIlluminantCalibrationUsesItsMatrix() {
        val matrix = calibration.colorMatrix2!!
        val single = ColorCalibration(illuminant1 = 21, colorMatrix1 = matrix)
        val m = ColorTempMath.xyzToCamera(single, 3000.0)
        assertArrayEquals(matrix.toDoubleArray(), m, 1e-12)
    }

    @Test
    fun interpolationIsLinearInInverseCct() {
        val m1 = DoubleArray(9) { 1.0 }
        val m2 = DoubleArray(9) { 3.0 }
        // 2850 K 与 6500 K 在倒数色温上的中点
        val mid = 2 / (1 / 2850.0 + 1 / 6500.0)
        assertEquals(2.0, ColorTempMath.interpolate(m1, 2850.0, m2, 6500.0, mid)[0], 1e-9)
        assertEquals(1.0, ColorTempMath.interpolate(m1, 2850.0, m2, 6500.0, 2000.0)[0], 1e-9)
        assertEquals(3.0, ColorTempMath.interpolate(m2, 6500.0, m1, 2850.0, 9000.0)[0], 1e-9)
        assertEquals(2850.0, ColorTempMath.illuminantKelvin(17)!!, 0.0)
        assertEquals(6500.0, ColorTempMath.illuminantKelvin(21)!!, 0.0)
        assertNull(ColorTempMath.illuminantKelvin(255))
    }

    @Test
    fun daylightPresetMapsNeutralGreyToD55() {
        // 日光预设下拍成中性灰的表面，说明光源就是预设假定的 D55（约 5500 K）
        val xy = ColorTempMath.daylightPresetXy(doubleArrayOf(0.2, 0.2, 0.2))!!
        val cct = ColorTempMath.cct(xy[0], xy[1])
        assertEquals(5500.0, cct.kelvin, 60.0)
        // 偏橙的白纸（白炽灯下）读出低色温
        val warm = ColorTempMath.daylightPresetXy(ColorTempMath.yuvToLinear(150.0, 100.0, 170.0))!!
        assertTrue(ColorTempMath.cct(warm[0], warm[1]).kelvin < 4000)
    }

    @Test
    fun formattingAndReferences() {
        assertEquals("5240", ColorTempMath.formatKelvin(5238.4))
        assertEquals(0, ColorTempMath.referenceIndex(2700.0))
        assertEquals(1, ColorTempMath.referenceIndex(4000.0))
        assertEquals(2, ColorTempMath.referenceIndex(5500.0))
        assertEquals(3, ColorTempMath.referenceIndex(6500.0))
        assertEquals(0f, ColorTempMath.scalePosition(1500.0), 0f)
        assertEquals(0.4375f, ColorTempMath.scalePosition(5500.0), 1e-6f)
        assertEquals(1f, ColorTempMath.scalePosition(12000.0), 0f)
    }

    @Test
    fun referenceKelvinFallsInItsOwnBand() {
        // 常见光源列表的每一档典型值，按 referenceIndex 正好落在自己那一档（高亮的正是它）
        assertEquals(4, ColorTempMath.REFERENCE_KELVIN.size)
        ColorTempMath.REFERENCE_KELVIN.forEachIndexed { i, k -> assertEquals(i, ColorTempMath.referenceIndex(k)) }
    }

    @Test
    fun kelvinColorRunsFromWarmToNeutral() {
        fun rgb(k: Double): IntArray {
            val argb = ColorTempMath.kelvinArgb(k)
            assertEquals(0xFF, argb ushr 24)
            return intArrayOf(argb shr 16 and 0xFF, argb shr 8 and 0xFF, argb and 0xFF)
        }
        val warm = rgb(2700.0)
        // 暖光：红拉满，蓝明显少
        assertEquals(255, warm[0])
        assertTrue(warm[2] < 200)
        // 6500 K 是 sRGB 的白点：三个通道都接近 255
        rgb(6500.0).forEach { assertTrue("6500 K 应接近白色：$it", it >= 245) }
        // 色温越高，蓝越多
        val blues = ColorTempMath.REFERENCE_KELVIN.map { rgb(it)[2] }
        assertEquals(blues.sorted(), blues)
        // 冷光：蓝拉满
        assertEquals(255, rgb(10000.0)[2])
    }

    /** 一串逐帧的画面亮度依次喂给 [ColorTempMath.exposureHint]，返回每一帧的提示。 */
    private fun hints(vararg ys: Double, start: ColorTempHint? = null): List<ColorTempHint?> {
        var h = start
        return ys.map { y -> ColorTempMath.exposureHint(h, y).also { h = it } }
    }

    @Test
    fun darkHintNeedsToClearTheExitThreshold() {
        val dark = ColorTempHint.DARK
        // 进入：低于 20 才算太暗
        assertEquals(listOf(null, null, dark), hints(30.0, 20.0, 19.9))
        // 退出：在 20–26 之间保持，到 26 才不算
        assertEquals(listOf(dark, dark, dark, null), hints(19.0, 22.0, 25.9, 26.0))
        // 没进过太暗时，20–26 之间就是正常
        assertEquals(listOf(null, null), hints(21.0, 25.0))
    }

    @Test
    fun brightHintNeedsToClearTheExitThreshold() {
        val bright = ColorTempHint.BRIGHT
        assertEquals(listOf(null, null, bright), hints(200.0, 240.0, 240.1))
        assertEquals(listOf(bright, bright, bright, null), hints(241.0, 238.0, 234.1, 234.0))
        assertEquals(listOf(null, null), hints(235.0, 239.0))
    }

    @Test
    fun brightnessHoveringAtTheThresholdDoesNotFlicker() {
        // 真机上那种情况：画面亮度在 20 上下来回。没有回差时提示每一帧都在出现、消失
        val ys = doubleArrayOf(21.0, 19.5, 20.5, 19.8, 21.5, 19.9, 22.0, 20.1, 23.0, 19.7, 21.0)
        val h = hints(*ys)
        val flips = h.zipWithNext().count { (a, b) -> a != b }
        assertEquals("只在第一次低于 20 时出现一次，之后一直保持", 1, flips)
        assertEquals(ColorTempHint.DARK, h.last())
        val bright = doubleArrayOf(239.0, 240.5, 239.5, 240.2, 238.0, 241.0, 236.0)
        assertEquals(1, hints(*bright).zipWithNext().count { (a, b) -> a != b })
    }

    @Test
    fun hintJumpsStraightBetweenDarkAndBright() {
        assertEquals(listOf(ColorTempHint.BRIGHT), hints(250.0, start = ColorTempHint.DARK))
        assertEquals(listOf(ColorTempHint.DARK), hints(5.0, start = ColorTempHint.BRIGHT))
        // 从太亮直接落到正常范围中间：不再是太亮
        assertEquals(listOf(null), hints(128.0, start = ColorTempHint.BRIGHT))
        // 读不出亮度（NaN）不算太暗也不算太亮
        assertEquals(listOf(null), hints(Double.NaN, start = ColorTempHint.DARK))
    }

    /** 一串逐次发布的 Duv 依次喂给 [ColorTempMath.offLocus]，返回每一次的判断。 */
    private fun offLocus(vararg duvs: Double, start: Boolean = false): List<Boolean> {
        var off = start
        return duvs.map { d -> ColorTempMath.offLocus(off, d).also { off = it } }
    }

    /** 一串逐次发布的色温依次喂给 [ColorTempMath.outOfRange]，返回每一次的判断。 */
    private fun outOfRange(vararg ks: Double, start: Boolean = false): List<Boolean> {
        var out = start
        return ks.map { k -> ColorTempMath.outOfRange(out, k).also { out = it } }
    }

    @Test
    fun offLocusNeedsToClearTheExitThreshold() {
        // 进入：|Duv| 超过 0.02 才算
        assertEquals(listOf(false, false, true), offLocus(0.015, 0.02, 0.0201))
        // 退出：在 0.017–0.02 之间保持，到 0.017 才不算；偏品红（负）一样
        assertEquals(listOf(true, true, true, false), offLocus(-0.021, -0.019, -0.0171, -0.017))
        // 没进过时，0.017–0.02 之间就是正常
        assertEquals(listOf(false, false), offLocus(0.018, -0.0195))
        // 从偏绿直接跳到偏品红：照样算偏离；读不出 Duv（NaN）不算
        assertEquals(listOf(true, true, false), offLocus(0.025, -0.03, Double.NaN))
    }

    @Test
    fun duvHoveringAtTheThresholdDoesNotFlicker() {
        // 偏绿的灯下，Duv 的 1 秒中位数在 0.02 上下来回。没有回差时提示每次发布都在出现、消失
        val duvs = doubleArrayOf(0.0195, 0.0203, 0.0198, 0.0207, 0.0192, 0.0201, 0.0189, 0.0204, 0.0185)
        val h = offLocus(*duvs)
        assertEquals("只在第一次超过 0.02 时出现一次，之后一直保持", 1, h.zipWithNext().count { (a, b) -> a != b })
        assertTrue(h.last())
    }

    @Test
    fun outOfRangeNeedsToClearTheExitThreshold() {
        // 低端：低于 2000 K 进入，回到约 2041 K 以上才退出
        assertEquals(listOf(false, false, true), outOfRange(2100.0, 2000.0, 1999.0))
        assertEquals(listOf(true, true, true, false), outOfRange(1990.0, 2010.0, 2040.0, 2041.0))
        // 高端：高于 10000 K 进入，回到约 9091 K 以下才退出
        assertEquals(listOf(false, false, true), outOfRange(9500.0, 10000.0, 10001.0))
        assertEquals(listOf(true, true, true, false), outOfRange(10100.0, 9800.0, 9091.0, 9090.0))
        // 没进过时，回差区间里就是正常
        assertEquals(listOf(false, false), outOfRange(2010.0, 9500.0))
        // 从一端直接跳到另一端：照样算超出；回到量程中间：不再超出
        assertEquals(listOf(true, true, false), outOfRange(1900.0, 12000.0, 5000.0))
    }

    @Test
    fun kelvinHoveringAtTheRangeEndsDoesNotFlicker() {
        val low = doubleArrayOf(2010.0, 1995.0, 2008.0, 1990.0, 2020.0, 1998.0, 2030.0)
        assertEquals(1, outOfRange(*low).zipWithNext().count { (a, b) -> a != b })
        val high = doubleArrayOf(9900.0, 10050.0, 9950.0, 10200.0, 9700.0, 10010.0, 9400.0)
        assertEquals(1, outOfRange(*high).zipWithNext().count { (a, b) -> a != b })
    }

    @Test
    fun rangeExitMarginMatchesTheDuvMarginAlongTheLocus() {
        // 两端的退出阈值离量程边界沿轨迹的距离，和 Duv 的回差（0.003）差不多
        val duvMargin = ColorTempMath.OFF_LOCUS_DUV - ColorTempMath.OFF_LOCUS_EXIT_DUV
        for ((edge, exit) in listOf(
            ColorTempMath.RANGE_LOW_K to ColorTempMath.RANGE_LOW_EXIT_K,
            ColorTempMath.RANGE_HIGH_K to ColorTempMath.RANGE_HIGH_EXIT_K,
        )) {
            val a = ColorTempMath.planckUv(edge)
            val b = ColorTempMath.planckUv(exit)
            assertEquals("$edge K → $exit K", duvMargin, hypot(a[0] - b[0], a[1] - b[1]), 0.001)
        }
        assertTrue(ColorTempMath.RANGE_LOW_EXIT_K in 2040.0..2042.0)
        assertTrue(ColorTempMath.RANGE_HIGH_EXIT_K in 9090.0..9092.0)
    }

    @Test
    fun statesLookAlikeWhenTheyReadTheSameAndTheDotDoesNotMove() {
        val a = ColorTempUiState(kelvin = 5430.2, lux = 812.1f, frontLux = 96.2f, hasFrontLux = true, method = CctMethod.SENSOR)
        assertTrue(a.looksLike(a.copy(kelvin = 5430.9, lux = 812.3f, frontLux = 96.4f)))
        // 写出来都是 5430，但刻度上的圆点该挪了
        assertFalse(a.looksLike(a.copy(kelvin = 5431.0)))
        assertFalse(a.looksLike(a.copy(lux = 813f)))
        assertFalse(a.looksLike(a.copy(frontLux = 97f)))
        assertFalse(a.looksLike(a.copy(kelvin = null)))
        assertFalse(a.looksLike(a.copy(hint = ColorTempHint.DARK)))
        assertFalse(a.looksLike(a.copy(offLocus = true)))
        assertFalse(a.looksLike(a.copy(cameraOpen = true)))
        // 取整到 10 K、分档的界线都在整数上，不会夹在同一个整数里
        for (edge in listOf(3000.0, 4500.0, 6000.0, 5435.0)) {
            assertFalse(ColorTempUiState(kelvin = edge - 0.01).looksLike(ColorTempUiState(kelvin = edge)))
        }
        // 刚好跨过量程的界线：差不到 1 K，但提示变了
        assertFalse(ColorTempUiState(kelvin = 10_000.0).looksLike(ColorTempUiState(kelvin = 10_000.5)))
    }

    @Test
    fun uiStateFlags() {
        assertTrue(ColorTempUiState(kelvin = 1800.0).outOfRange)
        assertFalse(ColorTempUiState(kelvin = 5000.0).outOfRange)
        assertEquals(2, ColorTempUiState(kelvin = 5240.0).referenceIndex)
        // 太暗时不写色温，也不说像哪种光；太亮时照写
        val dark = ColorTempUiState(kelvin = 5240.0, hint = ColorTempHint.DARK)
        assertNull(dark.shownKelvin)
        assertNull(dark.referenceIndex)
        assertEquals(5240.0, ColorTempUiState(kelvin = 5240.0, hint = ColorTempHint.BRIGHT).shownKelvin!!, 0.0)
    }
}
