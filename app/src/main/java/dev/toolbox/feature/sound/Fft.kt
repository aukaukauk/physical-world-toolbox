package dev.toolbox.feature.sound

import java.lang.ref.SoftReference
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 复数 FFT（就地、迭代），大小固定为 2 的幂。旋转因子和位反转表在构造时算好，
 * 同一个对象可以反复用，但不是线程安全的。
 *
 * 一轮把每段分成四份（基 4，按频率抽取），比每次分两份少走一半的轮数；大小不是 4 的幂时最后补一轮分两份的。
 * 每一轮用到的旋转因子按用的顺序另存一份，挨着往下读，不用在一张大表里跳着取。
 *
 * 这样算出来的结果是按位反转的顺序排的，第 k 个在 `place[k]`。[transform] 最后把它们换回自然顺序；
 * 只需要把结果过一遍的（[PowerSpectrum]、[Autocorrelation]）用 [scramble]，照着 [place] 去取，省掉换位那一轮。
 */
class Fft(val size: Int) {
    init {
        require(size >= 2 && size and (size - 1) == 0) { "FFT 大小必须是 2 的幂：$size" }
    }

    /** [scramble] 以后第 k 个结果在哪个位置。位反转做两次等于没做，所以反过来查也是它。 */
    internal val place = IntArray(size).also { table ->
        val bits = Integer.numberOfTrailingZeros(size)
        for (i in 0 until size) table[i] = Integer.reverse(i) ushr (32 - bits)
    }

    /** 除了最后一轮，每轮一份：第 k 组依次是 w、w²、w³ 的实部和虚部，w = e^(−2πik / 这一轮的段长)。 */
    private val twiddles: Array<DoubleArray> = run {
        val stages = ArrayList<DoubleArray>()
        var length = size
        while (length > 4) {
            val quarter = length / 4
            val before = stages.lastOrNull()
            stages += if (before == null) {
                DoubleArray(quarter * 6) { i ->
                    val angle = 2.0 * PI * ((i / 6) * (i % 6 / 2 + 1)) / size
                    if (i % 2 == 0) cos(angle) else -sin(angle)
                }
            } else {
                // 段长是上一轮的四分之一：第 k 组就是上一轮的第 4k 组
                DoubleArray(quarter * 6) { i -> before[i / 6 * 24 + i % 6] }
            }
            length = quarter
        }
        stages.toTypedArray()
    }

