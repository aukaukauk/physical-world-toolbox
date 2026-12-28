package dev.toolbox.feature.colortemp

import dev.toolbox.core.camera.ColorCalibration
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sqrt

/** 相关色温和偏离黑体轨迹的距离。 */
data class Cct(val kelvin: Double, val duv: Double)

/**
 * 色温计的纯计算。
 *
 * **黑体轨迹**：Krystek (1985) 的有理函数近似，给出 1000–15000 K 黑体在 CIE 1960 (u, v) 上的位置
 * （和精确的普朗克积分相差小于 1e-4）。
 *
 * **相关色温 / Duv**：在 (u, v) 平面上找轨迹上离这一点最近的温度（按倒数色温 mired 粗搜再黄金分割细化），
 * 距离就是 |Duv|；点在轨迹上方（偏绿）为正，下方（偏品红）为负（Ohno 2014 的约定）。
 *
 * **从相机估计光源色度**，两种办法：
 * 1. [neutralToXy]（首选）：相机自动白平衡估计出的「光源在传感器原生色彩空间里的颜色」（`SENSOR_NEUTRAL_COLOR_POINT`，
 *    或白平衡增益的倒数），用相机出厂标定的 DNG 色彩矩阵（`SENSOR_COLOR_TRANSFORM1/2`、`SENSOR_CALIBRATION_TRANSFORM1/2`）
 *    换回 CIE XYZ。两个标定光源之间按倒数色温插值矩阵，插值要用的色温又取决于结果，所以迭代到收敛——
 *    和 Adobe DNG SDK 的 NeutralToXY 是同一个做法。
 * 2. [daylightPresetXy]（备用，没有标定矩阵的相机）：白平衡固定在「日光」预设，取画面中心的平均颜色，
 *    sRGB 解码成线性 → XYZ（D65 白点）→ Bradford 适应到 D55（假设日光预设把 D55 当作白）。
 */
internal object ColorTempMath {

    const val MIN_K = 1000.0
    const val MAX_K = 15000.0

    /** 量程（原稿）：约 2000–10000 K。 */
    const val RANGE_LOW_K = 2000.0
    const val RANGE_HIGH_K = 10000.0

    /**
     * 超出量程的回差（见 [outOfRange]）：超出以后要回到量程以内 10 mired 才不算超出，
     * 也就是约 2041 K 以上、9091 K 以下。10 mired 在这两端沿黑体轨迹约 0.003（u, v），和 Duv 的回差差不多。
     */
    const val RANGE_EXIT_MIRED = 10.0
    const val RANGE_LOW_EXIT_K = 1e6 / (1e6 / RANGE_LOW_K - RANGE_EXIT_MIRED)
    const val RANGE_HIGH_EXIT_K = 1e6 / (1e6 / RANGE_HIGH_K + RANGE_EXIT_MIRED)

    /**
     * |Duv| 超过 [OFF_LOCUS_DUV]，光色明显偏绿或偏品红，不像白光，色温的意义不大；
     * 带回差（见 [offLocus]），回到 [OFF_LOCUS_EXIT_DUV] 以下才不算。
     */
    const val OFF_LOCUS_DUV = 0.02
    const val OFF_LOCUS_EXIT_DUV = 0.017

    /**
     * 画面太暗 / 太亮的阈值（画面中心的平均亮度 Y，0..255），带回差（见 [exposureHint]）：
     * Y 低于 [DARK_ENTER_Y] 算太暗，回到 [DARK_EXIT_Y] 以上才不算；太亮同理。
     */
    const val DARK_ENTER_Y = 20.0
    const val DARK_EXIT_Y = 26.0
    const val BRIGHT_ENTER_Y = 240.0
    const val BRIGHT_EXIT_Y = 234.0

    // ── 色度坐标 ──

    fun xyToUv(x: Double, y: Double): DoubleArray {
        val d = -2 * x + 12 * y + 3
        return doubleArrayOf(4 * x / d, 6 * y / d)
    }

