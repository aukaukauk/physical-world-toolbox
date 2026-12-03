package dev.toolbox.feature.flicker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin

/**
 * 用合成的「条纹帧」检验频闪检测：按卷帘快门的方式逐行采样一个已知的亮度波形
 * （每行在自己的时刻开始曝光、积分曝光时间），叠上暗角、画面纹理和噪声。
 */
class FlickerMathTest {

    private val rowNs = 62_500.0 // 480 行读出 30 ms，和常见手机相当
    private val exposureNs = 250_000.0 // 1/4000 s
    private val frameNs = 37_300_000.0 // 帧时长 37.3 ms（页面实际请求的值）

    /**
     * @param light 亮度波形，参数是「周期数」（相位 / 2π），平均值任意。
     * @param scene 画面本身每行的反射率（静止不动）。
     */
    private fun frames(
        hz: Double,
        light: (Double) -> Double,
        count: Int = 12,
        rows: Int = 480,
        noise: Double = 0.003,
        seed: Long = 1,
        scene: (Int) -> Double = { 1.0 },
    ): List<FloatArray> {
        val rnd = Random(seed)
        val start = rnd.nextDouble() * 1e9
        return List(count) { k ->
            val t0 = start + k * frameNs + rnd.nextGaussian() * 20_000.0
            FloatArray(rows) { r ->
                val x = (r - (rows - 1) / 2.0) / ((rows - 1) / 2.0)
                val vignette = 0.4 * (1 - 0.25 * x * x) * (1 + 0.05 * x)
                var sum = 0.0
                val steps = 32
                for (i in 0 until steps) {
                    val t = (t0 + r * rowNs + (i + 0.5) / steps * exposureNs) * 1e-9
                    sum += light(hz * t)
                }
                (vignette * scene(r) * sum / steps * (1 + noise * rnd.nextGaussian())).toFloat()
            }
        }
    }

    private fun sine(depth: Double): (Double) -> Double = { p -> 1 + depth * sin(2 * PI * p) }

    private fun analyze(profiles: List<FloatArray>) = FlickerMath.analyze(profiles, rowNs, exposureNs)

    @Test
    fun sinusoidAt100HzFromMains() {
        val r = analyze(frames(100.0, sine(0.3)))!!
        assertEquals(100.0, r.frequencyHz, 1.0)
        assertEquals(0.3, r.percentFlicker, 0.02)
        // 正弦的闪烁指数 = 深度 / π
        assertEquals(0.3 / PI, r.flickerIndex, 0.01)
        assertTrue(FlickerMath.verdict(r, tooDark = false) is FlickerVerdict.Detected)
    }

    @Test
    fun rectifiedMainsAt120Hz() {
        // 全波整流的正弦（60 Hz 交流的白炽灯 / 简易 LED 驱动）：120 Hz、100% 调制、闪烁指数约 0.21
        val r = analyze(frames(120.0, { p -> abs(sin(PI * p)) }))!!
        assertEquals(120.0, r.frequencyHz, 1.2)
        // 只拟合到 5 次谐波，波谷的尖角还原不出来，深度约 0.89
        assertTrue("深度 ${r.percentFlicker}", r.percentFlicker > 0.8)
        assertEquals(0.21, r.flickerIndex, 0.03)
    }

    @Test
    fun pwmSquareWaveAt1kHz() {
        // 50% 占空比、全开全关的 PWM 调光
        val r = analyze(frames(1000.0, { p -> if (p - floor(p) < 0.5) 2.0 else 0.0 }))!!
        assertEquals(1000.0, r.frequencyHz, 10.0)
        assertTrue("深度 ${r.percentFlicker}", r.percentFlicker > 0.9)
        assertEquals(0.5, r.flickerIndex, 0.08)
    }

    @Test
    fun exposureIntegrationIsCompensated() {
        // 1.5 kHz 时 1/4000 s 的曝光把幅度压到约 78%，结果要还原回 20%
        val r = analyze(frames(1500.0, sine(0.2)))!!
        assertEquals(1500.0, r.frequencyHz, 15.0)
        assertEquals(0.2, r.percentFlicker, 0.02)
        assertEquals(0.2, r.amplitude, 0.02)
    }

    @Test
    fun weakFlickerIsStillFound() {
        val r = analyze(frames(300.0, sine(0.03)))!!
        assertEquals(300.0, r.frequencyHz, 3.0)
        assertEquals(0.03, r.percentFlicker, 0.01)
        assertTrue(FlickerMath.verdict(r, tooDark = false) is FlickerVerdict.Detected)
    }

    @Test
    fun steadyLightIsNotFlicker() {
        val r = analyze(frames(100.0, { 1.0 }))
        assertEquals(FlickerVerdict.None, FlickerMath.verdict(r, tooDark = false))
    }

    @Test
    fun stripedSceneUnderSteadyLightIsNotFlicker() {
        // 百叶窗一样的静止条纹（每 40 行一道），光源不闪：静止的部分被去掉，不能误报
        val blinds = { r: Int -> if ((r / 20) % 2 == 0) 1.0 else 0.6 }
        val r = analyze(frames(100.0, { 1.0 }, scene = blinds))
        assertEquals(FlickerVerdict.None, FlickerMath.verdict(r, tooDark = false))
    }

    @Test
    fun flickerIsFoundInFrontOfAStripedScene() {
        val blinds = { r: Int -> if ((r / 20) % 2 == 0) 1.0 else 0.6 }
        val r = analyze(frames(120.0, sine(0.25), scene = blinds))!!
        assertEquals(120.0, r.frequencyHz, 1.5)
        assertTrue(FlickerMath.verdict(r, tooDark = false) is FlickerVerdict.Detected)
    }

    @Test
    fun darknessOverridesTheResult() {
        val r = analyze(frames(100.0, sine(0.3)))
        assertEquals(FlickerVerdict.TooDark, FlickerMath.verdict(r, tooDark = true))
    }

    @Test
    fun notEnoughDataGivesNoResult() {
        assertNull(analyze(frames(100.0, sine(0.3), count = 2)))
        assertNull(FlickerMath.analyze(emptyList(), rowNs, exposureNs))
        assertNull(FlickerMath.analyze(frames(100.0, sine(0.3)), 0.0, exposureNs))
    }

    @Test
    fun exposureLimitsTheRange() {
        assertEquals(1.0, FlickerMath.exposureGain(100.0, null), 0.0)
        assertEquals(0.0, FlickerMath.exposureGain(1000.0, 0.001), 1e-9)
        assertTrue(FlickerMath.upperLimitHz(0.001) < 800)
        assertEquals(FlickerMath.MAX_HZ, FlickerMath.upperLimitHz(0.000125), 0.0)
    }

    @Test
    fun formatting() {
        assertEquals("120.0", FlickerMath.formatHz(120.04))
        assertEquals("1250", FlickerMath.formatHz(1249.6))
        assertEquals("38%", FlickerMath.formatPercent(0.381))
        assertEquals("0.11", FlickerMath.formatIndex(0.1132))
        assertEquals("1/4000", FlickerMath.formatExposure(250_000))
        val a = FlickerResult(100.0, 0.3, 0.1, 0.3, 0.9)
        assertTrue(FlickerMath.agrees(a, a.copy(frequencyHz = 102.0)))
        assertTrue(!FlickerMath.agrees(a, a.copy(frequencyHz = 110.0)))
    }
}
