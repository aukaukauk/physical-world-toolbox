package dev.toolbox.feature.taptest

import dev.toolbox.feature.actimer.AudioFilters
import dev.toolbox.feature.actimer.powerDb
import dev.toolbox.feature.sound.Fft
import dev.toolbox.feature.sound.SoundMath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 截下来的一下敲击 → 主频、谱峰、谱重心、频段、余音（[TapResult]）。纯 Kotlin。
 *
 * 截取从起点前 [PRE_SECONDS] 开始。频谱取截取的前 [FFT_SIZE] 个采样（不够就全取）：开头 [PRE_SECONDS] 升余弦淡入、
 * 最后四分之一淡出、中间不加权，补 0 到 [FFT_SIZE]。不用 Hann 窗：敲击最响的就是开头那一下，Hann 窗会把它压成 0。
 *
 * 窗口里除了这一下还有环境声，轻重不同的两下，环境声占的比例不同，直接算会把轻的那下的谱重心和频段往噪声那边拉。
 * 窗口长度固定，环境声在每个 bin 上的贡献就能预先算出来（[expectNoise]）：谱重心用扣掉它之后的功率；
 * 频段也先扣掉它，再拿它兜底（只剩环境声的频段扣完只剩起伏，取环境声本身）。不按余音落到多低来截短窗口：
 * 一声脆响带着长长的低沉余音时，截在哪里随这一下的轻重变，谱重心也跟着变。主频和谱峰仍按原始功率找。
 *
 * 持有 FFT 和工作数组，有状态、不是线程安全的：每次订阅新建一个，只在一个线程里用。
 */
class TapAnalyzer(val sampleRateHz: Int) {
    private val fft = Fft(FFT_SIZE)
    private val re = DoubleArray(FFT_SIZE)
    private val im = DoubleArray(FFT_SIZE)
    private val power = DoubleArray(FFT_SIZE / 2)
    private val clean = DoubleArray(FFT_SIZE / 2)
    private val noisePower = DoubleArray(FFT_SIZE / 2)
    private val bands = DoubleArray(TapMath.BANDS)
    private val noiseBands = DoubleArray(TapMath.BANDS)
    private val noiseFft = Fft(NOISE_FFT_SIZE)
    private val noiseRe = DoubleArray(NOISE_FFT_SIZE)
    private val noiseIm = DoubleArray(NOISE_FFT_SIZE)
    private val noiseDensity = DoubleArray(NOISE_FFT_SIZE / 2 + 1)
    private val noiseWindow = DoubleArray(NOISE_FFT_SIZE) { 0.5 * (1 - cos(2 * PI * it / NOISE_FFT_SIZE)) }
    private val noiseWindowEnergy = noiseWindow.sumOf { it * it }
    private val edges = SoundMath.logBandEdges(TapMath.BANDS, TapMath.LOW_HZ.toFloat(), TapMath.HIGH_HZ.toFloat())
    private val binHz = sampleRateHz.toFloat() / FFT_SIZE
    private val kLo = ceil(TapMath.LOW_HZ / binHz).toInt().coerceAtLeast(1)
    private val kHi = min(floor(TapMath.HIGH_HZ / binHz).toInt(), FFT_SIZE / 2 - 2)

    /** 起点前留多少个采样。 */
    val preSamples: Int = (PRE_SECONDS * sampleRateHz).roundToInt()

