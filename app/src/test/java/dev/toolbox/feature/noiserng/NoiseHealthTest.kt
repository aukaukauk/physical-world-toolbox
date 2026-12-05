package dev.toolbox.feature.noiserng

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

class NoiseHealthTest {

    @Test
    fun `repetition count cutoffs`() {
        assertEquals(61, HealthCutoffs.rct(500, 30))
        assertEquals(121, HealthCutoffs.rct(250, 30))
        // SP 800-90B §4.4.1 的例子：H = 2、α = 2^−20
        assertEquals(11, HealthCutoffs.rct(2000, 20))
    }

    @Test
    fun `adaptive proportion cutoffs`() {
        assertEquals(422, HealthCutoffs.apt(512, 500, 30))
        assertEquals(928, HealthCutoffs.apt(1024, 250, 30))
        // α = 2^−20 时和 SP 800-90B 表 2 的写法一致
        assertEquals(410, HealthCutoffs.apt(512, 500, 20))
        assertEquals(311, HealthCutoffs.apt(512, 1000, 20))
        assertEquals(177, HealthCutoffs.apt(512, 2000, 20))
        assertEquals(589, HealthCutoffs.apt(1024, 1000, 20))
        assertEquals(62, HealthCutoffs.apt(512, 4000, 20))
        assertEquals(13, HealthCutoffs.apt(512, 8000, 20))
    }

    @Test
    fun `log gamma matches factorials`() {
        var lnFactorial = 0.0
        for (n in 1..170) {
            lnFactorial += ln(n.toDouble())
            assertEquals(lnFactorial, HealthCutoffs.lnGamma(n + 1.0), 1e-9 * maxOf(1.0, lnFactorial))
        }
    }

    @Test
    fun `repetition count fails on the cutoff and starts over`() {
        val rct = RepetitionCountTest(61)
        repeat(60) { assertFalse(rct.add(2)) }
        assertTrue(rct.add(2))
        // 失败后计数归 1：再来 59 个不失败，第 60 个失败
        repeat(59) { assertFalse(rct.add(2)) }
        assertTrue(rct.add(2))
    }

    @Test
    fun `a different symbol resets the run`() {
        val rct = RepetitionCountTest(61)
        repeat(60) { assertFalse(rct.add(0)) }
        assertFalse(rct.add(1))
        repeat(59) { assertFalse(rct.add(0)) }
        rct.reset()
        repeat(60) { assertFalse(rct.add(0)) }
    }

    @Test
    fun `sensor lanes use 121`() {
        val rct = RepetitionCountTest(HealthCutoffs.rct(NoiseSource.GYROSCOPE.designMilli, NoiseParams.HEALTH_ALPHA_EXP))
        repeat(120) { assertFalse(rct.add(1)) }
        assertTrue(rct.add(1))
    }

    /** 一个窗口：参照符号 [first]，后面 [same] 个和它相同、[other] 个不同。返回失败了几次。 */
    private fun window(apt: AdaptiveProportionTest, first: Int, same: Int, other: Int): Int {
        var failures = 0
        if (apt.add(first)) failures++
        repeat(same) { if (apt.add(first)) failures++ }
        repeat(other) { if (apt.add(first xor 1)) failures++ }
        return failures
    }

    @Test
    fun `adaptive proportion counts the reference symbol`() {
        val apt = AdaptiveProportionTest(512, 422)
        assertEquals(0, window(apt, 0, 420, 91))
        assertEquals(1, window(apt, 0, 421, 90))
        // 下一个窗口重新取参照符号
        assertEquals(1, window(apt, 1, 421, 90))
        assertEquals(0, window(apt, 1, 0, 511))
    }

    @Test
    fun `adaptive proportion reports once per window`() {
        val apt = AdaptiveProportionTest(512, 422)
        assertEquals(1, window(apt, 3, 511, 0))
        apt.reset()
        assertEquals(1, window(apt, 2, 430, 81))
    }
}