    /** 就地变换。[re]、[im] 长度都是 [size]。 */
    fun transform(re: DoubleArray, im: DoubleArray) {
        scramble(re, im)
        for (i in 0 until size) {
            val j = place[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
    }

    /** 同 [transform]，但结果不换回自然顺序：第 k 个在 `place[k]`。 */
    internal fun scramble(re: DoubleArray, im: DoubleArray) {
        require(re.size == size && im.size == size)
        var length = size
        for (w in twiddles) {
            // 步长在运行时才知道，直接走分段，避免每级临时创建等差数列。
            var start = 0
            while (start < size) {
                splitByFour(re, im, w, start, length / 4)
                start += length
            }
            length /= 4
        }
        // 最后一轮旋转因子都是 1
        if (length == 4) finishByFour(re, im) else finishByTwo(re, im)
    }

    /** 把从 [start] 开始、长 4 × [quarter] 的一段分成四份 a、b、c、d，[w] 是这一轮的旋转因子。 */
    private fun splitByFour(re: DoubleArray, im: DoubleArray, w: DoubleArray, start: Int, quarter: Int) {
        var t = 0
        for (a in start until start + quarter) {
            val b = a + quarter
            val c = b + quarter
            val d = c + quarter
            val aRe = re[a]
            val aIm = im[a]
            val bRe = re[b]
            val bIm = im[b]
            val cRe = re[c]
            val cIm = im[c]
            val dRe = re[d]
            val dIm = im[d]
            val acRe = aRe + cRe
            val acIm = aIm + cIm
            val bdRe = bRe + dRe
            val bdIm = bIm + dIm
            re[a] = acRe + bdRe
            im[a] = acIm + bdIm
            // 结果按位反转的顺序放：第二份是乘 w² 的那一组，第三份才是乘 w 的
            var xRe = acRe - bdRe
            var xIm = acIm - bdIm
            var wRe = w[t + 2]
            var wIm = w[t + 3]
            re[b] = xRe * wRe - xIm * wIm
            im[b] = xRe * wIm + xIm * wRe
            // (a − c) 加上、减去 (b − d) 乘 −i
            val leftRe = aRe - cRe
            val leftIm = aIm - cIm
            val rightRe = bIm - dIm
            val rightIm = dRe - bRe
            xRe = leftRe + rightRe
            xIm = leftIm + rightIm
            wRe = w[t]
            wIm = w[t + 1]
            re[c] = xRe * wRe - xIm * wIm
            im[c] = xRe * wIm + xIm * wRe
            xRe = leftRe - rightRe
            xIm = leftIm - rightIm
            wRe = w[t + 4]
            wIm = w[t + 5]
            re[d] = xRe * wRe - xIm * wIm
            im[d] = xRe * wIm + xIm * wRe
            t += 6
        }
    }

    private fun finishByFour(re: DoubleArray, im: DoubleArray) {
        var a = 0
        while (a < size) {
            val aRe = re[a]
            val aIm = im[a]
            val bRe = re[a + 1]
            val bIm = im[a + 1]
            val cRe = re[a + 2]
            val cIm = im[a + 2]
            val dRe = re[a + 3]
            val dIm = im[a + 3]
            val acRe = aRe + cRe
            val acIm = aIm + cIm
            val bdRe = bRe + dRe
            val bdIm = bIm + dIm
            val leftRe = aRe - cRe
            val leftIm = aIm - cIm
            val rightRe = bIm - dIm
            val rightIm = dRe - bRe
            re[a] = acRe + bdRe
            im[a] = acIm + bdIm
            re[a + 1] = acRe - bdRe
            im[a + 1] = acIm - bdIm
            re[a + 2] = leftRe + rightRe
            im[a + 2] = leftIm + rightIm
            re[a + 3] = leftRe - rightRe
            im[a + 3] = leftIm - rightIm
            a += 4
        }
    }

    private fun finishByTwo(re: DoubleArray, im: DoubleArray) {
        var a = 0
        while (a < size) {
            val aRe = re[a]
            val aIm = im[a]
            val bRe = re[a + 1]
            val bIm = im[a + 1]
            re[a] = aRe + bRe
            im[a] = aIm + bIm
            re[a + 1] = aRe - bRe
            im[a + 1] = aIm - bIm
            a += 2
        }
    }
}

/**
 * 只读的系数表。常用的两个长度（功率谱和补零自相关）各留一个可回收的引用。
 * 两条线程同时初建最多各算一次；不共享输入、中间数组或结果，也不在分析循环里查表或加锁。
 */
private class RealPlan(val size: Int) {
    val fft = Fft(size)
    val cosTable = DoubleArray(size / 2 + 1) { cos(PI * it / size) }
    val sinTable = DoubleArray(size / 2 + 1) { -sin(PI * it / size) }

    companion object {
        @Volatile private var pitch = SoftReference<RealPlan>(null)
        fun correlation(size: Int): RealPlan {
            if (size != SoundMath.FFT_SIZE) return RealPlan(size)
            return pitch.get() ?: RealPlan(size).also { pitch = SoftReference(it) }
        }
    }
}

private class PowerPlan(size: Int) {
    val real = RealPlan(size / 2)
    // Hann 窗本来就由 Float 生成。乘法和求和仍用 Double，不再同时存两份系数。
    val window = SoundMath.hannWindow(size)
    val scale = 2.0 / (size.toDouble() * size * (window.sumOf { it.toDouble() * it } / size))

    companion object {
        @Volatile private var standard = SoftReference<PowerPlan>(null)
        fun get(size: Int): PowerPlan {
            if (size != SoundMath.FFT_SIZE) return PowerPlan(size)
            return standard.get() ?: PowerPlan(size).also { standard = SoftReference(it) }
        }
    }
}

/**
 * 加 Hann 窗做 FFT，得到单边功率谱（每个 bin 的均方贡献）。归一化使各 bin 之和约等于信号的均方：
 * 幅度为 A 的正弦，主瓣各 bin 加起来约为 A²/2。
 *
 * 采样是实数，相邻两个拼成一个复数，做一半长度的复数 FFT 就够；再把偶数位、奇数位两半各自的频谱拆开，合成整段的。
 */
class PowerSpectrum(val size: Int = SoundMath.FFT_SIZE) {
    init {
        require(size >= 4 && size and (size - 1) == 0) { "FFT 大小必须是 2 的幂：$size" }
    }

    private val half = size / 2
    private val plan = PowerPlan.get(size)
    private val fft = plan.real.fft
    private val window = plan.window
    private val scale = plan.scale
    private val re = DoubleArray(half)
    private val im = DoubleArray(half)
    private val cosTable = plan.real.cosTable
    private val sinTable = plan.real.sinTable

    /** 结果的长度是 size / 2，下标 k 对应 k·采样率/size Hz。[out] 可以复用。 */
    fun compute(samples: FloatArray, out: DoubleArray = DoubleArray(size / 2)): DoubleArray {
        require(samples.size == size)
        for (i in 0 until half) {
            re[i] = samples[2 * i].toDouble() * window[2 * i]
            im[i] = samples[2 * i + 1].toDouble() * window[2 * i + 1]
        }
        return transform(out)
    }

    /** 完整环形窗。取样时按原来的单精度去直流，不用先把采样展开到第二个数组。 */
    internal fun computeRing(samples: FloatArray, start: Int, mean: Float, out: DoubleArray) {
        require(samples.size == size && start in samples.indices)
        val mask = size - 1
        for (i in 0 until half) {
            val j = 2 * i
            re[i] = (samples[(start + j) and mask] - mean).toDouble() * window[j]
            im[i] = (samples[(start + j + 1) and mask] - mean).toDouble() * window[j + 1]
        }
        transform(out)
    }

    private fun transform(out: DoubleArray): DoubleArray {
        fft.scramble(re, im)
        val place = fft.place
        val dc = re[0] + im[0]
        out[0] = dc * dc * scale / 2
        for (k in 1..half / 2) {
            val a = place[k]
            val b = place[half - k]
            // 偶数位那一半的频谱；奇数位那一半的频谱，再乘 e^(−2πik / size)
            val evenRe = 0.5 * (re[a] + re[b])
            val evenIm = 0.5 * (im[a] - im[b])
            val oddRe = 0.5 * (im[a] + im[b])
            val oddIm = 0.5 * (re[b] - re[a])
            val turnedRe = oddRe * cosTable[k] - oddIm * sinTable[k]
            val turnedIm = oddRe * sinTable[k] + oddIm * cosTable[k]
            // 相加是第 k 个 bin，相减取共轭是第 half − k 个
            val sumRe = evenRe + turnedRe
            val sumIm = evenIm + turnedIm
            val differenceRe = evenRe - turnedRe
            val differenceIm = evenIm - turnedIm
            out[k] = (sumRe * sumRe + sumIm * sumIm) * scale
            out[half - k] = (differenceRe * differenceRe + differenceIm * differenceIm) * scale
        }
        return out
    }
}

/**
 * 一段实数信号的自相关：r(τ) = x[0]·x[τ] + x[1]·x[1 + τ] + …，音高检测用。
 *
 * 照定义是补零到两倍长度做 FFT，取功率谱，再变换回来。信号和功率谱都是实数，两次变换都能把相邻两个数拼成一个复数，
 * 用一半长度的复数 FFT 做完；功率谱算出来就直接写成第二次变换要的样子，中间不展开。
 *
 * 有状态（复用缓冲），不是线程安全的。
 */
internal class Autocorrelation(val size: Int) {
    private val plan = RealPlan.correlation(size)
    private val fft = plan.fft
    private val re = DoubleArray(size)
    private val im = DoubleArray(size)
    private val powerRe = DoubleArray(size)
    private val powerIm = DoubleArray(size)
    private val cosTable = plan.cosTable
    private val sinTable = plan.sinTable

    /** [x] 长度是 [size]；r(0) 到 r([maxLag]) 写进 [out]，[maxLag] 小于 [size]。 */
    fun compute(x: DoubleArray, out: DoubleArray, maxLag: Int) {
        require(x.size == size && maxLag in 0 until size)
        val half = size / 2
        for (i in 0 until half) {
            re[i] = x[2 * i]
            im[i] = x[2 * i + 1]
        }
        // 补的零
        re.fill(0.0, half, size)
        im.fill(0.0, half, size)
        fft.scramble(re, im)

        // 一次拆出第 k 个和第 size − k 个频点的功率（拆法同 PowerSpectrum），接着按「偶数位是实部、奇数位是虚部」
        // 拼成第二次变换的输入；写的是共轭，这样正变换就是逆变换
        val place = fft.place
        val lowest = re[0] + im[0]
        val highest = re[0] - im[0]
        powerRe[0] = 0.5 * (lowest * lowest + highest * highest)
        powerIm[0] = -0.5 * (lowest * lowest - highest * highest)
        for (k in 1..half) {
            val a = place[k]
            val b = place[size - k]
            val evenRe = 0.5 * (re[a] + re[b])
            val evenIm = 0.5 * (im[a] - im[b])
            val oddRe = 0.5 * (im[a] + im[b])
            val oddIm = 0.5 * (re[b] - re[a])
            val c = cosTable[k]
            val s = sinTable[k]
            val turnedRe = oddRe * c - oddIm * s
            val turnedIm = oddRe * s + oddIm * c
            val sumRe = evenRe + turnedRe
            val sumIm = evenIm + turnedIm
            val differenceRe = evenRe - turnedRe
            val differenceIm = evenIm - turnedIm
            val power = sumRe * sumRe + sumIm * sumIm
            val mirrored = differenceRe * differenceRe + differenceIm * differenceIm
            val mean = 0.5 * (power + mirrored)
            val spread = 0.5 * (power - mirrored)
            powerRe[k] = mean + spread * s
            powerIm[k] = -spread * c
            powerRe[size - k] = mean - spread * s
            powerIm[size - k] = -spread * c
        }
        fft.scramble(powerRe, powerIm)
        val scale = 1.0 / size
        for (lag in 0..maxLag) {
            val at = place[lag / 2]
            out[lag] = if (lag % 2 == 0) powerRe[at] * scale else -powerIm[at] * scale
        }
    }
}