    /**
     * 分析 [capture] 的前 [count] 个采样。[noiseMeanSquare] 是敲之前的环境声（均方），判断信噪比和余音的动态范围用；
     * [noise] 的前 [noiseCount] 个采样是敲之前那段环境声本身，用来估计它的频谱（见 [expectNoise]），没有时按白噪声算。
     * 比环境声高不到 [MIN_SNR_DB] 时返回 null（不算一下敲击）。
     */
    fun analyze(
        capture: FloatArray,
        count: Int,
        noiseMeanSquare: Double,
        noise: FloatArray? = null,
        noiseCount: Int = 0,
    ): TapResult? {
        val total = min(count, capture.size)
        if (total <= preSamples + 1) return null
        val noiseDb = powerDb(noiseMeanSquare, MIN_DB)

        // 余音和电平：整段高通 80 Hz（去掉直流和手持晃动），每 5 ms 一块的均方
        val block = max(1, (DECAY_BLOCK_SECONDS * sampleRateHz).roundToInt())
        val blockCount = total / block
        if (blockCount < 2) return null
        val levels = DoubleArray(blockCount)
        val hp = AudioFilters.highPass(DECAY_HIGH_PASS_HZ, sampleRateHz)
        var clipped = false
        for (b in 0 until blockCount) {
            var sum = 0.0
            for (i in b * block until (b + 1) * block) {
                val x = capture[i]
                if (abs(x) >= SoundMath.CLIP_THRESHOLD) clipped = true
                val y = hp.process(x.toDouble())
                sum += y * y
            }
            levels[b] = powerDb(sum / block, MIN_DB)
        }
        for (i in blockCount * block until total) if (abs(capture[i]) >= SoundMath.CLIP_THRESHOLD) clipped = true
        var p = 0
        for (b in 1 until blockCount) if (levels[b] > levels[p]) p = b
        val peakDbfs = levels[p]
        val snrDb = peakDbfs - noiseDb
        if (snrDb < MIN_SNR_DB) return null

        var decay: Double? = null
        var beyond = false
        if (peakDbfs - noiseDb >= MIN_DECAY_RANGE_DB) {
            val target = peakDbfs - DECAY_DROP_DB
            var j = p + 1
            while (j < blockCount) {
                val next = if (j + 1 < blockCount) levels[j + 1] else levels[j]
                if (levels[j] <= target && next <= target) break
                j++
            }
            if (j < blockCount) {
                // 在 j − 1 和 j 两块之间按 dB 线性插值，得到越线的位置（块的序号，可以是小数）
                val before = levels[j - 1]
                val after = levels[j]
                val t = if (before > after) ((before - target) / (before - after)).coerceIn(0.0, 1.0) else 1.0
                decay = (j - 1 + t - p) * block / sampleRateHz
            } else {
                beyond = true
            }
        }

        // 频谱：去直流、淡入淡出、补 0
        val n = min(total, FFT_SIZE)
        var mean = 0.0
        for (i in 0 until n) mean += capture[i]
        mean /= n
        val fadeIn = min(preSamples, n / 2)
        val fadeOut = n / 4
        var windowEnergy = 0.0
        for (i in 0 until FFT_SIZE) {
            if (i >= n) {
                re[i] = 0.0
            } else {
                val w = when {
                    i < fadeIn -> 0.5 * (1 - cos(PI * i / fadeIn))
                    i >= n - fadeOut -> 0.5 * (1 + cos(PI * (i - (n - fadeOut) + 1) / fadeOut))
                    else -> 1.0
                }
                re[i] = (capture[i] - mean) * w
                windowEnergy += w * w
            }
            im[i] = 0.0
        }
        fft.transform(re, im)
        for (k in power.indices) power[k] = re[k] * re[k] + im[k] * im[k]
        expectNoise(noise, noiseCount, noiseMeanSquare, windowEnergy)
        for (k in power.indices) clean[k] = power[k] - noisePower[k]

        var kMax = kLo
        for (k in kLo..kHi) if (power[k] > power[kMax]) kMax = k
        val pMax = power[kMax]
        if (pMax <= 0.0) return null
        val dominant = SoundMath.interpolatedPeakHz(power, kMax, binHz).toDouble()

        // 扣掉环境声之后个别 bin 会是负的，只要总和是正的就照常加权；总和不是正的，这一下淹没在环境声里了，取主频
        var weighted = 0.0
        var sum = 0.0
        for (k in kLo..kHi) {
            weighted += k * binHz * clean[k]
            sum += clean[k]
        }
        val centroid = if (sum > 0.0) (weighted / sum).coerceIn(kLo * binHz.toDouble(), kHi * binHz.toDouble()) else dominant

        SoundMath.aggregateBands(clean, binHz, edges, bands)
        SoundMath.aggregateBands(noisePower, binHz, edges, noiseBands)
        for (b in bands.indices) bands[b] = max(bands[b], noiseBands[b])
        var bandMax = 0.0
        for (v in bands) if (v > bandMax) bandMax = v
        val bandDb = FloatArray(TapMath.BANDS) { b ->
            if (bandMax > 0.0 && bands[b] > 0.0) {
                (10 * log10(bands[b] / bandMax)).coerceAtLeast(TapMath.BAND_FLOOR_DB).toFloat()
            } else {
                TapMath.BAND_FLOOR_DB.toFloat()
            }
        }
        var peakBand = 0
        for (b in 0 until TapMath.BANDS) if (dominant >= edges[b]) peakBand = b

        return TapResult(
            dominantHz = dominant,
            peaks = findPeaks(pMax, dominant),
            centroidHz = centroid,
            bandDb = bandDb,
            peakBand = peakBand,
            decay20Seconds = decay,
            decayBeyondCapture = beyond,
            peakDbfs = peakDbfs,
            snrDb = snrDb,
            clipped = clipped,
        )
    }

