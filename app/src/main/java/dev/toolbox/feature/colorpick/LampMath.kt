package dev.toolbox.feature.colorpick

import dev.toolbox.core.camera.Rgb
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 传感器上面那一小圈屏幕当灯时的颜色。传感器只看得到正上方很小的一块（实测半径不到 1 厘米），所以只换这一圈，
 * 屏幕其余地方一直是白的。一直不变的光（房间的、屏幕其余地方的）在黑和白相减时抵消。
 * 黑用来量这些不变的光和传感器自己的底数。
 */
internal enum class Lamp { WHITE, BLACK, RED, GREEN, BLUE }

/** 传感器的路数：偏绿、偏红、偏蓝和全光。 */
internal const val CHANNELS = 4

/**
 * 从厂商的原始光线数据里取出四路总量。一条读数开头是三组四个数：两块感光区各一组，第三组是前两组的和，取第三组。
 * 对不上的说明这台手机的格式不是这样，返回 null，不拿错的数去算颜色。
 */
internal fun rawChannels(values: FloatArray): FloatArray? {
    if (values.size < CHANNELS * 3) return null
    for (c in 0 until CHANNELS) {
        val total = values[CHANNELS * 2 + c]
        if (!total.isFinite() || abs(values[c] + values[CHANNELS + c] - total) > 2 + abs(total) * 0.02f) return null
    }
    return values.copyOfRange(CHANNELS * 2, CHANNELS * 3)
}

/** 一条读数：[atMillis] 是传感器时间（和 `elapsedRealtime` 同一个钟），[values] 是四路。 */
internal class LightSample(val atMillis: Long, val values: FloatArray)

/** 每一路的中位数。[samples] 不能是空的。 */
internal fun channelMedian(samples: List<FloatArray>): FloatArray = FloatArray(CHANNELS) { c ->
    val s = samples.map { it[c] }.sorted()
    val mid = s.size / 2
    if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2
}

internal fun minus(a: FloatArray, b: FloatArray) = FloatArray(CHANNELS) { a[it] - b[it] }

/** 一轮校准里各种灯光的读数，都已经减掉黑屏时的。 */
internal class LampRound(val white: FloatArray, val red: FloatArray, val green: FloatArray, val blue: FloatArray) {
    val primaries: List<FloatArray> get() = listOf(red, green, blue)
}

/**
 * 「空着」和「白纸」两轮校准，之后只靠一次白光就能算颜色。
 *
 * 传感器在屏幕底下，屏幕的光不用反射也会漏进去，所以都先减掉「空着」时的读数（[leak]）。剩下的反射光里，第 c 路的读数是
 * 红、绿、蓝三种光各自的贡献之和：`读数[c] = Σ 反射率[l] × 白纸在 l 光下的读数[c]`。四路读数解三个反射率，取最小二乘。
 */
