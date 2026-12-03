package dev.toolbox.feature.sound

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 二阶节（biquad）：H(z) = (b0 + b1·z⁻¹ + b2·z⁻²) / (1 + a1·z⁻¹ + a2·z⁻²)。
 *
 * 转置直接 II 型，全程双精度：A 计权最低的极点在 20.6 Hz，48 kHz 下离单位圆只有约 0.003，
 * 单精度的系数和状态会让低频响应明显走样。有状态、不是线程安全的。
 */
class Biquad(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double,
) {
    private var s1 = 0.0
    private var s2 = 0.0

    /** 处理一个采样。 */
    fun process(x: Double): Double {
        val y = b0 * x + s1
        s1 = b1 * x - a1 * y + s2
        s2 = b2 * x - a2 * y
        return y
    }

    /** 清空状态，相当于之前的输入一直是 0。 */
    fun reset() {
        s1 = 0.0
        s2 = 0.0
    }

    /** 直流增益 H(1)。 */
    val dcGain: Double get() = (b0 + b1 + b2) / (1.0 + a1 + a2)

    /**
     * 把状态设成「输入一直是 [x]」时的稳态，返回这时的输出。
     * 开头就带着直流偏移的信号从这里起步，不会激起一个阶跃响应。
     */
    fun settle(x: Double): Double {
        val y = dcGain * x
        s2 = b2 * x - a2 * y
        s1 = b1 * x - a1 * y + s2
        return y
    }

    /** 数字角频率 [omega]（弧度 / 采样）处的幅度 |H(e^jω)|。 */
    fun magnitude(omega: Double): Double {
        val c1 = cos(omega)
        val sn1 = sin(omega)
        val c2 = cos(2 * omega)
        val sn2 = sin(2 * omega)
        // z⁻¹ = e^(−jω) = cos ω − j·sin ω
        val numRe = b0 + b1 * c1 + b2 * c2
        val numIm = -(b1 * sn1 + b2 * sn2)
        val denRe = 1.0 + a1 * c1 + a2 * c2
        val denIm = -(a1 * sn1 + a2 * sn2)
        return hypot(numRe, numIm) / hypot(denRe, denIm)
    }

    /** 两个极点都在单位圆内（稳定三角形：|a2| < 1 且 |a1| < 1 + a2）。 */
    val isStable: Boolean get() = abs(a2) < 1.0 && abs(a1) < 1.0 + a2
}

/**
 * IEC 61672-1 的 A 计权：按实际采样率设计的数字 IIR 滤波器，三个二阶节级联，1 kHz 处归一化为 0 dB。
 * 纯 Kotlin，不碰 Android。有状态、不是线程安全的。
 *
 * 模拟原型用标准给出的极点频率：
 * ```
 * H(s) = k·s⁴ / ((s + ω1)²·(s + ω2)·(s + ω3)·(s + ω4)²)，ωi = 2π·fi
 * f1 = 20.598997 Hz（二重）  f2 = 107.65265 Hz  f3 = 737.86223 Hz  f4 = 12194.217 Hz（二重）
 * ```
 * 拆成三节：
 * 1. s² / (s + ω1)²：双线性变换。两个零点在 z = 1，直流增益严格为 0，麦克风的直流偏移完全滤掉。
 * 2. s² / ((s + ω2)(s + ω3))：双线性变换。这两节的极点离奈奎斯特频率很远，频率压缩可以忽略（< 0.01 dB）。
 * 3. 1 / (s + ω4)²：**不用**双线性变换。f4 离奈奎斯特频率太近，双线性变换的频率压缩让高频掉得太快：
 *    10 kHz 处 48 kHz 采样低 1.2 dB、44.1 kHz 低 1.5 dB（还在 1 级容差内，但没必要差这么多）。
 *    这一节的二重极点改用匹配 z 变换（z = e^(−ω4/fs)），再配一个实零点 z = −β；
 *    β 取使这一节在 10 kHz 与 1 kHz 的幅度比和模拟原型完全一致的值，有闭式解（见 [highSectionZero]）。
 *
 * 结果（单元测试覆盖）：48 kHz 和 44.1 kHz 下，10 Hz–10 kHz 与 IEC 公式相差不到 0.02 dB；
 * 再往上略高于公式：12.5 kHz 约 +0.05 / +0.07 dB，16 kHz 约 +0.2 / +0.35 dB，都远在 1 级容差内。
 *
 * @param sampleRateHz 采样率，至少 [MIN_SAMPLE_RATE_HZ]。
 */
class AWeightingFilter(val sampleRateHz: Int) {
    private val sections: List<Biquad> = design(sampleRateHz)

    // 逐个采样调用，三节直接拿出来，省掉循环
    private val first = sections[0]
    private val second = sections[1]
    private val third = sections[2]

    /** 处理一个采样，返回 A 计权后的值。 */
    fun process(x: Double): Double = third.process(second.process(first.process(x)))

    /** 清空状态。 */
    fun reset() {
        sections.forEach { it.reset() }
    }

    /** 把状态设成「输入一直是 [x]」的稳态：从带直流偏移的信号中途起步时用，避免开头的瞬态。 */
    fun settle(x: Double) {
        var v = x
        for (s in sections) v = s.settle(v)
    }