    /**
     * 环境声在这次频谱每个 bin 上预计贡献的功率，写进 [noisePower]。
     *
     * 敲之前那段环境声按 [NOISE_FFT_SIZE] 点、Hann 窗、一半重叠分块做 FFT，功率取平均，除以 Hann 窗的 Σw²，
     * 得到每个采样的方差密度（白噪声时处处约等于方差）；按频率线性插值到这次频谱的 bin 上，再乘这次加窗的 Σw²
     * （[windowEnergy]）。环境声不够一块时按白噪声算：处处是 [noiseMeanSquare] × [windowEnergy]。
     */
    private fun expectNoise(noise: FloatArray?, noiseCount: Int, noiseMeanSquare: Double, windowEnergy: Double) {
        val n = if (noise == null) 0 else min(noiseCount, noise.size)
        if (noise == null || n < NOISE_FFT_SIZE) {
            noisePower.fill(noiseMeanSquare * windowEnergy)
            return
        }
        var mean = 0.0
        for (i in 0 until n) mean += noise[i]
        mean /= n
        noiseDensity.fill(0.0)
        var segments = 0
        var from = 0
        while (from + NOISE_FFT_SIZE <= n) {
            for (i in 0 until NOISE_FFT_SIZE) {
                noiseRe[i] = (noise[from + i] - mean) * noiseWindow[i]
                noiseIm[i] = 0.0
            }
            noiseFft.transform(noiseRe, noiseIm)
            for (j in noiseDensity.indices) noiseDensity[j] += noiseRe[j] * noiseRe[j] + noiseIm[j] * noiseIm[j]
            segments++
            from += NOISE_FFT_SIZE / 2
        }
        val scale = windowEnergy / (segments * noiseWindowEnergy)
        // 这次频谱的第 k 个 bin 在环境声频谱里的位置是 k × NOISE_FFT_SIZE / FFT_SIZE
        val step = NOISE_FFT_SIZE.toDouble() / FFT_SIZE
        val lastPair = noiseDensity.size - 2
        for (k in noisePower.indices) {
            val position = k * step
            val j = min(position.toInt(), lastPair)
            val t = position - j
            noisePower[k] = (noiseDensity[j] * (1 - t) + noiseDensity[j + 1] * t) * scale
        }
    }

    /**
     * 谱峰：范围内比左邻高、不低于右邻、并且不低于最强峰 [PEAK_FLOOR_DB] 的 bin，按功率从大到小收；
     * 和已经收下的峰相距不到 max(20 Hz, 3%) 的跳过（同一个峰的肩膀），收满 [TapMath.MAX_PEAKS] 个为止。
     */
    private fun findPeaks(pMax: Double, dominant: Double): List<TapPeak> {
        val floorPower = pMax * PEAK_FLOOR
        val candidates = ArrayList<Int>()
        for (k in max(kLo, 1)..kHi) {
            val v = power[k]
            if (v >= floorPower && v > power[k - 1] && v >= power[k + 1]) candidates += k
        }
        candidates.sortByDescending { power[it] }
        val picked = ArrayList<TapPeak>()
        for (k in candidates) {
            val f = SoundMath.interpolatedPeakHz(power, k, binHz).toDouble()
            val tooClose = picked.any { abs(it.frequencyHz - f) < max(MIN_PEAK_SPACING_HZ, MIN_PEAK_SPACING_FRACTION * f) }
            if (tooClose) continue
            picked += TapPeak(
                frequencyHz = f,
                relativeDb = 10 * log10(power[k] / pMax),
                ratioToDominant = f / dominant,
            )
            if (picked.size == TapMath.MAX_PEAKS) break
        }
        picked.sortBy { it.frequencyHz }
        return picked
    }

    companion object {
        const val FFT_SIZE = 16_384
        const val PRE_SECONDS = 0.002
        const val DECAY_BLOCK_SECONDS = 0.005
        const val DECAY_HIGH_PASS_HZ = 80.0
        const val DECAY_DROP_DB = 20.0

        /** 最响处比环境声至少高这么多，才算余音（要降 20 dB，还要留出不被噪声顶住的余量）。 */
        const val MIN_DECAY_RANGE_DB = 26.0

        /** 比环境声高不到这么多不算一下敲击。 */
        const val MIN_SNR_DB = 15.0

        /** 估计环境声频谱时每块的点数：48 kHz 时约 43 ms，频率分辨率约 23 Hz。 */
        const val NOISE_FFT_SIZE = 2048

        const val PEAK_FLOOR_DB = -20.0
        private const val PEAK_FLOOR = 0.01
        const val MIN_PEAK_SPACING_HZ = 20.0
        const val MIN_PEAK_SPACING_FRACTION = 0.03

        private const val MIN_DB = -150.0
    }
}
