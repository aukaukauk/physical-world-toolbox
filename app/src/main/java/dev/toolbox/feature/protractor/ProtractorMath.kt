package dev.toolbox.feature.protractor

import dev.toolbox.core.measure.NO_READING_TEXT
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 量角器的两条边。 */
enum class Arm { FIRST, SECOND }

/**
 * 量角器的纯计算。角度一律按数学方向：0° 指向右，逆时针为正（屏幕上 y 向下，所以要把 dy 取反）。
 *
 * - 半圆（0–180°）：两条边都在基线上方，读数是两条边之间的夹角 |b − a|。
 * - 整圆（0–360°）：读数是从第一条边逆时针转到第二条边的角度。
 */
object ProtractorMath {

    /** 手指离顶点比这近（像素）时方向不稳，不跟。 */
    const val MIN_RADIUS_PX = 1f

    /**
     * 读数离最近的整 90°（0°、90°、180°、270°、360°）差多少（带符号）；到位触感用。非有限时为 null。
     * |偏差| < [RIGHT_ANGLE_ENTER_DEGREES] 时读数显示整数（「90.0°」）。
     */
    fun rightAngleOffset(degrees: Float): Float? {
        if (!degrees.isFinite()) return null
        return degrees - (degrees / 90f).roundToInt() * 90f
    }

    /** 到整 90° 的触感：显示到 0.1°，偏差 < 0.05° 时显示整数；拖开 1° 以上才重新上膛；一帧跳过（10° 以内换了正负号）也算。 */
    const val RIGHT_ANGLE_ENTER_DEGREES = 0.05f
    const val RIGHT_ANGLE_EXIT_DEGREES = 1f
    const val RIGHT_ANGLE_CROSS_WINDOW_DEGREES = 10f

    /**
     * 手指相对顶点的位移（屏幕坐标，y 向下）→ 方向角，[0, 360)。离顶点太近或非有限时为 null。
     */
    fun angleOf(dx: Float, dy: Float): Float? {
        if (!dx.isFinite() || !dy.isFinite() || hypot(dx, dy) < MIN_RADIUS_PX) return null
        return normalize(Math.toDegrees(atan2(-dy.toDouble(), dx.toDouble())).toFloat())
    }

    /** 归一化到 [0, 360)。 */
    fun normalize(degrees: Float): Float {
        if (!degrees.isFinite()) return degrees
        val r = degrees % FULL
        val n = if (r < 0f) r + FULL else r
        return if (n >= FULL) 0f else n
    }

    /**
     * 半圆模式下边的方向：在基线上方（0–180°）原样；手指跑到基线下方时贴到近的那一头
     * （右下方 → 0°，左下方 → 180°）。
     */
    fun constrainHalf(degrees: Float): Float {
        val d = normalize(degrees)
        return when {
            d <= HALF -> d
            d < THREE_QUARTERS -> HALF
            else -> 0f
        }
    }

    /** 读数。半圆：两边夹角（0–180°）；整圆：从第一条边逆时针转到第二条边（0–360°，不到 360）。 */
    fun angleBetween(first: Float, second: Float, fullCircle: Boolean): Float =
        if (fullCircle) normalize(second - first) else abs(constrainHalf(second) - constrainHalf(first))

    /** 两个方向之间沿最短路径的角度差（0–180°）。 */
    fun separation(a: Float, b: Float): Float {
        val d = abs(normalize(a) - normalize(b))
        return if (d > HALF) FULL - d else d
    }

    /** 按下时拿哪条边：离手指方向近的那条；一样近时拿第二条（默认读数跟着它变）。 */
    fun nearestArm(touch: Float, first: Float, second: Float): Arm =
        if (separation(touch, first) < separation(touch, second)) Arm.FIRST else Arm.SECOND

    /** 某条边转到 [degrees]：半圆模式下夹在基线上方。 */
    fun place(degrees: Float, fullCircle: Boolean): Float = if (fullCircle) normalize(degrees) else constrainHalf(degrees)

    /** 从 [from] 转到 [to] 沿最短路径转了多少度，逆时针为正，(−180, 180]。 */
    fun signedDelta(from: Float, to: Float): Float {
        val d = normalize(to - from)
        return if (d > HALF) d - FULL else d
    }

    /**
     * 拖动：边从 [start] 起累计转了 [total] 度（逆时针为正）。整圆模式绕圈；
     * 半圆模式夹在 0–180°，拖过头就停在端点，不会从另一头冒出来。
     */
    fun rotate(start: Float, total: Float, fullCircle: Boolean): Float =
        if (fullCircle) normalize(start + total) else (constrainHalf(start) + total).coerceIn(0f, HALF)

    /** 画扇形用：从哪个方向开始、逆时针扫多少度。半圆从小的那条边扫到大的那条边。 */
    fun sweep(first: Float, second: Float, fullCircle: Boolean): Pair<Float, Float> =
        if (fullCircle) {
            normalize(first) to normalize(second - first)
        } else {
            val a = constrainHalf(first)
            val b = constrainHalf(second)
            minOf(a, b) to abs(b - a)
        }

    /** 读数一位小数（「37.5」）。整圆不会出现「360.0」：四舍五入到 360 时写「0.0」。非有限写「—」。 */
    fun format(degrees: Float): String {
        if (!degrees.isFinite()) return NO_READING_TEXT
        val tenths = (degrees * 10f).roundToInt().mod(TENTHS_FULL)
        return String.format(Locale.ROOT, "%.1f", tenths / 10f)
    }

    /** 半圆模式下的读数可以到 180.0，不按整圆取模。 */
    fun formatHalf(degrees: Float): String {
        if (!degrees.isFinite()) return NO_READING_TEXT
        return String.format(Locale.ROOT, "%.1f", (degrees * 10f).roundToInt().coerceIn(0, TENTHS_HALF) / 10f)
    }

    private const val FULL = 360f
    private const val HALF = 180f
    private const val THREE_QUARTERS = 270f
    private const val TENTHS_FULL = 3600
    private const val TENTHS_HALF = 1800
}
