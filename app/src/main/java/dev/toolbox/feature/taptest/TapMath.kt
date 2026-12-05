package dev.toolbox.feature.taptest

import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 一个谱峰。
 *
 * @property frequencyHz 频率（抛物线插值后）。
 * @property relativeDb 相对最强峰的电平（dB，最强的是 0，其余为负）。
 * @property ratioToDominant 频率是主频的几倍。
 */
data class TapPeak(val frequencyHz: Double, val relativeDb: Double, val ratioToDominant: Double)

/**
 * 一下敲击分析出来的结果（不可变，可以跨线程交给界面）。里面有数组，所以不是 data class，相等按引用比。
 *
 * @property dominantHz 主频：60 Hz–12 kHz 里最强的频率。
 * @property peaks 最多 [TapMath.MAX_PEAKS] 个谱峰，按频率从低到高；主频是其中之一。
 * @property centroidHz 谱重心（同一范围内按功率加权的平均频率）。
 * @property bandDb [TapMath.BANDS] 个对数频段相对最强频段的电平（dB，0 到 [TapMath.BAND_FLOOR_DB]）。
 * @property peakBand 主频落在哪个频段。
 * @property decay20Seconds 余音：从最响处降 20 dB 用的时间；动态范围不够、或者到截取末尾还没降够时为 null。
 * @property decayBeyondCapture 到截取末尾还没降够 20 dB（余音比截取还长）。
 * @property peakDbfs 最响的 5 ms 的电平（dBFS，高通之后）。
 * @property snrDb [peakDbfs] 比敲之前的环境声高多少。
 * @property clipped 有采样接近满幅。
 */
@Immutable
class TapResult(
    val dominantHz: Double,
    val peaks: List<TapPeak>,
    val centroidHz: Double,
    val bandDb: FloatArray,
    val peakBand: Int,
    val decay20Seconds: Double?,
    val decayBeyondCapture: Boolean,
    val peakDbfs: Double,
    val snrDb: Double,
    val clipped: Boolean,
)

/** 当前这一下比参照怎么样。按 [TapMath.compare] 里的顺序判，只说差别，不说好坏。 */
enum class TapVerdict {
    SIMILAR,
    DULLER_LONGER,
    DULLER,
    LONGER,
    BRIGHTER,
    SHORTER,
    DIFFERENT,
}

/**
 * 当前这一下和参照的比较。
 *
 * @property centroidRatio 谱重心之比（当前 ÷ 参照）。
 * @property dominantRatio 主频之比。
 * @property decayRatio 余音之比；任一方算不出余音时为 null。
 * @property forceDeltaDb 当前比参照响多少 dB（负数是更轻）。
 * @property similarity 两条频段曲线的相关系数，0..1（负相关当 0）。
 */
data class TapComparison(
    val centroidRatio: Double,
    val dominantRatio: Double,
    val decayRatio: Double?,
    val forceDeltaDb: Double,
    val similarity: Double,
    val verdict: TapVerdict,
) {
    /** 力度差得太多，比较不太可信，要提醒。 */
    val forceWarning: Boolean get() = abs(forceDeltaDb) > TapMath.FORCE_WARNING_DB
}

/** 敲击听诊的比较和格式化（纯函数）。阈值都是没在真的瓷砖、墙面上标定过的起点，集中放在这里。 */
object TapMath {
    /** 频段数和范围：柱状图和相似度都用它。 */
    const val BANDS = 40
    const val LOW_HZ = 60.0
    const val HIGH_HZ = 12_000.0

    /** 频段电平的下限（相对最强频段）。 */
    const val BAND_FLOOR_DB = -50.0

    const val MAX_PEAKS = 5

    /** 「差不多」：相关系数至少这么高，谱重心差在 ±[SIMILAR_CENTROID_TOLERANCE] 以内，余音之比在下面的范围里。 */
    const val SIMILAR_MIN_SIMILARITY = 0.85
    const val SIMILAR_CENTROID_TOLERANCE = 0.15
    const val SIMILAR_DECAY_MIN = 0.7
    const val SIMILAR_DECAY_MAX = 1.4

    /** 谱重心低到参照的这么多倍以下算「低沉」，高到这么多倍以上算「清脆」。 */
    const val DULLER_CENTROID = 0.85
    const val BRIGHTER_CENTROID = 1.18

    /** 余音长到参照的这么多倍以上算「更长」，短到这么多倍以下算「更短」。 */
    const val LONGER_DECAY = 1.3
    const val SHORTER_DECAY = 0.7

    /** 力度差超过这么多 dB 要提醒。 */
    const val FORCE_WARNING_DB = 6.0

