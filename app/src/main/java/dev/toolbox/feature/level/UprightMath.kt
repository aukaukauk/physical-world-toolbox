package dev.toolbox.feature.level

import dev.toolbox.core.measure.DialPoint
import dev.toolbox.core.measure.NO_READING_TEXT
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.tanh

/** 手机现在怎么放：平放看两个方向的倾角，立起来看下面那条边平不平，屏幕朝下时不测。 */
enum class LevelMode { FLAT, UPRIGHT, FACE_DOWN }

/**
 * 手机立着时的读数，单位度。
 *
 * @property roll 立在下面的那条边相对水平面的坡度，看屏幕时右边高为正，约 ±45°（到了就换相邻的那条边）。
 * @property lean 屏幕相对竖直面的倾斜：屏幕往上仰为正，正好竖直为 0。
 * @property edge 哪条边在上面：0 顶边，1 右边，2 底边，3 左边（从顶边起顺时针数）。
 */
data class UprightTilt(val roll: Float, val lean: Float, val edge: Int)

/** 立着时的计算，和平放的 [LevelMath] 分开。纯函数。 */
internal object UprightMath {

    /** 总倾角（0 平放、90 立起、180 朝下）到这里换一种量法。 */
    private const val FLAT_LIMIT = LevelMath.RANGE_DEGREES
    private const val FACE_DOWN_LIMIT = 135f

    /** 总倾角过了这里算扣平在桌上。 */
    private const val LYING_FACE_DOWN = 170f

    /** 换过去以后要往回多走这么多度才换回来，手拿着停在分界上时不来回切。 */
    private const val MODE_GAP = 3f

    /** 换边要多转这么多度，斜着 45° 时不来回换。 */
    private const val EDGE_GAP = 5f

    /** 立着时圆点走的圆的半径（350 边长的仪表区里）。 */
    const val RAIL_RADIUS = 125f

    /** 0° 附近每歪 1°，圆点沿圆走几度。0.5° 以内圆点整个在圈里。 */
    private const val GAIN = 9f

    /** 现在该用哪种量法。[previous] 是上一次的；[total] 不是有效数时不变。 */
    fun mode(total: Float, previous: LevelMode): LevelMode {
        if (!total.isFinite()) return previous
        val flat = if (previous == LevelMode.FLAT) FLAT_LIMIT else FLAT_LIMIT - MODE_GAP
        val down = if (previous == LevelMode.FACE_DOWN) FACE_DOWN_LIMIT - MODE_GAP else FACE_DOWN_LIMIT
        return when {
            total <= flat -> LevelMode.FLAT
            total > down -> LevelMode.FACE_DOWN
            else -> LevelMode.UPRIGHT
        }
    }

    /** 「上」在屏幕里指向哪：从顶边起顺时针，−180..180。手机平放时没有意义。 */
    fun angle(g: FloatArray): Float = Math.toDegrees(atan2(g[0].toDouble(), g[1].toDouble())).toFloat()

    /** 屏幕往上仰了多少度，见 [UprightTilt.lean]。向量长度几乎为 0 时是 NaN。 */
    fun lean(g: FloatArray): Float {
        val x = g[0].toDouble()
        val y = g[1].toDouble()
        val z = g[2].toDouble()
        val n = sqrt(x * x + y * y + z * z)
        return if (n > 1e-6) Math.toDegrees(asin((z / n).coerceIn(-1.0, 1.0))).toFloat() else Float.NaN
    }

    /** 「上」离哪条边最近，见 [UprightTilt.edge]。[previous] 那条边在 45° 外再多转 [EDGE_GAP] 才换。 */
    fun edge(angle: Float, previous: Int?): Int = when {
        !angle.isFinite() -> previous ?: 0
        previous != null && abs(wrap(angle - previous * 90f)) <= 45f + EDGE_GAP -> previous
        else -> Math.floorMod((angle / 90f).roundToInt(), 4)
    }

    /**
     * 现在看不看得见环在哪条边上：立着时，还有屏幕朝下但没扣平时（躺着举起手机，环还画着，换了边要跟着转）。
     * 扣平以后哪条边朝上全是噪声。[total] 是总倾角。
     */
    fun showsEdge(mode: LevelMode, total: Float): Boolean =
        mode == LevelMode.UPRIGHT || (mode == LevelMode.FACE_DOWN && total < LYING_FACE_DOWN)

    /** 角度折到 −180..180。 */
    fun wrap(degrees: Float): Float {
        val r = degrees % 360f
        return if (r > 180f) r - 360f else if (r < -180f) r + 360f else r
    }

    /**
     * 圆点相对仪表中心的位置（350 边长的仪表区，y 向下为正）。圆点跑向高的一边：正好立着时停在最上面那条边的圈里，
     * 歪一点就沿圆走开一大截，歪得多了渐渐慢下来，到 45° 正好在两条边中间。所以换边的时候圆点是连着走的，不跳。
     */
    fun railOffset(angle: Float): DialPoint {
        if (!angle.isFinite()) return DialPoint(0f, 0f)
        val near = (angle / 90f).roundToInt() * 90f
        val off = angle - near
        val at = Math.toRadians((near + 45f * tanh(off * GAIN / 45f)).toDouble())
        return DialPoint((RAIL_RADIUS * sin(at)).toFloat(), (-RAIL_RADIUS * cos(at)).toFloat())
    }

    /** 坡度换成每米高差：「40 mm」。按显示出来的度数（一位小数）算，写着 0.0° 时就是 0。 */
    fun formatRise(roll: Float): String {
        if (!roll.isFinite()) return NO_READING_TEXT
        val shown = abs((roll * 10f).roundToInt()) / 10.0
        return "${(tan(Math.toRadians(shown)) * 1000).roundToInt()}\u00A0mm"
    }
}
