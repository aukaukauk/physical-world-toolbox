package dev.toolbox.feature.sound

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * [Fft]、[PowerSpectrum]、[Autocorrelation] 和最直白的写法（[Radix2]）逐点对照。声级计、频谱、音高、振动的读数都从这里来，
 * 算得再快，结果也只能差在浮点误差里。
 */
class FftTest {

    private val random = Random(20)

    /** 两个音、一点噪声、一点直流，幅度和麦克风的采样差不多。 */
    private fun signal(size: Int) = FloatArray(size) { i ->
        (0.4 * sin(2 * PI * 0.0371 * i + 0.3) + 0.05 * sin(2 * PI * 0.213 * i) + 0.02 * (random.nextDouble() - 0.5) + 0.01).toFloat()
    }

    private fun powersOfTwo(from: Int, to: Int) = generateSequence(from) { it * 2 }.takeWhile { it <= to }

    @Test
    fun `complex transform matches the plain one at every size`() {
        for (size in powersOfTwo(2, 16_384)) {
            val re = DoubleArray(size) { random.nextDouble(-1.0, 1.0) }
            val im = DoubleArray(size) { random.nextDouble(-1.0, 1.0) }
            val expectedRe = re.copyOf()
            val expectedIm = im.copyOf()
            Radix2.transform(expectedRe, expectedIm)
            Fft(size).transform(re, im)
            val peak = (0 until size).maxOf { hypot(expectedRe[it], expectedIm[it]) }
            assertArrayEquals("实部，$size 点", expectedRe, re, peak * TOLERANCE)
            assertArrayEquals("虚部，$size 点", expectedIm, im, peak * TOLERANCE)
        }
    }

    @Test
    fun `power spectrum matches the plain one at every size`() {
        for (size in powersOfTwo(4, 8_192)) {
            val samples = signal(size)
            val expected = Radix2.power(samples)
            val power = PowerSpectrum(size).compute(samples)
            assertEquals(size / 2, power.size)
            assertArrayEquals("$size 点", expected, power, expected.max() * TOLERANCE)
        }
    }

    @Test
    fun `power spectrum object can be used again`() {
        val spectrum = PowerSpectrum(1024)
        val a = signal(1024)
        val first = spectrum.compute(a)
        spectrum.compute(signal(1024))
        assertArrayEquals(first, spectrum.compute(a), 0.0)
        assertArrayEquals(DoubleArray(512), spectrum.compute(FloatArray(1024)), 0.0)
    }

    @Test
    fun `power spectrum rejects sizes that are not a power of two`() {
        // 4097 的一半取整以后正好是 2 的幂，也不能放过去
        for (size in listOf(1000, 4097)) assertThrows(IllegalArgumentException::class.java) { PowerSpectrum(size) }
    }

    @Test
    fun `autocorrelation matches the zero-padded transform at every size`() {
        for (size in powersOfTwo(2, 4_096)) {
            val x = signal(size).let { s -> DoubleArray(size) { s[it].toDouble() } }
            val expected = Radix2.autocorrelation(x)
            val out = DoubleArray(size)
            Autocorrelation(size).compute(x, out, size - 1)
            assertArrayEquals("$size 点", expected, out, expected[0] * TOLERANCE)
        }
    }

    @Test
    fun `autocorrelation stops at the longest lag asked for`() {
        val x = doubleArrayOf(1.0, 2.0, 3.0, 4.0)
        val out = DoubleArray(4) { -1.0 }
        Autocorrelation(4).compute(x, out, 2)
        assertArrayEquals(doubleArrayOf(30.0, 20.0, 11.0, -1.0), out, 1e-12)
    }

    private companion object {
        /** 相对于最高的那一点。 */
        const val TOLERANCE = 1e-9
    }
}

/** 教科书上的写法，只拿来对照：先按位反转换位，再一轮轮两两合并；实数也当复数算，自相关补零到两倍长度。 */
private object Radix2 {
    fun transform(re: DoubleArray, im: DoubleArray) {
        val size = re.size
        val bits = Integer.numberOfTrailingZeros(size)
        for (i in 0 until size) {
            val j = Integer.reverse(i) ushr (32 - bits)
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var length = 2
        while (length <= size) {
            val half = length / 2
            for (start in 0 until size step length) {
                for (k in 0 until half) {
                    val wRe = cos(2.0 * PI * k / length)
                    val wIm = -sin(2.0 * PI * k / length)
                    val a = start + k
                    val b = a + half
                    val tRe = re[b] * wRe - im[b] * wIm
                    val tIm = re[b] * wIm + im[b] * wRe
                    re[b] = re[a] - tRe
                    im[b] = im[a] - tIm
                    re[a] += tRe
                    im[a] += tIm
                }
            }
            length *= 2
        }
    }

    fun power(samples: FloatArray): DoubleArray {
        val size = samples.size
        val window = SoundMath.hannWindow(size)
        val re = DoubleArray(size) { samples[it].toDouble() * window[it] }
        val im = DoubleArray(size)
        transform(re, im)
        val scale = 2.0 / (size.toDouble() * size * (window.sumOf { it.toDouble() * it } / size))
        return DoubleArray(size / 2) { k -> (re[k] * re[k] + im[k] * im[k]) * if (k == 0) scale / 2 else scale }
    }

    fun autocorrelation(x: DoubleArray): DoubleArray {
        val re = x.copyOf(x.size * 2)
        val im = DoubleArray(re.size)
        transform(re, im)
        for (k in re.indices) {
            re[k] = re[k] * re[k] + im[k] * im[k]
            im[k] = 0.0
        }
        // 功率谱左右对称，再做一次正变换就是逆变换的 re.size 倍
        transform(re, im)
        return DoubleArray(x.size) { re[it] / re.size }
    }
}