    /** 余音超过截取长度时显示的上限（毫秒）。 */
    const val DECAY_LIMIT_MS = 1500

    fun compare(reference: TapResult, current: TapResult): TapComparison {
        val centroidRatio = current.centroidHz / reference.centroidHz
        val dominantRatio = current.dominantHz / reference.dominantHz
        val rd = reference.decay20Seconds
        val cd = current.decay20Seconds
        val decayRatio = if (rd != null && cd != null && rd > 0.0) cd / rd else null
        val similarity = correlation(reference.bandDb, current.bandDb).coerceAtLeast(0.0)
        return TapComparison(
            centroidRatio = centroidRatio,
            dominantRatio = dominantRatio,
            decayRatio = decayRatio,
            forceDeltaDb = current.peakDbfs - reference.peakDbfs,
            similarity = similarity,
            verdict = verdict(centroidRatio, decayRatio, similarity),
        )
    }

    /** 按顺序判：差不多 → 低沉且余音长 → 低沉 → 余音长 → 清脆 → 余音短 → 不一样。 */
    fun verdict(centroidRatio: Double, decayRatio: Double?, similarity: Double): TapVerdict = when {
        similarity >= SIMILAR_MIN_SIMILARITY &&
            abs(centroidRatio - 1.0) < SIMILAR_CENTROID_TOLERANCE &&
            (decayRatio == null || decayRatio in SIMILAR_DECAY_MIN..SIMILAR_DECAY_MAX) -> TapVerdict.SIMILAR
        centroidRatio <= DULLER_CENTROID && decayRatio != null && decayRatio >= LONGER_DECAY -> TapVerdict.DULLER_LONGER
        centroidRatio <= DULLER_CENTROID -> TapVerdict.DULLER
        decayRatio != null && decayRatio >= LONGER_DECAY -> TapVerdict.LONGER
        centroidRatio >= BRIGHTER_CENTROID -> TapVerdict.BRIGHTER
        decayRatio != null && decayRatio <= SHORTER_DECAY -> TapVerdict.SHORTER
        else -> TapVerdict.DIFFERENT
    }

    /**
     * 皮尔逊相关系数。长度不同时只比前面共同的部分；有一条是平的（方差为 0）时，两条完全一样算 1，否则算 0。
     */
    fun correlation(a: FloatArray, b: FloatArray): Double {
        val n = minOf(a.size, b.size)
        if (n == 0) return 0.0
        var ma = 0.0
        var mb = 0.0
        for (i in 0 until n) {
            ma += a[i]
            mb += b[i]
        }
        ma /= n
        mb /= n
        var sab = 0.0
        var saa = 0.0
        var sbb = 0.0
        for (i in 0 until n) {
            val da = a[i] - ma
            val db = b[i] - mb
            sab += da * db
            saa += da * da
            sbb += db * db
        }
        if (saa <= 0.0 || sbb <= 0.0) {
            for (i in 0 until n) if (a[i] != b[i]) return 0.0
            return 1.0
        }
        return (sab / sqrt(saa * sbb)).coerceIn(-1.0, 1.0)
    }

    /** 频段电平 → 柱高比例 0..1。 */
    fun barFraction(db: Float): Float = ((db - BAND_FLOOR_DB.toFloat()) / -BAND_FLOOR_DB.toFloat()).coerceIn(0f, 1f)

    /** 频率写成整数赫兹（两下之间方便逐位比，不换 kHz）。 */
    fun formatHz(hz: Double): String = hz.roundToInt().toString()

    /** 余音写成整数毫秒；超过 [DECAY_LIMIT_MS] 的写上限。 */
    fun formatDecayMs(seconds: Double): String = (seconds * 1000).roundToInt().coerceAtMost(DECAY_LIMIT_MS).toString()

    /** 相似度写成整数百分数。 */
    fun formatPercent(similarity: Double): String = (similarity * 100).roundToInt().coerceIn(0, 100).toString()

    /** 相对电平写成整数 dB，负号用 U+2212；四舍五入为 0 时不带负号。 */
    fun formatRelativeDb(db: Double): String {
        val v = db.roundToInt()
        return if (v < 0) "−${-v}" else v.toString()
    }

    /** 频率倍数，两位小数。 */
    fun formatRatio(ratio: Double): String = String.format(Locale.ROOT, "%.2f", ratio)

    /** 力度差的大小（整数 dB，不带符号；轻重由文案说）。 */
    fun forceMagnitudeDb(deltaDb: Double): Int = abs(deltaDb).roundToInt()
}