    fun uvToXy(u: Double, v: Double): DoubleArray {
        val d = 2 * u - 8 * v + 4
        return doubleArrayOf(3 * u / d, 2 * v / d)
    }

    /** XYZ → xy；全零或负的总和返回 null。 */
    fun xyzToXy(xyz: DoubleArray): DoubleArray? {
        val sum = xyz[0] + xyz[1] + xyz[2]
        if (!sum.isFinite() || sum <= 1e-12) return null
        return doubleArrayOf(xyz[0] / sum, xyz[1] / sum)
    }

    fun xyToXyz(x: Double, y: Double): DoubleArray = doubleArrayOf(x / y, 1.0, (1 - x - y) / y)

    /** 黑体轨迹上温度 [kelvin] 的 (u, v)，Krystek (1985)。 */
    fun planckUv(kelvin: Double): DoubleArray = doubleArrayOf(planckU(kelvin), planckV(kelvin))

    private fun planckU(t: Double): Double {
        val t2 = t * t
        return (0.860117757 + 1.54118254e-4 * t + 1.28641212e-7 * t2) / (1 + 8.42420235e-4 * t + 7.08145163e-7 * t2)
    }

    private fun planckV(t: Double): Double {
        val t2 = t * t
        return (0.317398726 + 4.22806245e-5 * t + 4.20481691e-8 * t2) / (1 - 2.89741816e-5 * t + 1.61456053e-7 * t2)
    }

    private fun distance2(u: Double, v: Double, mired: Double): Double {
        val t = 1e6 / mired
        val du = u - planckU(t)
        val dv = v - planckV(t)
        return du * du + dv * dv
    }

    /**
     * 粗搜的格点：每 [COARSE_MIRED] 一格的倒数色温，和轨迹在那里的 (u, v)。用相机估计时每一帧都要找好几遍最近的点，
     * 四百多个格点只算一次。第一次找的时候才建，在分析线程上。
     */
    private object CoarseGrid {
        val mired: DoubleArray = generateSequence(1e6 / MAX_K) { it + COARSE_MIRED }.takeWhile { it <= 1e6 / MIN_K }.toList().toDoubleArray()
        val u = DoubleArray(mired.size) { planckU(1e6 / mired[it]) }
        val v = DoubleArray(mired.size) { planckV(1e6 / mired[it]) }
    }

    /** 轨迹上离 (u, v) 最近的点（限定在 1000–15000 K）。 */
    fun nearestOnLocus(u: Double, v: Double): Cct {
        val lo = 1e6 / MAX_K
        val hi = 1e6 / MIN_K
        // 粗搜：每 2 mired 一格
        val grid = CoarseGrid
        var best = lo
        var bestD = Double.MAX_VALUE
        for (i in grid.mired.indices) {
            val du = u - grid.u[i]
            val dv = v - grid.v[i]
            val d = du * du + dv * dv
            if (d < bestD) {
                bestD = d
                best = grid.mired[i]
            }
        }
        // 细化：黄金分割
        var a = (best - COARSE_MIRED).coerceAtLeast(lo)
        var b = (best + COARSE_MIRED).coerceAtMost(hi)
        val r = (sqrt(5.0) - 1) / 2
        var c = b - r * (b - a)
        var d = a + r * (b - a)
        var fc = distance2(u, v, c)
        var fd = distance2(u, v, d)
        while (b - a > 1e-6) {
            if (fc < fd) {
                b = d
                d = c
                fd = fc
                c = b - r * (b - a)
                fc = distance2(u, v, c)
            } else {
                a = c
                c = d
                fc = fd
                d = a + r * (b - a)
                fd = distance2(u, v, d)
            }
        }
        val mired = (a + b) / 2
        val kelvin = 1e6 / mired
        val dv = v - planckV(kelvin)
        val dist = hypot(u - planckU(kelvin), dv)
        val s = sign(dv).takeIf { it != 0.0 } ?: 1.0
        return Cct(kelvin, s * dist)
    }

    fun cct(x: Double, y: Double): Cct {
        val uv = xyToUv(x, y)
        return nearestOnLocus(uv[0], uv[1])
    }

