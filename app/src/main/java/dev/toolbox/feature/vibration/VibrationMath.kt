package dev.toolbox.feature.vibration

import dev.toolbox.core.fixed
import dev.toolbox.feature.sound.PowerSpectrum
import dev.toolbox.feature.sound.SoundMath
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 振动频谱的纯计算：实测采样率、把不等间隔的读数插值到等间隔、去均值、三轴功率谱相加、找主频。
 * 不依赖 Android，单元测试覆盖。FFT 和 Hann 窗用声级计的 [PowerSpectrum]（只调用，不改）。
 *
 * 为什么要重采样：加速度计的事件时间戳并不等间隔（驱动按批上报、调度抖动，间隔常差 ±10–30%），
 * 直接把读数当等间隔做 FFT，频率会按平均间隔算，峰会被抖动抹宽。先按实测采样率在等间隔的时刻上线性插值。
 */
object VibrationMath {

    const val STANDARD_GRAVITY = 9.80665

    /** 频谱柱数（原型：36 根，0 到奈奎斯特频率线性分）。 */
    const val BARS = 36

    /** 每次分析大约看多长的数据（秒）：0.4 Hz 左右的分辨率，换转速是 ±12 rpm 量级；再长，转速变化时跟得慢。 */
    const val WINDOW_SECONDS = 2.5

    /** 主频从这里往上找：再低的多半是手的晃动，不是机器的振动。 */
    const val MIN_PEAK_HZ = 2.0

    /** 振动（去掉重力和静态偏置后的合成 RMS）低于这个值（g）时不报主频：和手机加速度计静止时的噪声同量级。 */
    const val MIN_RMS_G = 0.003

    /** 主频那个 bin 的功率至少是搜索范围内功率中位数的这么多倍，才算「有明显的主频」。 */
    const val MIN_PROMINENCE = 12.0

    /** 频谱柱的显示范围（dB，相对 1 g²，按柱内功率）。手机静止时的噪声在下限附近，0.1 g 的振动约在 −25 dB。 */
    const val BAR_FLOOR_DB = -80f
    const val BAR_CEIL_DB = -10f

    /** FFT 点数的范围。 */
    const val MIN_FFT = 64
    const val MAX_FFT = 4096

    /**
     * 实测采样率（Hz）：[count] 条读数的时间戳（纳秒，递增）首尾相隔多久。不足两条或时间不前进时返回 null。
     */
    fun measuredRateHz(timestamps: LongArray, from: Int, count: Int): Double? {
        if (count < 2) return null
        val span = timestamps[from + count - 1] - timestamps[from]
        if (span <= 0) return null
        return (count - 1) * 1e9 / span
    }

    /** 按实测采样率选 FFT 点数：最接近 [rateHz] × [WINDOW_SECONDS] 的 2 的幂，限制在 [MIN_FFT]…[MAX_FFT]。 */
    fun fftSizeFor(rateHz: Double): Int {
        val target = rateHz * WINDOW_SECONDS
        var n = MIN_FFT
        while (n < MAX_FFT && n * 2 <= target * 1.4) n *= 2
        return n
    }

    /**
     * 线性插值到等间隔：在 t_i = [start] + i × [stepNanos]（i = 0…out.size−1）上取值。
     * [t] 递增，[from]…[from]+[count]−1 是有效区间；早于第一条或晚于最后一条的时刻取端点的值。
     */
    fun resample(
        t: LongArray,
        v: FloatArray,
        from: Int,
        count: Int,
        start: Long,
        stepNanos: Double,
        out: FloatArray,
    ) {
        require(count >= 1)
        val last = from + count - 1
        var j = from
        for (i in out.indices) {
            val ti = start + (i * stepNanos).toLong()
            while (j < last && t[j + 1] <= ti) j++
            out[i] = when {
                ti <= t[from] -> v[from]
                j >= last -> v[last]
                else -> {
                    val t0 = t[j]
                    val t1 = t[j + 1]
                    val f = if (t1 == t0) 0.0 else (ti - t0).toDouble() / (t1 - t0)
                    (v[j] + (v[j + 1] - v[j]) * f).toFloat()
                }
            }
        }
    }

    /**
     * 三轴读数（m/s²）在 [from]…[from]+[count]−1 里去掉各自的平均值（重力和静态偏置）后，合成向量的 RMS 和最大值，单位 g。
     */
    fun dynamicRmsAndPeak(x: FloatArray, y: FloatArray, z: FloatArray, from: Int, count: Int): Pair<Double, Double> {
        if (count <= 0) return 0.0 to 0.0
        var mx = 0.0
        var my = 0.0
        var mz = 0.0
        for (i in from until from + count) {
            mx += x[i]
            my += y[i]
            mz += z[i]
        }
        mx /= count
        my /= count
        mz /= count
        var sum = 0.0
        var peak = 0.0
        for (i in from until from + count) {
            val dx = x[i] - mx
            val dy = y[i] - my
            val dz = z[i] - mz
            val s = dx * dx + dy * dy + dz * dz
            sum += s
            if (s > peak) peak = s
        }
        return sqrt(sum / count) / STANDARD_GRAVITY to sqrt(peak) / STANDARD_GRAVITY
    }

