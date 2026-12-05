package dev.toolbox.feature.doppler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

class CarrierBasebandTest {

    /** 一秒的 0.2·cos(2π·hz·t)，按 [chunk] 分块推入，返回全部基带采样。 */
    private fun run(rate: Int, carrier: Double, hz: Double, chunk: Int): Pair<DoubleArray, DoubleArray> {
        val x = FloatArray(rate) { (0.2 * cos(2 * PI * hz * it / rate)).toFloat() }
        val bb = CarrierBaseband(rate, carrier)
        val re = ArrayList<Double>()
        val im = ArrayList<Double>()
        val outRe = DoubleArray(CarrierBaseband.maxOutputs(chunk))
        val outIm = DoubleArray(outRe.size)
        var i = 0
        while (i < x.size) {
            val n = minOf(chunk, x.size - i)
            val written = bb.push(x.copyOfRange(i, i + n), outRe, outIm)
            for (k in 0 until written) {
                re += outRe[k]
                im += outIm[k]
            }
            i += n
        }
        return re.toDoubleArray() to im.toDoubleArray()
    }

    private fun checkTone(rate: Int, carrier: Double, offset: Double) {
        val (re, im) = run(rate, carrier, carrier + offset, chunk = rate / 50)
        val fb = rate / 32.0
        val expected = 2 * PI * offset / fb
        assertTrue(re.size > 100)
        for (k in 10 until re.size) {
            assertEquals("模 @ $k", 0.1, hypot(re[k], im[k]), 0.1 * 0.03)
            // 相邻两个基带采样的相位差：z[k]·conj(z[k−1])
            val dr = re[k] * re[k - 1] + im[k] * im[k - 1]
            val di = im[k] * re[k - 1] - re[k] * im[k - 1]
            assertEquals("相位差 @ $k", expected, atan2(di, dr), kotlin.math.abs(expected) * 0.01)
        }
    }

    @Test
    fun `a tone 50 Hz above the carrier is a rotating phasor of half its amplitude`() {
        checkTone(48_000, 18_000.0, 50.0)
    }

    @Test
    fun `a tone below the carrier rotates the other way`() {
        val (re, im) = run(48_000, 18_000.0, 17_950.0, chunk = 960)
        val k = re.size / 2
        val di = im[k] * re[k - 1] - re[k] * im[k - 1]
        assertTrue(di < 0)
        checkTone(48_000, 18_000.0, -50.0)
    }

    @Test
    fun `the result does not depend on how the input is chunked`() {
        val (re1, im1) = run(48_000, 18_000.0, 18_050.0, chunk = 960)
        val (re2, im2) = run(48_000, 18_000.0, 18_050.0, chunk = 441)
        assertEquals(re1.size, re2.size)
        for (k in re1.indices) {
            assertEquals(re1[k], re2[k], 1e-9)
            assertEquals(im1[k], im2[k], 1e-9)
        }
    }

    @Test
    fun `it also works at 44_1 kHz`() {
        checkTone(44_100, 18_000.0, 50.0)
        checkTone(44_100, 6_000.0, -50.0)
    }

    @Test
    fun `one output per 32 inputs once the filter is full`() {
        val (re, _) = run(48_000, 18_000.0, 18_000.0, chunk = 960)
        // 第 64 个输入起每 32 个出一个：48000 / 32 − 1
        assertEquals(48_000 / 32 - 1, re.size)
    }
}