    // ── DNG 标定 ──

    /** EXIF / DNG 光源编号对应的色温（K），和 DNG SDK 的取值一致；不认识的返回 null。 */
    fun illuminantKelvin(code: Int): Double? = when (code) {
        17, 3 -> 2850.0
        24 -> 3200.0
        23 -> 5000.0
        20, 1, 9, 4, 18 -> 5500.0
        21, 19, 10 -> 6500.0
        22, 11 -> 7500.0
        12 -> 6400.0
        13 -> 5050.0
        14, 2 -> 4150.0
        15 -> 3525.0
        16 -> 2925.0
        else -> null
    }

    /**
     * 按倒数色温在两个标定矩阵之间插值（DNG 规范的做法）：色温不超过低的那个时用它，
     * 不低于高的那个时用另一个，中间按 1/T 线性插值。
     */
    fun interpolate(m1: DoubleArray, t1: Double, m2: DoubleArray, t2: Double, kelvin: Double): DoubleArray {
        if (t1 == t2) return m1
        if (t1 > t2) return interpolate(m2, t2, m1, t1, kelvin)
        if (kelvin <= t1) return m1
        if (kelvin >= t2) return m2
        val g = (1 / kelvin - 1 / t2) / (1 / t1 - 1 / t2)
        return DoubleArray(9) { g * m1[it] + (1 - g) * m2[it] }
    }

    /** 在色温 [kelvin] 下 XYZ → 本机传感器原生 RGB 的矩阵：CameraCalibration × ColorMatrix。 */
    fun xyzToCamera(cal: ColorCalibration, kelvin: Double): DoubleArray {
        val cm1 = cal.colorMatrix1.toDoubleArray()
        val cc1 = cal.calibration1?.toDoubleArray() ?: IDENTITY
        val t1 = illuminantKelvin(cal.illuminant1)
        val cm2 = cal.colorMatrix2?.toDoubleArray()
        val t2 = cal.illuminant2?.let(::illuminantKelvin)
        if (cm2 == null || t1 == null || t2 == null) return mul(cc1, cm1)
        val cc2 = cal.calibration2?.toDoubleArray() ?: IDENTITY
        return mul(interpolate(cc1, t1, cc2, t2, kelvin), interpolate(cm1, t1, cm2, t2, kelvin))
    }

    /**
     * 自动白平衡估计的光源颜色（传感器原生 RGB）→ 光源色度 xy。迭代：按当前色温插值矩阵 → 求逆得 XYZ →
     * 新的 xy → 新的色温……从 D50 开始，一般三四轮收敛；30 轮还没收敛就取最后两次的平均。
     *
     * @return 矩阵不可逆、结果不是正的颜色时为 null。
     */
    fun neutralToXy(neutral: DoubleArray, cal: ColorCalibration): DoubleArray? {
        if (neutral.size < 3 || neutral.any { !it.isFinite() || it <= 0 }) return null
        var xy = doubleArrayOf(D50_X, D50_Y)
        for (pass in 0 until MAX_PASSES) {
            val kelvin = cct(xy[0], xy[1]).kelvin
            val inv = invert(xyzToCamera(cal, kelvin)) ?: return null
            val xyz = apply(inv, neutral)
            if (xyz.any { it < 0 }) return null
            val next = xyzToXy(xyz) ?: return null
            if (abs(next[0] - xy[0]) + abs(next[1] - xy[1]) < 1e-7) return next
            xy = if (pass == MAX_PASSES - 1) doubleArrayOf((xy[0] + next[0]) / 2, (xy[1] + next[1]) / 2) else next
        }
        return xy
    }

    /** 白平衡增益（R、G 偶、G 奇、B）→ 光源在传感器原生 RGB 里的颜色：增益的倒数。 */
    fun neutralFromGains(gains: List<Float>): DoubleArray? {
        if (gains.size < 4) return null
        val g = (gains[1] + gains[2]) / 2.0
        if (gains[0] <= 0f || g <= 0 || gains[3] <= 0f) return null
        return doubleArrayOf(1.0 / gains[0], 1.0 / g, 1.0 / gains[3])
    }