    /** 减去平均值，返回平均值。 */
    fun removeMean(x: FloatArray): Float {
        var sum = 0.0
        for (v in x) sum += v
        val mean = (sum / x.size).toFloat()
        for (i in x.indices) x[i] -= mean
        return mean
    }

    /**
     * 主频：[minHz] 以上（不含 0 号 bin）功率最大的 bin，用相邻三个 bin 抛物线插值。
     * 峰不够突出（低于搜索范围内功率中位数的 [prominence] 倍）时返回 null。
     */
    fun dominantFrequency(
        power: DoubleArray,
        binHz: Double,
        minHz: Double = MIN_PEAK_HZ,
        prominence: Double = MIN_PROMINENCE,
    ): Double? {
        val first = maxOf(1, kotlin.math.ceil(minHz / binHz).toInt())
        // 最后一个 bin 贴着奈奎斯特频率，Hann 窗下没有右邻，不参与
        val end = power.size - 1
        if (first >= end) return null
        var best = first
        for (k in first until end) if (power[k] > power[best]) best = k
        val peak = power[best]
        if (peak <= 0.0 || belowThreshold(power, first, end, peak, prominence)) return null
        return SoundMath.interpolatedPeakHz(power, best, binHz.toFloat()).toDouble()
    }

    /**
     * 只判断峰值够不够高。原来的中位数取升序下标 n/2（偶数取较大的），只要 n/2+1 项
     * 不大于阈值就通过。保留原来的乘法和严格小于，避免除法在临界值上改变判定。
     */
    private fun belowThreshold(power: DoubleArray, first: Int, end: Int, peak: Double, prominence: Double): Boolean {
        val middle = (end - first) / 2
        if (prominence <= 0.0 || !prominence.isFinite()) {
            val band = power.copyOfRange(first, end)
            band.sort()
            return peak < band[middle] * prominence
        }
        var low = 0
        var missing = 0
        for (k in first until end) {
            val v = power[k]
            if (v.isNaN()) missing++ else if (!(peak < v * prominence)) low++
            if (low > middle) return false
        }
        // 浮点排序把 NaN 放在末尾。中位数本身是 NaN 时，原来的小于比较也不成立。
        return middle < end - first - missing
    }

    /**
     * [centerHz] 附近（左右各 [halfWidthBins] 个 bin，Hann 窗主瓣的宽度）的功率之和开方：这个频率分量的 RMS（g）。
     * 功率谱按「各 bin 之和 ≈ 信号均方」归一化（[PowerSpectrum]），幅度为 A 的正弦得到约 A / √2。
     */
    fun bandRms(power: DoubleArray, centerHz: Double, binHz: Double, halfWidthBins: Int = 2): Double {
        val center = kotlin.math.round(centerHz / binHz).toInt()
        val from = (center - halfWidthBins).coerceAtLeast(1)
        val to = (center + halfWidthBins).coerceAtMost(power.size - 1)
        var sum = 0.0
        for (k in from..to) sum += power[k]
        return sqrt(sum)
    }

    /**
     * 功率谱（每个 bin 的均方，g²）→ [bars] 根柱子：0 到奈奎斯特频率线性等分，每根柱是落在里面的 bin 的功率之和，
     * 按 [BAR_FLOOR_DB]…[BAR_CEIL_DB] 换成 0..1 的高度。0 号 bin（直流，已去均值）不计。
     */
    fun bars(power: DoubleArray, binHz: Double, nyquistHz: Double, bars: Int = BARS): FloatArray {
        val sums = DoubleArray(bars)
        val width = nyquistHz / bars
        for (k in 1 until power.size) {
            val i = ((k * binHz) / width).toInt().coerceIn(0, bars - 1)
            sums[i] += power[k]
        }
        return FloatArray(bars) { heightOf(sums[it]) }
    }

    /** 频率落在第几根柱子里。 */
    fun barIndex(hz: Double, nyquistHz: Double, bars: Int = BARS): Int =
        ((hz / nyquistHz) * bars).toInt().coerceIn(0, bars - 1)

    /** 柱内功率（g²）→ 0..1 的高度。 */
    fun heightOf(power: Double): Float {
        val db = if (power > 0.0) (10 * log10(power)).toFloat() else Float.NEGATIVE_INFINITY
        return ((db - BAR_FLOOR_DB) / (BAR_CEIL_DB - BAR_FLOOR_DB)).coerceIn(0f, 1f)
    }

