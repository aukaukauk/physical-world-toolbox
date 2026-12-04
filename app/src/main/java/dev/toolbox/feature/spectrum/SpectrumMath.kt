package dev.toolbox.feature.spectrum

import dev.toolbox.feature.sound.SoundMath
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 主读数区画什么：柱状（当前的频谱）或频谱图（最近几秒随时间的变化）。 */
enum class SpectrumView { BARS, SPECTROGRAM }

/** 频率轴：对数（20 Hz 起，每个频段宽度按比例增加）或线性（0 起，每段一样宽）。 */
enum class FrequencyAxis { LOG, LINEAR }

/** 平均方式：实时（约 0.1 秒的指数平均）、平均（约 1 秒）、峰值保持（每个频率记最大值）。 */
enum class Averaging { LIVE, AVERAGE, PEAK_HOLD }

/**
 * 最强的那个频率。
 *
 * @property frequencyHz 抛物线插值后的频率。
 * @property meanSquare 峰两侧各 [SpectrumMath.PEAK_HALF_WIDTH] 个 bin 的功率之和（满幅方波 = 1），相当于那个单音的均方。
 */
data class PeakEstimate(val frequencyHz: Float, val meanSquare: Double)

/**
 * 频谱分析仪的纯计算：频段划分、峰值、平滑系数、坐标、格式化。FFT 和窗函数用声级计的
 * [dev.toolbox.feature.sound.PowerSpectrum]（只调用、不修改）。不碰 Android，全部有单元测试。
 */
object SpectrumMath {
    /** FFT 点数：48 kHz 时约 85 ms，分辨率约 11.7 Hz。 */
    const val FFT_SIZE = SoundMath.FFT_SIZE

    /** 柱子 / 频谱图的列数。 */
    const val BANDS = 40

    /** 对数轴的起点。 */
    const val LOG_LOW_HZ = 20f

    /** 找峰值时忽略这以下的频率（直流和次声）。 */
    const val MIN_PEAK_HZ = 20f

    /** 峰值电平取峰两侧各几个 bin：Hann 窗的主瓣是 ±2 个 bin。 */
    const val PEAK_HALF_WIDTH = 2

    /** 「实时」的指数平均时间常数：柱子不闪，又跟得上。 */
    const val LIVE_TAU_SECONDS = 0.1

    /** 「平均」的指数平均时间常数。 */
    const val AVERAGE_TAU_SECONDS = 1.0

    /** 频谱图每行多长时间、一共多少行（8 秒）。 */
    const val ROW_SECONDS = 0.2
    const val SPECTROGRAM_ROWS = 40

    /** 柱高 / 频谱图深浅的显示范围（每个频段的电平，dB）：安静的房间在底部附近，大声说话到一半多。 */
    const val DISPLAY_FLOOR_DB = 10f
    const val DISPLAY_CEIL_DB = 90f

    /** 一个 bin 多宽（Hz）。 */
    fun binHz(sampleRateHz: Int, size: Int = FFT_SIZE): Float = sampleRateHz.toFloat() / size

    /**
     * 频段边界，[count] + 1 个：对数轴从 [LOG_LOW_HZ] 到 [nyquistHz] 按比例均分，线性轴从 0 到 [nyquistHz] 均分。
     */
    fun bandEdges(axis: FrequencyAxis, nyquistHz: Float, count: Int = BANDS): FloatArray = when (axis) {
        FrequencyAxis.LOG -> SoundMath.logBandEdges(count, LOG_LOW_HZ, nyquistHz)
        FrequencyAxis.LINEAR -> FloatArray(count + 1) { nyquistHz * it / count }
    }

    /** 每帧（[frameSeconds]）的指数平均系数：新值占多少。 */
    fun smoothing(frameSeconds: Double, tauSeconds: Double): Double =
        if (tauSeconds <= 0.0) 1.0 else 1.0 - exp(-frameSeconds / tauSeconds)

