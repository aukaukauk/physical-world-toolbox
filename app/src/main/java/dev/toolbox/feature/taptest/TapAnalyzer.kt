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
 * 截取从起点前 [PRE_SECONDS] 开始。频谱从截取开头取到余音落回环境声 +[SPECTRUM_END_DB] 的地方
 * （至少 [MIN_SPECTRUM_SECONDS]，至多 [FFT_SIZE] 个采样）：开头 [PRE_SECONDS] 升余弦淡入、最后四分之一淡出、
 * 中间不加权，补 0 到 [FFT_SIZE]。再往后只剩环境声，算进去会把谱重心和频段往噪声那边拉，拉多少还随这一下的轻重变。
 * 不用 Hann 窗：敲击最响的就是开头那一下，Hann 窗会把它压成 0。
 *
 * 持有 FFT 和工作数组，有状态、不是线程安全的：每次订阅新建一个，只在一个线程里用。
 */
class TapAnalyzer(val sampleRateHz: Int) {
    private val fft = Fft(FFT_SIZE)
    private val re = DoubleArray(FFT_SIZE)
    private val im = DoubleArray(FFT_SIZE)
    private val power = DoubleArray(FFT_SIZE / 2)
    private val bands = DoubleArray(TapMath.BANDS)
    private val edges = SoundMath.logBandEdges(TapMath.BANDS, TapMath.LOW_HZ.toFloat(), TapMath.HIGH_HZ.toFloat())
    private val binHz = sampleRateHz.toFloat() / FFT_SIZE
    private val kLo = ceil(TapMath.LOW_HZ / binHz).toInt().coerceAtLeast(1)
    private val kHi = min(floor(TapMath.HIGH_HZ / binHz).toInt(), FFT_SIZE / 2 - 2)

    /** 起点前留多少个采样。 */
    val preSamples: Int = (PRE_SECONDS * sampleRateHz).roundToInt()

    private val minSpectrumSamples = (MIN_SPECTRUM_SECONDS * sampleRateHz).roundToInt()

    /**
     * 分析 [capture] 的前 [count] 个采样。[noiseMeanSquare] 是敲之前的环境声（均方），判断信噪比和余音的动态范围用。
     * 比环境声高不到 [MIN_SNR_DB] 时返回 null（不算一下敲击）。
     */
    fun analyze(capture: FloatArray, count: Int, noiseMeanSquare: Double): TapResult? {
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

        // 频谱取到余音连着两块落到环境声 +SPECTRUM_END_DB 以下的那块为止，去直流、淡入淡出、补 0
        val endLine = noiseDb + SPECTRUM_END_DB
        var end = p + 1
        while (end < blockCount) {
            val next = if (end + 1 < blockCount) levels[end + 1] else levels[end]
            if (levels[end] < endLine && next < endLine) break
            end++
        }
        val n = min(min(total, FFT_SIZE), max((end + 1) * block, minSpectrumSamples))
        var mean = 0.0
        for (i in 0 until n) mean += capture[i]
        mean /= n
        val fadeIn = min(preSamples, n / 2)
        val fadeOut = n / 4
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
            }
            im[i] = 0.0
        }
        fft.transform(re, im)
        for (k in power.indices) power[k] = re[k] * re[k] + im[k] * im[k]

        var kMax = kLo
        for (k in kLo..kHi) if (power[k] > power[kMax]) kMax = k
        val pMax = power[kMax]
        if (pMax <= 0.0) return null
        val dominant = SoundMath.interpolatedPeakHz(power, kMax, binHz).toDouble()

        var weighted = 0.0
        var sum = 0.0
        for (k in kLo..kHi) {
            weighted += k * binHz * power[k]
            sum += power[k]
        }
        val centroid = if (sum > 0.0) weighted / sum else dominant

        SoundMath.aggregateBands(power, binHz, edges, bands)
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

        /** 余音落到比环境声只高这么多，频谱就取到这里。 */
        const val SPECTRUM_END_DB = 10.0

        /** 频谱至少取这么长，太短的窗口分不开相邻的峰。 */
        const val MIN_SPECTRUM_SECONDS = 0.04

        const val PEAK_FLOOR_DB = -20.0
        private const val PEAK_FLOOR = 0.01
        const val MIN_PEAK_SPACING_HZ = 20.0
        const val MIN_PEAK_SPACING_FRACTION = 0.03

        private const val MIN_DB = -150.0
    }
}