    /** 频率（Hz）一位小数。 */
    fun formatHz(hz: Double): String = fixed(hz, 1)

    /** 整数 Hz（采样率、上限）。 */
    fun formatWholeHz(hz: Double): String = hz.roundToInt().toString()

    /** 转速：主频 × 60，取整。 */
    fun rpm(hz: Double): Int = (hz * 60).roundToInt()

    /** g 值：小于 0.1 时三位小数，否则两位。 */
    fun formatG(g: Double): String =
        if (g < 0.1) fixed(g, 3) else fixed(g, 2)
}

/**
 * 一次分析的结果。
 *
 * @property sampleRateHz 这段数据的实测采样率。
 * @property nyquistHz 实测采样率的一半：能分辨的最高频率（实际还受加速度计内部的低通限制，见页面说明）。
 * @property resolutionHz 频率分辨率（采样率 / FFT 点数）。
 * @property bars 频谱柱高度 0..1，[VibrationMath.BARS] 根。
 * @property dominantHz 主频；振动太弱或没有明显的峰时为 null。
 * @property rmsG 去掉重力和静态偏置后三轴合成的 RMS（g）。
 * @property peakG 这段数据里去偏置后合成加速度的最大值（g）。
 * @property dominantRmsG 主频分量的 RMS（g，三轴功率相加）；没有主频时为 null。按重采样后的数据算，
 *   线性插值在高频处有衰减（见 [VibrationAnalyzer.analyze]），靠近上限时偏低。
 */
class VibrationSpectrum(
    val sampleRateHz: Double,
    val nyquistHz: Double,
    val resolutionHz: Double,
    val bars: FloatArray,
    val dominantHz: Double?,
    val rmsG: Double,
    val peakG: Double,
    val dominantRmsG: Double? = null,
) {
    /** 主频所在的柱子；没有主频为 −1。 */
    val peakBar: Int get() = dominantHz?.let { VibrationMath.barIndex(it, nyquistHz, bars.size) } ?: -1

    /** 振动太弱：主频不报的原因之一。 */
    val tooWeak: Boolean get() = rmsG < VibrationMath.MIN_RMS_G
}

/**
 * 加速度读数的环形缓冲（时间戳 + 三轴，m/s²），以及在上面做的分析。由一个线程写、另一个线程分析；
 * 分析只在把读数拷出来的那一下占着锁，算的时候读数照样进得来，写的那条线程不用等一次 FFT。
 *
 * 读数中间断开太久（[MAX_GAP_NANOS]，例如页面退到后台又回来、共享流回放了一条旧读数）时清空重来，
 * 不把断口两边插值连起来。
 */
class VibrationAnalyzer(private val capacity: Int = 8192) {

    private val lock = Any()
    private val t = LongArray(capacity)
    private val x = FloatArray(capacity)
    private val y = FloatArray(capacity)
    private val z = FloatArray(capacity)
    private var head = 0
    private var size = 0

    // 分析用的工作区，只有分析的那条线程用
    private class Workspace(val n: Int) {
        val spectrum = PowerSpectrum(n)
        val sum = DoubleArray(n / 2)
        val bins = DoubleArray(n / 2)
        val resampled = FloatArray(n)
    }

    private var work: Workspace? = null
    private var tt = LongArray(0)
    private var tx = FloatArray(0)
    private var ty = FloatArray(0)
    private var tz = FloatArray(0)

    fun add(timestampNanos: Long, values: FloatArray) {
        if (values.size < 3) return
        synchronized(lock) {
            if (size > 0) {
                val lastT = t[(head + size - 1) % capacity]
                val gap = timestampNanos - lastT
                if (gap <= 0) return
                if (gap > MAX_GAP_NANOS) size = 0
            }
            val i = (head + size) % capacity
            t[i] = timestampNanos
            x[i] = values[0]
            y[i] = values[1]
            z[i] = values[2]
            if (size < capacity) size++ else head = (head + 1) % capacity
        }
    }

    fun clear() = synchronized(lock) { size = 0 }

