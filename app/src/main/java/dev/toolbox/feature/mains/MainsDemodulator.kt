package dev.toolbox.feature.mains

import dev.toolbox.feature.sound.SoundMath
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 把电网频率的 1 到 [MainsMath.HARMONICS] 倍各自附近的窄带搬到 0 频（零中频），每两个标称周期出一个复数点。
 *
 * 跳长 [hop] = 两个标称周期的采样数，窗长 [windowSize] = 4 跳（8 个标称周期）。每凑满一跳，对每条谐波 m 算
 * `z_m = Σ hann[i]·x[i]·exp(−j·2π·m·F·i/fs)`（i 是窗内的采样号）。一跳正好是 2m 个第 m 条谐波的整周期，
 * 每一跳的参考相位都相同，不用另记相位（前提是采样连续，不连续时由使用者 [reset]）。
 * 输入是 f Hz 的正弦时，第 m 条的基带序列 ∝ `exp(j·2π·(f − m·F)·k/R)`，R = F/2 是基带采样率。
 * 窗长 8 个标称周期，Hann 窗的零点落在 F 的整数倍附近，相邻谐波被压得很低。
 *
 * 只支持跳长是整数采样的组合（48 kHz、44.1 kHz 配 50、60 Hz 都是），见 [supports]。
 * 有状态、不是线程安全的：每次订阅新建一个，只在分析线程上用。
 */
class MainsDemodulator(val sampleRateHz: Int, val nominalHz: Int) {
    init {
        require(supports(sampleRateHz, nominalHz)) { "跳长不是整数：$sampleRateHz / $nominalHz" }
    }

    /** 两个标称周期的采样数。 */
    val hop: Int = 2 * sampleRateHz / nominalHz

    /** 窗长：8 个标称周期。 */
    val windowSize: Int = WINDOW_HOPS * hop

    /** 每条谐波最多留多少个基带点（[MainsMath.MAX_SECONDS] 秒）。 */
    val capacity: Int = MainsMath.basebandCapacity(nominalHz)

    // 每条谐波乘好 Hann 窗的参考正弦、余弦表；相位按整数取模再换角度，窗尾也不丢精度
    private val cosTable = Array(MainsMath.HARMONICS) { DoubleArray(windowSize) }
    private val sinTable = Array(MainsMath.HARMONICS) { DoubleArray(windowSize) }

    private val ring = FloatArray(windowSize)
    private var ringPos = 0
    private var untilNext = windowSize

    private val baseRe = Array(MainsMath.HARMONICS) { DoubleArray(capacity) }
    private val baseIm = Array(MainsMath.HARMONICS) { DoubleArray(capacity) }
    private var writePos = 0

    /** 每条谐波现有的基带点数（不超过 [capacity]）。 */
    var count: Int = 0
        private set

    init {
        val hann = SoundMath.hannWindow(windowSize)
        for (h in 0 until MainsMath.HARMONICS) {
            val cycles = (h + 1).toLong() * nominalHz
            for (i in 0 until windowSize) {
                val angle = 2 * PI * ((cycles * i) % sampleRateHz) / sampleRateHz
                cosTable[h][i] = hann[i] * cos(angle)
                sinTable[h][i] = -hann[i] * sin(angle)
            }
        }
    }

    /** 收下一段连续的采样，返回这次新出了几个基带点。 */
    fun process(samples: FloatArray): Int {
        var added = 0
        for (s in samples) {
            ring[ringPos] = s
            ringPos++
            if (ringPos == windowSize) ringPos = 0
            untilNext--
            if (untilNext == 0) {
                compute()
                added++
                untilNext = hop
            }
        }
        return added
    }

    /** 采样不连续了：丢掉窗里的采样和所有基带点，从头攒。 */
    fun reset() {
        ring.fill(0f)
        ringPos = 0
        untilNext = windowSize
        writePos = 0
        count = 0
    }

    /**
     * 第 [multiplier] 条谐波最近的 [n] 个基带点（按时间从旧到新）写进 [outRe]、[outIm] 的前 [n] 格。
     * [n] 超过现有点数时只写现有的，返回实际写了几个。
     */
    fun copyLatest(multiplier: Int, n: Int, outRe: DoubleArray, outIm: DoubleArray): Int {
        require(multiplier in 1..MainsMath.HARMONICS)
        val m = min(min(n, count), min(outRe.size, outIm.size))
        val re = baseRe[multiplier - 1]
        val im = baseIm[multiplier - 1]
        var src = (writePos - m + capacity) % capacity
        for (i in 0 until m) {
            outRe[i] = re[src]
            outIm[i] = im[src]
            src++
            if (src == capacity) src = 0
        }
        return m
    }

    /** 窗里最旧的采样在 [ringPos]：分两段乘参考表，免得每个采样都取模。 */
    private fun compute() {
        val tail = windowSize - ringPos
        for (h in 0 until MainsMath.HARMONICS) {
            val c = cosTable[h]
            val s = sinTable[h]
            var sr = 0.0
            var si = 0.0
            for (i in 0 until tail) {
                val x = ring[ringPos + i].toDouble()
                sr += x * c[i]
                si += x * s[i]
            }
            for (i in 0 until ringPos) {
                val x = ring[i].toDouble()
                sr += x * c[tail + i]
                si += x * s[tail + i]
            }
            baseRe[h][writePos] = sr
            baseIm[h][writePos] = si
        }
        writePos++
        if (writePos == capacity) writePos = 0
        if (count < capacity) count++
    }

    companion object {
        /** 窗长是几跳。 */
        const val WINDOW_HOPS = 4

        /** 这个采样率配这个标称频率时跳长是不是整数采样。 */
        fun supports(sampleRateHz: Int, nominalHz: Int): Boolean =
            sampleRateHz > 0 && nominalHz > 0 && (2L * sampleRateHz) % nominalHz == 0L
    }
}