    /** 设计出来的数字滤波器在 [freqHz] 处的增益（dB）。 */
    fun responseDb(freqHz: Double): Double {
        val omega = 2 * PI * freqHz / sampleRateHz
        var gain = 1.0
        for (s in sections) gain *= s.magnitude(omega)
        return 20 * log10(gain)
    }

    /** 每一节都稳定。 */
    val isStable: Boolean get() = sections.all { it.isStable }

    /** 三节的系数，测试和调试用。 */
    val biquads: List<Biquad> get() = sections

    companion object {
        const val F1_HZ = 20.598997
        const val F2_HZ = 107.65265
        const val F3_HZ = 737.86223
        const val F4_HZ = 12194.217

        /** 归一化的参考频率：A 计权在 1 kHz 为 0 dB。 */
        const val REFERENCE_HZ = 1000.0

        /** 高频节和模拟原型对齐的频率（采样率太低时取 0.4·fs）。 */
        const val HIGH_MATCH_HZ = 10_000.0

        /** 支持的最低采样率。麦克风实际只用 48 kHz 或 44.1 kHz。 */
        const val MIN_SAMPLE_RATE_HZ = 8_000

        /** IEC 61672-1 的 A 计权（模拟原型的闭式公式），1 kHz 为 0 dB。测试拿它当标准。 */
        fun analogDb(freqHz: Double): Double = analogRawDb(freqHz) - analogRawDb(REFERENCE_HZ)

        private fun analogRawDb(f: Double): Double {
            val f2 = f * f
            val num = F4_HZ * F4_HZ * f2 * f2
            val den = (f2 + F1_HZ * F1_HZ) *
                sqrt((f2 + F2_HZ * F2_HZ) * (f2 + F3_HZ * F3_HZ)) *
                (f2 + F4_HZ * F4_HZ)
            return 20 * log10(num / den)
        }

        /** 按采样率设计三节系数，顺序：低频 20.6 Hz 节（含归一化增益）、中频节、高频节。 */
        fun design(sampleRateHz: Int): List<Biquad> {
            require(sampleRateHz >= MIN_SAMPLE_RATE_HZ) { "采样率太低：$sampleRateHz" }
            val fs = sampleRateHz.toDouble()
            val k = 2 * fs
            // 双线性变换 s = 2fs·(z − 1)/(z + 1)：实极点 s = −ω 映射到 z = (2fs − ω)/(2fs + ω)
            fun bilinearPole(hz: Double): Double {
                val w = 2 * PI * hz
                return (k - w) / (k + w)
            }
            val p1 = bilinearPole(F1_HZ)
            val p2 = bilinearPole(F2_HZ)
            val p3 = bilinearPole(F3_HZ)
            val low = Biquad(1.0, -2.0, 1.0, -2 * p1, p1 * p1)
            val mid = Biquad(1.0, -2.0, 1.0, -(p2 + p3), p2 * p3)
            // 匹配 z 变换：s = −ω4 映射到 z = e^(−ω4/fs)
            val q = exp(-2 * PI * F4_HZ / fs)
            val high = Biquad(1.0, highSectionZero(fs, q), 0.0, -2 * q, q * q)
            // 1 kHz 归一化，增益并进第一节的分子（g、−2g、g 相加严格为 0，直流零点不受舍入影响）
            val omega = 2 * PI * REFERENCE_HZ / fs
            val g = 1.0 / (low.magnitude(omega) * mid.magnitude(omega) * high.magnitude(omega))
            return listOf(Biquad(g, -2 * g, g, low.a1, low.a2), mid, high)
        }

        /**
         * 高频节 (1 + β·z⁻¹) / (1 − q·z⁻¹)² 的零点 β：让这一节在 fh（10 kHz）与 1 kHz 的功率比
         * 等于模拟原型 1/(1 + (f/f4)²)² 的比值。
         *
         * 记 c = cos ω，|1 + β·e^(−jω)|² = 1 + 2βc + β²，条件化为
         * `1 + 2β·ch + β² = r·(1 + 2β·cr + β²)`，r 是去掉零点后还差的功率比。
         * 即 (1 − r)·β² + 2(ch − r·cr)·β + (1 − r) = 0：两个根互为倒数，取单位圆内的那个（最小相位）。
         * 没有实根时退回 β = 0（只有匹配 z 变换的极点），实际用到的采样率不会走到这里。
         */
        private fun highSectionZero(fs: Double, q: Double): Double {
            val fh = min(HIGH_MATCH_HZ, 0.4 * fs)
            val wh = 2 * PI * fh / fs
            val wr = 2 * PI * REFERENCE_HZ / fs
            // 二重极点的功率 |1 − q·e^(−jω)|⁻⁴ 和模拟原型的功率
            fun polePower(w: Double): Double {
                val d = 1 - 2 * q * cos(w) + q * q
                return 1.0 / (d * d)
            }
            fun analogPower(f: Double): Double {
                val d = 1 + (f / F4_HZ) * (f / F4_HZ)
                return 1.0 / (d * d)
            }
            val r = analogPower(fh) / analogPower(REFERENCE_HZ) * polePower(wr) / polePower(wh)
            val a = 1 - r
            val b = 2 * (cos(wh) - r * cos(wr))
            val disc = b * b - 4 * a * a
            if (a == 0.0 || disc < 0) return 0.0
            val root = (-b + sqrt(disc)) / (2 * a)
            return if (abs(root) <= 1.0) root else 1.0 / root
        }
    }
}