    // ── 日光预设（备用） ──

    /** 8 位编码值 → 线性（按 sRGB 曲线；相机真实的色调曲线不完全是它，属于近似）。 */
    fun decode(c: Double): Double {
        val x = (c / 255.0).coerceIn(0.0, 1.0)
        return if (x <= 0.04045) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4)
    }

    /** 平均 YUV（JFIF 全范围）→ 线性 sRGB，不经过 8 位取整。 */
    fun yuvToLinear(y: Double, u: Double, v: Double): DoubleArray {
        val cb = u - 128.0
        val cr = v - 128.0
        return doubleArrayOf(
            decode(y + 1.402 * cr),
            decode(y - 0.344136 * cb - 0.714136 * cr),
            decode(y + 1.772 * cb),
        )
    }

    /** 日光预设下拍到的白色表面（线性 sRGB）→ 光源色度 xy。 */
    fun daylightPresetXy(linear: DoubleArray): DoubleArray? {
        val xyz = apply(SRGB_TO_XYZ, linear)
        return xyzToXy(apply(D65_TO_D55, xyz))
    }

    // ── 曝光提示 ──

    /**
     * 这一帧的曝光提示。[previous] 是上一帧的结果：Y 落在进入和退出两个阈值之间时保持原样，
     * 画面亮度在阈值附近来回（噪声、自动曝光的小幅调整）时提示不会一帧出现、一帧消失。
     */
    fun exposureHint(previous: ColorTempHint?, meanY: Double): ColorTempHint? = when {
        meanY < DARK_ENTER_Y -> ColorTempHint.DARK
        meanY > BRIGHT_ENTER_Y -> ColorTempHint.BRIGHT
        previous == ColorTempHint.DARK && meanY < DARK_EXIT_Y -> ColorTempHint.DARK
        previous == ColorTempHint.BRIGHT && meanY > BRIGHT_EXIT_Y -> ColorTempHint.BRIGHT
        else -> null
    }

    // ── 只作参考的两种情况 ──
    // 发布的是约 1 秒的中位数，在阈值附近照样会来回；[previous] 是上一次发布时的判断，落在进入和退出两个阈值之间时保持原样

    /** 超出量程：低于 [RANGE_LOW_K] 或高于 [RANGE_HIGH_K] 算超出，回到 [RANGE_LOW_EXIT_K]–[RANGE_HIGH_EXIT_K] 以内才不算。 */
    fun outOfRange(previous: Boolean, kelvin: Double): Boolean =
        if (previous) kelvin < RANGE_LOW_EXIT_K || kelvin > RANGE_HIGH_EXIT_K else kelvin < RANGE_LOW_K || kelvin > RANGE_HIGH_K

    /** 偏离黑体轨迹：|Duv| 超过 [OFF_LOCUS_DUV] 算偏离，回到 [OFF_LOCUS_EXIT_DUV] 以下才不算。读不出（NaN）不算。 */
    fun offLocus(previous: Boolean, duv: Double): Boolean = abs(duv) > if (previous) OFF_LOCUS_EXIT_DUV else OFF_LOCUS_DUV

    // ── 显示 ──

    /** 「5240」：取整到 10 K（参考级，个位没有意义）。 */
    fun formatKelvin(kelvin: Double): String = ((kelvin / 10).roundToInt() * 10).toString()

    /** 参照说法：暖白灯 / 中性白灯 / 白天日光 / 阴天。 */
    fun referenceIndex(kelvin: Double): Int = when {
        kelvin < 3000 -> 0
        kelvin < 4500 -> 1
        kelvin < 6000 -> 2
        else -> 3
    }

    /** 四档参照各自的典型色温（暖白灯、中性白灯、白天日光、阴天），和 [referenceIndex] 的分档一一对应。 */
    val REFERENCE_KELVIN = listOf(2700.0, 4000.0, 5500.0, 6500.0)

    /**
     * 黑体在色温 [kelvin] 下的颜色，做参照色块用：xy → XYZ → 线性 sRGB，按最大的通道拉满亮度，
     * 再编码成 sRGB（不透明 ARGB）。只表示光的颜色，不表示亮度；6500 K 附近接近白色。
     */
    fun kelvinArgb(kelvin: Double): Int {
        val uv = planckUv(kelvin)
        val xy = uvToXy(uv[0], uv[1])
        val xyz = xyToXyz(xy[0], xy[1])
        val linear = doubleArrayOf(
            3.2406 * xyz[0] - 1.5372 * xyz[1] - 0.4986 * xyz[2],
            -0.9689 * xyz[0] + 1.8758 * xyz[1] + 0.0415 * xyz[2],
            0.0557 * xyz[0] - 0.2040 * xyz[1] + 1.0570 * xyz[2],
        )
        val max = linear.max()
        val channels = linear.map { c ->
            val l = (c / max).coerceIn(0.0, 1.0)
            val e = if (l <= 0.0031308) 12.92 * l else 1.055 * l.pow(1 / 2.4) - 0.055
            (e * 255).roundToInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (channels[0] shl 16) or (channels[1] shl 8) or channels[2]
    }

    /** 刻度条上的位置：2000 K 在左端，10000 K 在右端。 */
    fun scalePosition(kelvin: Double): Float =
        ((kelvin - RANGE_LOW_K) / (RANGE_HIGH_K - RANGE_LOW_K)).toFloat().coerceIn(0f, 1f)

    // ── 3 × 3 矩阵（按行展开） ──

    val IDENTITY = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

    fun mul(a: DoubleArray, b: DoubleArray): DoubleArray = DoubleArray(9) { i ->
        val r = i / 3
        val c = i % 3
        a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
    }

    fun apply(m: DoubleArray, v: DoubleArray): DoubleArray = DoubleArray(3) { r ->
        m[r * 3] * v[0] + m[r * 3 + 1] * v[1] + m[r * 3 + 2] * v[2]
    }

    fun invert(m: DoubleArray): DoubleArray? {
        val (a, b, c) = Triple(m[0], m[1], m[2])
        val (d, e, f) = Triple(m[3], m[4], m[5])
        val (g, h, i) = Triple(m[6], m[7], m[8])
        val co0 = e * i - f * h
        val co1 = -(d * i - f * g)
        val co2 = d * h - e * g
        val det = a * co0 + b * co1 + c * co2
        if (!det.isFinite() || abs(det) < 1e-12) return null
        return doubleArrayOf(
            co0 / det, -(b * i - c * h) / det, (b * f - c * e) / det,
            co1 / det, (a * i - c * g) / det, -(a * f - c * d) / det,
            co2 / det, -(a * h - b * g) / det, (a * e - b * d) / det,
        )
    }

    private const val COARSE_MIRED = 2.0
    private const val MAX_PASSES = 30
    private const val D50_X = 0.3457
    private const val D50_Y = 0.3585

    /** 线性 sRGB → XYZ（D65 白点，IEC 61966-2-1）。 */
    private val SRGB_TO_XYZ = doubleArrayOf(
        0.4124, 0.3576, 0.1805,
        0.2126, 0.7152, 0.0722,
        0.0193, 0.1192, 0.9505,
    )

    /** Bradford 色适应：D65 → D55。 */
    private val D65_TO_D55: DoubleArray = run {
        val bradford = doubleArrayOf(
            0.8951, 0.2664, -0.1614,
            -0.7502, 1.7135, 0.0367,
            0.0389, -0.0685, 1.0296,
        )
        val src = apply(bradford, xyToXyz(0.31271, 0.32902))
        val dst = apply(bradford, xyToXyz(0.33242, 0.34743))
        val scale = doubleArrayOf(dst[0] / src[0], 0.0, 0.0, 0.0, dst[1] / src[1], 0.0, 0.0, 0.0, dst[2] / src[2])
        mul(invert(bradford)!!, mul(scale, bradford))
    }
}
