package dev.toolbox.feature.hid

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * 光标位移的换算：空中鼠标（陀螺仪 → 计数）和触控板（手指位移 → 计数），以及把小数累加成整数计数。
 * 纯函数，单元测试覆盖。系数都没在真机上调过，写成常量好改。
 */

/** 一步光标位移（鼠标计数，向右、向下为正）。 */
data class PointerDelta(val dx: Float, val dy: Float) {
    companion object {
        val ZERO = PointerDelta(0f, 0f)
    }
}

/** 灵敏度三档：空中鼠标每弧度多少计数、触控板每 dp 多少计数。 */
enum class PointerSpeed(val airCountsPerRadian: Float, val touchCountsPerDp: Float) {
    SLOW(1200f, 1.0f),
    MEDIUM(2000f, 1.6f),
    FAST(3200f, 2.6f),
}

/** 角速度低于它（rad/s）算静止：陀螺零偏和手抖。 */
const val AIR_STILL_RAD_PER_S = 0.03f

/** 相邻两条陀螺仪读数隔得比它久（秒）算断档，这一步不出位移。 */
const val AIR_MAX_STEP_S = 0.05f

/**
 * 空中鼠标的一步：手机像遥控器一样拿着，绕竖直轴转动让光标左右走，抬起、压低顶端让光标上下走。
 *
 * 竖直方向取重力读数的单位向量 û（指向天）。左右用角速度在 û 上的分量，这样平握、竖握都成立；
 * 上下用绕手机 x 轴（屏幕横向）的角速度。符号按「向左转光标向左、抬起顶端光标向上」定：
 * `dx = −G·(ω·û)·dt`，`dy = −G·ωx·dt`。
 *
 * @param gravity 重力读数（m/s²，任意长度）；没有重力传感器或读数为零时按平放（0, 0, 1）算。
 * @param dtSeconds 和上一条陀螺仪读数的时间差；不大于 0 或超过 [AIR_MAX_STEP_S] 时不出位移。
 * @param countsPerRadian 灵敏度。
 */
fun airMouseStep(
    wx: Float,
    wy: Float,
    wz: Float,
    gravity: FloatArray?,
    dtSeconds: Float,
    countsPerRadian: Float,
): PointerDelta {
    if (!(dtSeconds > 0f) || dtSeconds > AIR_MAX_STEP_S) return PointerDelta.ZERO
    if (sqrt(wx * wx + wy * wy + wz * wz) < AIR_STILL_RAD_PER_S) return PointerDelta.ZERO
    var ux = 0f
    var uy = 0f
    var uz = 1f
    if (gravity != null && gravity.size >= 3) {
        val n = sqrt(gravity[0] * gravity[0] + gravity[1] * gravity[1] + gravity[2] * gravity[2])
        if (n > 1e-3f && n.isFinite()) {
            ux = gravity[0] / n
            uy = gravity[1] / n
            uz = gravity[2] / n
        }
    }
    val yawRate = wx * ux + wy * uy + wz * uz
    return PointerDelta(dx = -countsPerRadian * yawRate * dtSeconds, dy = -countsPerRadian * wx * dtSeconds)
}

/** 触控板的一步：手指位移（dp）乘灵敏度。 */
fun touchpadStep(dxDp: Float, dyDp: Float, countsPerDp: Float): PointerDelta =
    PointerDelta(dxDp * countsPerDp, dyDp * countsPerDp)

/** 触控板上按下到抬起不到这么久（毫秒）、移动不到 [TAP_MAX_DP] 算轻点。 */
const val TAP_MAX_MILLIS = 200L

/** 轻点允许的最大移动（dp）。 */
const val TAP_MAX_DP = 8f

/** 触控板上的一次按下抬起算不算轻点（发一次左键）。 */
fun isTap(durationMillis: Long, travelDp: Float): Boolean =
    durationMillis in 0 until TAP_MAX_MILLIS && travelDp < TAP_MAX_DP

/**
 * 空中鼠标按住期间的状态：记着上一条陀螺仪读数的时间，按住后的第一条只记时间、不出位移。
 * 只在一个协程里用。
 */
class AirMouseTracker {
    private var lastNanos: Long? = null

    /** 松手或重新按住时调：下一条读数当成第一条。 */
    fun reset() {
        lastNanos = null
    }

    fun step(wx: Float, wy: Float, wz: Float, timestampNanos: Long, gravity: FloatArray?, countsPerRadian: Float): PointerDelta {
        val last = lastNanos
        lastNanos = timestampNanos
        if (last == null) return PointerDelta.ZERO
        val dt = (timestampNanos - last) / 1e9f
        return airMouseStep(wx, wy, wz, gravity, dt, countsPerRadian)
    }
}

/**
 * 把小数位移累加成整数计数：每次取整数部分发出、余数留着下次；一次超出 ±127 的部分丢掉（余数也清掉，免得之后一直追）。
 * 只在一个线程上用。
 */
class PointerAccumulator {
    private var restX = 0f
    private var restY = 0f

    fun reset() {
        restX = 0f
        restY = 0f
    }

    /** 加上这一步，返回这次要发的整数计数（dx, dy）。 */
    fun add(delta: PointerDelta): Pair<Int, Int> {
        val (x, restXNext) = take(restX + delta.dx)
        val (y, restYNext) = take(restY + delta.dy)
        restX = restXNext
        restY = restYNext
        return x to y
    }

    private fun take(total: Float): Pair<Int, Float> {
        if (!total.isFinite()) return 0 to 0f
        if (abs(total) > MOUSE_AXIS_LIMIT) return (if (total > 0) MOUSE_AXIS_LIMIT else -MOUSE_AXIS_LIMIT) to 0f
        // 向零取整：余数和位移同号，慢慢挪也能凑满一个计数
        val whole = total.toInt()
        val rest = total - whole
        // 浮点误差（三次 0.4 得到 1.1999999）不要让余数差一点点凑不满
        return if (abs(rest) > 1f - ROUNDING_SLACK) {
            val rounded = total.roundToInt()
            rounded to (total - rounded)
        } else {
            whole to rest
        }
    }

    private companion object {
        const val ROUNDING_SLACK = 1e-4f
    }
}