    /**
     * 用最近的读数算一次。数据还不够一个窗口时返回 null，[progress] 给出已经攒了多少（0..1）。
     */
    fun analyze(progress: (Float) -> Unit = {}): VibrationSpectrum? {
        val held = copyOut()
        if (held < MIN_SAMPLES) {
            progress(0f)
            return null
        }
        // 用最近一秒左右的间隔估计采样率，选窗口长度；再用整个窗口的首尾重新估计
        val recent = minOf(held, RATE_PROBE_SAMPLES)
        val probeRate = VibrationMath.measuredRateHz(tt, held - recent, recent) ?: return null
        val n = VibrationMath.fftSizeFor(probeRate)
        val windowNanos = (n - 1) * 1e9 / probeRate
        val spanNanos = tt[held - 1] - tt[0]
        if (spanNanos < windowNanos) {
            progress((spanNanos / windowNanos).toFloat().coerceIn(0f, 1f))
            return null
        }
        progress(1f)
        // 窗口内的读数（多取一条在窗口左边，插值用）
        val windowStart = tt[held - 1] - windowNanos.toLong()
        var first = held - 1
        while (first > 0 && tt[first] > windowStart) first--
        val count = held - first
        val rate = VibrationMath.measuredRateHz(tt, first, count) ?: return null
        val step = 1e9 / rate
        val start = tt[held - 1] - ((n - 1) * step).toLong()

        val scratch = work?.takeIf { it.n == n } ?: Workspace(n).also { work = it }
        val sum = scratch.sum
        val bins = scratch.bins
        val resampled = scratch.resampled
        sum.fill(0.0)
        for (axis in 0..2) {
            val src = when (axis) {
                0 -> tx
                1 -> ty
                else -> tz
            }
            VibrationMath.resample(tt, src, first, count, start, step, resampled)
            for (i in resampled.indices) resampled[i] = (resampled[i] / VibrationMath.STANDARD_GRAVITY).toFloat()
            VibrationMath.removeMean(resampled)
            scratch.spectrum.compute(resampled, bins)
            for (k in sum.indices) sum[k] += bins[k]
        }
        // RMS 和峰值用原始读数算：线性插值本身是个低通（采样率 1/4 处幅度约 −2 dB，奈奎斯特处约 −8 dB），
        // 只影响频谱柱的高低，不影响主频的位置；幅度类读数不经过它
        val (rms, peak) = VibrationMath.dynamicRmsAndPeak(tx, ty, tz, first, count)
        val binHz = rate / n
        val nyquist = rate / 2
        val dominant = if (rms < VibrationMath.MIN_RMS_G) null else VibrationMath.dominantFrequency(sum, binHz)
        return VibrationSpectrum(
            sampleRateHz = rate,
            nyquistHz = nyquist,
            resolutionHz = binHz,
            bars = VibrationMath.bars(sum, binHz, nyquist),
            dominantHz = dominant,
            rmsG = rms,
            peakG = peak,
            dominantRmsG = dominant?.let { VibrationMath.bandRms(sum, it, binHz) },
        )
    }

    /**
     * 时间戳严格递增。先用最新的 [RATE_PROBE_SAMPLES] 条估计窗口，再二分找到窗口左边的那一点。
     * 复制范围同时覆盖估速和完整分析所需的数据。窗口长度的小数部分向上取整，防止恰好差不到一纳秒
     * 时误以为还没攒够。和 [analyze] 一样保留用于插值的左邻。
     */
    private fun copyStart(): Int {
        if (size <= RATE_PROBE_SAMPLES) return 0
        val limit = size - RATE_PROBE_SAMPLES
        val newest = t[(head + size - 1) % capacity]
        val span = newest - t[(head + limit) % capacity]
        if (span <= 0) return 0
        val rate = (RATE_PROBE_SAMPLES - 1) * 1e9 / span
        val n = VibrationMath.fftSizeFor(rate)
        val target = newest - kotlin.math.ceil((n - 1) * 1e9 / rate).toLong()
        var lo = 0
        var hi = limit
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (t[(head + mid) % capacity] <= target) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** 只复制估速和分析都覆盖得到的后缀。 */
    private fun copyOut(): Int = synchronized(lock) {
        if (size == 0) return@synchronized 0
        val offset = copyStart()
        val held = size - offset
        if (tt.size < held) {
            val length = minOf(capacity, Integer.highestOneBit(maxOf(256, held) - 1) * 2)
            tt = LongArray(length)
            tx = FloatArray(length)
            ty = FloatArray(length)
            tz = FloatArray(length)
        }
        val start = (head + offset) % capacity
        val older = minOf(held, capacity - start)
        t.copyInto(tt, 0, start, start + older)
        x.copyInto(tx, 0, start, start + older)
        y.copyInto(ty, 0, start, start + older)
        z.copyInto(tz, 0, start, start + older)
        val newer = held - older
        if (newer > 0) {
            t.copyInto(tt, older, 0, newer)
            x.copyInto(tx, older, 0, newer)
            y.copyInto(ty, older, 0, newer)
            z.copyInto(tz, older, 0, newer)
        }
        held
    }

    companion object {
        /** 相邻两条读数隔这么久就算断开（0.25 s）。 */
        const val MAX_GAP_NANOS = 250_000_000L

        /** 估计采样率至少要这么多条读数。 */
        const val MIN_SAMPLES = 32

        /** 估计采样率时看最近多少条。 */
        const val RATE_PROBE_SAMPLES = 256
    }
}