internal class LampCalibration private constructor(
    val leak: LampRound,
    val paper: LampRound,
    private val rows: Array<DoubleArray>,
) {
    /** 红、绿、蓝的反射率（线性值，白纸为 1，没有截断）。[lit] 是白光减黑屏，已经换算到校准时的亮度。 */
    fun reflectance(lit: FloatArray): FloatArray {
        // 加权最小二乘：各路除以白纸的总读数，免得亮的那一路说了算
        val a = Array(3) { DoubleArray(4) }
        for (c in 0 until CHANNELS) {
            val w = 1 / rows[c].sum()
            val y = (lit[c] - leak.white[c]).toDouble()
            for (i in 0..2) {
                for (j in 0..2) a[i][j] += rows[c][i] * rows[c][j] * w * w
                a[i][3] += rows[c][i] * y * w * w
            }
        }
        return solve(a)
    }

    /**
     * 现在的屏幕是校准时的几倍亮。[lit] 是什么都没贴时的白光减黑屏。
     *
     * 应用不能指定实际亮度：系统按环境光换算，每次进页面都可能不同，也没有接口能问到。漏光只跟亮度有关，拿它来量。
     * 屏幕暗了，光的颜色也会变一点，所以四路各算各的倍数。差得多说明屏幕上盖着东西，返回 null；
     * [clear]：已经知道没有东西，放宽到暗屏也能用。
     */
    fun brightness(lit: FloatArray, clear: Boolean): FloatArray? {
        val ratios = FloatArray(CHANNELS) { lit[it] / leak.white[it] }
        val spread = if (clear) MAX_CLEAR_SPREAD else MAX_RATIO_SPREAD
        return if (ratios.min() <= 0 || ratios.max() > ratios.min() * spread) null else ratios
    }

    /** 屏幕太暗，反射回来的光淹没在误差里。[lit] 和 [brightness] 的一样。 */
    fun tooDim(lit: FloatArray): Boolean = lit.sum() < leak.white.sum() * TOO_DIM

    fun encode(): String = (listOf(leak.white) + leak.primaries + listOf(paper.white) + paper.primaries)
        .joinToString(";") { it.joinToString(",") }

    companion object {
        /** 漏光比深色东西的反射光强得多，亮度错一点颜色就错很多，所以卡得紧。 */
        private const val MAX_RATIO_SPREAD = 1.04f

        /** 知道没盖东西时的上限。实测屏幕暗到最亮的十分之一以下时，四路会差一成。 */
        private const val MAX_CLEAR_SPREAD = 1.25f

        /** 不到校准时的这么多倍亮就不测了。 */
        private const val TOO_DIM = 0.08f

        /** 白纸每一路至少要比空着亮漏光的这么多倍，否则当作没贴住（实测贴住时是一倍多）。 */
        private const val MIN_PAPER_GAIN = 0.4f

        /** 红、绿、蓝加起来和白光最多差多少。实测差不到一成；差得多说明量到一半白纸才贴上。 */
        private const val MAX_SUM_ERROR = 0.2

        /** 白纸没贴住、看不出反光，或者中途动过时返回 null。 */
        fun of(leak: LampRound, paper: LampRound): LampCalibration? {
            if (leak.white.any { it <= 0 }) return null
            val white = minus(paper.white, leak.white)
            if (white.indices.any { white[it] < leak.white[it] * MIN_PAPER_GAIN }) return null
            val rows = Array(CHANNELS) { c ->
                // 白纸各种光都反射，不会比空着暗；小于 0 的是误差
                val row = List(3) { max(0f, paper.primaries[it][c] - leak.primaries[it][c]).toDouble() }
                val sum = row.sum()
                if (sum <= 0 || abs(sum / white[c] - 1) > MAX_SUM_ERROR) return null
                // 白光和三种光加起来差一点，按白光缩放，白纸正好算成 1、1、1
                DoubleArray(3) { row[it] * white[c] / sum }
            }
            return LampCalibration(leak, paper, rows)
        }

        /** [encode] 的反向；格式不对返回 null。 */
        fun decode(text: String?): LampCalibration? {
            val v = text?.split(';')?.map { part -> part.split(',').mapNotNull { it.toFloatOrNull() } } ?: return null
            if (v.size != 8 || v.any { row -> row.size != CHANNELS || row.any { !it.isFinite() } }) return null
            val r = v.map { it.toFloatArray() }
            return of(LampRound(r[0], r[1], r[2], r[3]), LampRound(r[4], r[5], r[6], r[7]))
        }

        /** 带主元的高斯消元，三元一次方程组。 */
        private fun solve(a: Array<DoubleArray>): FloatArray {
            for (i in 0..2) {
                val p = (i..2).maxBy { abs(a[it][i]) }
                a[i] = a[p].also { a[p] = a[i] }
                for (r in 0..2) {
                    if (r == i) continue
                    val k = a[r][i] / a[i][i]
                    for (j in i..3) a[r][j] -= k * a[i][j]
                }
            }
            return FloatArray(3) { (a[it][3] / a[it][it]).toFloat() }
        }
    }
}

/**
 * 空着时的读数变了，是屏幕变亮变暗，还是房间的光变了。把 [level] 拆成 `a × [lamp] + b × [room]`，返回屏幕的倍数 a。
 * 两种光的颜色太接近、分不开，或者这两种光都解释不了（盖着东西，换了一种灯）时返回 null。
 */
internal fun lampChange(level: FloatArray, lamp: FloatArray, room: FloatArray): Float? {
    var ll = 0.0
    var lr = 0.0
    var rr = 0.0
    var yl = 0.0
    var yr = 0.0
    val w = DoubleArray(CHANNELS) { 1.0 / max(1f, lamp[it] + room[it]) }
    for (c in 0 until CHANNELS) {
        val l = lamp[c] * w[c]
        val r = room[c] * w[c]
        val y = level[c] * w[c]
        ll += l * l
        lr += l * r
        rr += r * r
        yl += y * l
        yr += y * r
    }
    val det = ll * rr - lr * lr
    if (det < ll * rr * MIN_SPLIT) return null
    val a = (yl * rr - yr * lr) / det
    val b = (yr * ll - yl * lr) / det
    val fits = b >= 0 && (0 until CHANNELS).all { abs(level[it] - a * lamp[it] - b * room[it]) * w[it] < MAX_MISFIT }
    return if (fits) a.toFloat() else null
}

/** 两种光的四路比例至少差这么多（夹角正弦的平方）才分得开。 */
private const val MIN_SPLIT = 0.005

/** 拆完以后每一路最多还差多少。 */
private const val MAX_MISFIT = 0.01

/** 线性反射率换成 8 位 sRGB。比白纸还亮的（荧光色）三个分量一起压到 1 以内，保住色调。 */
internal fun reflectanceToRgb(linear: FloatArray): Rgb {
    val k = 1 / max(1f, linear.max())
    fun byte(v: Float): Int {
        val c = (v * k).coerceIn(0f, 1f)
        return ((if (c <= 0.0031308f) 12.92f * c else 1.055f * c.pow(1 / 2.4f) - 0.055f) * 255).roundToInt()
    }
    return Rgb(byte(linear[0]), byte(linear[1]), byte(linear[2]))
}
