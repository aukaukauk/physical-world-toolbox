package dev.toolbox.feature.sound

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/** A 计权滤波器：和 IEC 61672-1 的名义值、公式对比，直流、稳定性、时域增益。 */
class AWeightingTest {

    /** 名义频率（按标准取 1 kHz·10^(n/10) 的精确值）、名义 A 计权、1 级容差（上偏、下偏）。 */
    private class Nominal(val label: String, val hz: Double, val db: Double, val plus: Double, val minus: Double)

    private fun exact(n: Int) = 1000.0 * 10.0.pow(n / 10.0)

    // IEC 61672-1:2013 表 3 的名义值和 1 级容差
    private val nominal = listOf(
        Nominal("31.5 Hz", exact(-15), -39.4, 2.0, 2.0),
        Nominal("63 Hz", exact(-12), -26.2, 1.5, 1.5),
        Nominal("125 Hz", exact(-9), -16.1, 1.5, 1.5),
        Nominal("250 Hz", exact(-6), -8.6, 1.4, 1.4),
        Nominal("500 Hz", exact(-3), -3.2, 1.4, 1.4),
        Nominal("1 kHz", exact(0), 0.0, 1.1, 1.1),
        Nominal("2 kHz", exact(3), 1.2, 1.6, 1.6),
        Nominal("4 kHz", exact(6), 1.0, 1.6, 1.6),
        Nominal("8 kHz", exact(9), -1.1, 2.1, 3.1),
        Nominal("10 kHz", exact(10), -2.5, 2.6, 3.6),
    )

    private val rates = intArrayOf(48_000, 44_100)

    @Test
    fun matchesIecNominalValuesWithinClass1() {
        for (rate in rates) {
            val filter = AWeightingFilter(rate)
            for (p in nominal) {
                val db = filter.responseDb(p.hz)
                assertTrue("$rate Hz 采样，${p.label}：$db", db <= p.db + p.plus && db >= p.db - p.minus)
                // 名义值只保留一位小数，实际设计和它的差不超过舍入误差加 0.05
                assertEquals("$rate Hz 采样，${p.label}", p.db, db, 0.1)
            }
        }
    }

    @Test
    fun followsTheIecFormulaFrom10HzTo10kHz() {
        for (rate in rates) {
            val filter = AWeightingFilter(rate)
            // 1/3 倍频程：10 Hz … 10 kHz
            for (n in -20..10) {
                val f = exact(n)
                assertEquals("$rate Hz 采样，$f Hz", AWeightingFilter.analogDb(f), filter.responseDb(f), 0.03)
            }
            assertEquals(0.0, filter.responseDb(1000.0), 1e-9)
        }
    }

    @Test
    fun staysWithinClass1AboveTenKilohertz() {
        // 12.5 kHz：+3.0 / −6.0；16 kHz：+3.5 / −17；20 kHz：+4.0 / −∞
        for (rate in rates) {
            val filter = AWeightingFilter(rate)
            for ((n, limits) in listOf(11 to (3.0 to 6.0), 12 to (3.5 to 17.0), 13 to (4.0 to Double.POSITIVE_INFINITY))) {
                val f = exact(n)
                val error = filter.responseDb(f) - AWeightingFilter.analogDb(f)
                assertTrue("$rate Hz 采样，$f Hz 偏差 $error", error <= limits.first && error >= -limits.second)
            }
        }
    }

    @Test
    fun formulaReproducesTheStandardTable() {
        // 公式本身：1 kHz 为 0，名义值四舍五入一致
        assertEquals(0.0, AWeightingFilter.analogDb(1000.0), 1e-12)
        for (p in nominal) assertEquals(p.label, p.db, AWeightingFilter.analogDb(p.hz), 0.05)
    }

    @Test
    fun dcGainIsExactlyZero() {
        for (rate in rates) {
            val sections = AWeightingFilter(rate).biquads
            assertEquals(0.0, sections.first().dcGain, 0.0)
            assertEquals(0.0, sections.fold(1.0) { g, s -> g * s.dcGain }, 0.0)
            // 1 Hz 已经低于 −100 dB
            assertTrue(AWeightingFilter(rate).responseDb(1.0) < -100)
        }
    }

    @Test
    fun constantInputDiesOutFromColdStart() {
        val filter = AWeightingFilter(48_000)
        var tail = 0.0
        for (i in 0 until 48_000) {
            val y = filter.process(0.25)
            if (i >= 24_000) tail = maxOf(tail, abs(y))
        }
        assertTrue("半秒后的残余 $tail", tail < 1e-9)
    }

    @Test
    fun settleAvoidsTheStartupTransient() {
        val filter = AWeightingFilter(48_000)
        filter.settle(0.25)
        var peak = 0.0
        repeat(4800) { peak = maxOf(peak, abs(filter.process(0.25))) }
        assertTrue("稳态起步后的输出 $peak", peak < 1e-12)
    }

    @Test
    fun stableAtEverySupportedRate() {
        for (rate in intArrayOf(8_000, 16_000, 22_050, 32_000, 44_100, 48_000, 96_000)) {
            val filter = AWeightingFilter(rate)
            assertTrue("$rate Hz", filter.isStable)
            assertEquals("$rate Hz 的 1 kHz 归一化", 0.0, filter.responseDb(1000.0), 1e-9)
            // 冲激响应 2 秒后衰减干净
            var total = 0.0
            var tail = 0.0
            for (i in 0 until 2 * rate) {
                val y = filter.process(if (i == 0) 1.0 else 0.0)
                total += y * y
                if (i >= 2 * rate - rate / 10) tail += y * y
            }
            assertTrue("$rate Hz 冲激响应的能量 $total", total.isFinite() && total > 0)
            assertTrue("$rate Hz 冲激响应的尾巴 $tail", tail < total * 1e-20)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTooLowSampleRate() {
        AWeightingFilter(4_000)
    }

    @Test
    fun sineGainInTheTimeDomain() {
        for (rate in rates) {
            for (freq in doubleArrayOf(50.0, 100.0, 1000.0, 4000.0)) {
                val filter = AWeightingFilter(rate)
                var inPower = 0.0
                var outPower = 0.0
                // 先跑半秒让 20.6 Hz 的极点稳下来，再量一秒
                for (i in 0 until rate * 3 / 2) {
                    val x = 0.1 * sin(2 * PI * freq * i / rate)
                    val y = filter.process(x)
                    if (i >= rate / 2) {
                        inPower += x * x
                        outPower += y * y
                    }
                }
                val gain = 10 * log10(outPower / inPower)
                assertEquals("$rate Hz 采样，$freq Hz", AWeightingFilter.analogDb(freq), gain, 0.05)
            }
        }
    }

    @Test
    fun biquadSettleIsTheSteadyState() {
        val b = Biquad(0.3, 0.2, 0.1, -0.5, 0.25)
        val y0 = b.settle(2.0)
        assertEquals(b.dcGain * 2.0, y0, 1e-12)
        repeat(10) { assertEquals(y0, b.process(2.0), 1e-12) }
        // 幅度响应：直流就是 dcGain
        assertEquals(abs(b.dcGain), b.magnitude(0.0), 1e-12)
        // 奈奎斯特处：(b0 − b1 + b2) / (1 − a1 + a2)
        assertEquals(abs((0.3 - 0.2 + 0.1) / (1 + 0.5 + 0.25)), b.magnitude(PI), 1e-12)
        assertTrue(b.isStable)
        assertTrue(!Biquad(1.0, 0.0, 0.0, -2.1, 1.1).isStable)
    }
}