    /**
     * 单边功率谱里 [minHz] 以上最强的 bin：频率用相邻三个 bin 抛物线插值，电平取两侧各 [PEAK_HALF_WIDTH] 个 bin 的和。
     * 全是 0 时为 null。
     */
    fun findPeak(binPower: DoubleArray, binHz: Float, minHz: Float = MIN_PEAK_HZ): PeakEstimate? {
        if (binHz <= 0f) return null
        val first = max(1, ceil(minHz / binHz).toInt())
        var best = -1
        var bestPower = 0.0
        for (k in first until binPower.size) {
            if (binPower[k] > bestPower) {
                bestPower = binPower[k]
                best = k
            }
        }
        if (best < 0) return null
        var sum = 0.0
        for (k in max(1, best - PEAK_HALF_WIDTH)..min(binPower.size - 1, best + PEAK_HALF_WIDTH)) sum += binPower[k]
        return PeakEstimate(SoundMath.interpolatedPeakHz(binPower, best, binHz), sum)
    }

    /** 均方 → 电平（dB）：dBFS 加上音源的换算偏移。 */
    fun levelDb(meanSquare: Double, offsetDb: Float): Float = SoundMath.meanSquareToDbfs(meanSquare) + offsetDb

    /** 电平 → 柱高 / 深浅 0..1。NaN（没有数据）当 0。 */
    fun fraction(db: Float): Float {
        if (db.isNaN()) return 0f
        return ((db - DISPLAY_FLOOR_DB) / (DISPLAY_CEIL_DB - DISPLAY_FLOOR_DB)).coerceIn(0f, 1f)
    }

    /** 频率在横轴上的位置 0..1。 */
    fun position(hz: Float, axis: FrequencyAxis, nyquistHz: Float): Float = when (axis) {
        FrequencyAxis.LOG -> if (hz <= LOG_LOW_HZ) 0f else (ln(hz / LOG_LOW_HZ) / ln(nyquistHz / LOG_LOW_HZ)).coerceIn(0f, 1f)
        FrequencyAxis.LINEAR -> (hz / nyquistHz).coerceIn(0f, 1f)
    }

    /** [hz] 落在哪个频段；不在任何频段里为 −1。 */
    fun bandOf(hz: Float, edges: FloatArray): Int {
        if (edges.size < 2 || hz < edges.first() || hz > edges.last()) return -1
        for (b in 0 until edges.size - 1) if (hz < edges[b + 1]) return b
        return edges.size - 2
    }

    /**
     * 横轴刻度的频率。对数轴：20、200、2 k、20 k（不超过 [nyquistHz]）；线性轴：0 到 [nyquistHz] 的五等分点。
     */
    fun axisMarks(axis: FrequencyAxis, nyquistHz: Float): List<Float> = when (axis) {
        FrequencyAxis.LOG -> listOf(20f, 200f, 2_000f, 20_000f).filter { it <= nyquistHz }
        FrequencyAxis.LINEAR -> List(5) { nyquistHz * it / 4 }
    }

    /** 刻度上的数字：1 kHz 以下按 Hz（「200」），以上按 kHz（「2」「5.5」「22.1」，整数不带小数）。 */
    fun axisNumber(hz: Float): String {
        if (hz < 1000f) return hz.roundToInt().toString()
        val k = (hz / 100f).roundToInt() / 10f
        return if (k == k.toInt().toFloat()) k.toInt().toString() else String.format(Locale.ROOT, "%.1f", k)
    }

    /** 频率读数：100 Hz 以下一位小数，1 kHz 以下取整，再往上换成 kHz（三位有效数字）。返回数字和是不是 kHz。 */
    fun formatFrequency(hz: Float): Pair<String, Boolean> = when {
        hz < 100f -> String.format(Locale.ROOT, "%.1f", hz) to false
        hz < 1000f -> hz.roundToInt().toString() to false
        hz < 10_000f -> String.format(Locale.ROOT, "%.2f", hz / 1000f) to true
        else -> String.format(Locale.ROOT, "%.1f", hz / 1000f) to true
    }

    /** 电平，一位小数，负号用「−」。 */
    fun formatLevel(db: Float): String = String.format(Locale.ROOT, "%.1f", db).replace('-', '−')

    /** 分辨率（Hz），一位小数。 */
    fun formatResolution(binHz: Float): String = String.format(Locale.ROOT, "%.1f", binHz)
}
