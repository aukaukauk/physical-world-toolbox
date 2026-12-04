package dev.toolbox.feature.height

import dev.toolbox.core.measure.NO_READING_TEXT
import dev.toolbox.core.measure.TiltMath
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * 用什么瞄准：
 * - [EDGE] 沿手机顶边看过去（手机平举、顶边朝向物体），瞄准线是机身的 +Y 轴；
 * - [CAMERA] 用后置摄像头，取景框中心的十字对准，瞄准线是镜头的光轴（机身的 −Z 轴）。
 */
enum class AimMode { EDGE, CAMERA }

/**
 * 怎么算高度：
 * - [EYE_LEVEL] 只瞄顶部：高度 = 距离 × tan(仰角) + 眼高。假设物体底部和脚下在同一高度。
 * - [TWO_ANGLES] 先瞄底部、再瞄顶部：高度 = 距离 × (tan 顶部角 − tan 底部角)。不用眼高，地面不平也行。
 */
enum class HeightMethod { EYE_LEVEL, TWO_ANGLES }

/**
 * 记下来的一个角度。
 *
 * @property degrees 仰角（度，向上为正，向下的俯角为负）。
 * @property spread 记录前那一小段时间里角度的晃动（最大和最小之差的一半，度）；按下时手稳不稳。
 */
data class RecordedAngle(val degrees: Float, val spread: Float = 0f)

/** 测高的纯计算：瞄准线的仰角、三角测量、误差放大系数、步进和格式。不依赖 Android。 */
object HeightMath {

    /** 角度超过它（向上或向下）就不算：tan 太大，一点点角度误差就把高度放大很多。 */
    const val MAX_ANGLE = 80f

    /** 超过它提示「太陡，退远一点」。 */
    const val STEEP_ANGLE = 70f

    /** 记录时晃动超过它（度）提示手不稳。 */
    const val UNSTEADY_SPREAD = 0.5f

    /** 距离范围（米）。10 m 以内每步 0.5 m，再远每步 1 m。 */
    const val MIN_DISTANCE = 2f
    const val MAX_DISTANCE = 200f
    const val FINE_DISTANCE_LIMIT = 10f
    const val DEFAULT_DISTANCE = 20f

    /** 眼高范围（米），每步 5 cm。 */
    const val MIN_EYE_HEIGHT = 0.5f
    const val MAX_EYE_HEIGHT = 2.5f
    const val DEFAULT_EYE_HEIGHT = 1.5f

    /** 算稳定角度至少要几条读数。 */
    const val MIN_STEADY_SAMPLES = 5

    /**
     * 瞄准线的仰角（度，向上为正），由重力向量（重力传感器读数或静止时的加速度计读数）算：
     * 顶边瞄准是 [TiltMath] 的前后倾角（+Y 轴离水平面的角度），相机瞄准是总倾角减 90°（−Z 轴离水平面的角度）。
     * 两者都和手机绕瞄准线怎么转无关。读数无效时为 null。
     */
    fun elevation(gravity: FloatArray, aim: AimMode): Float? {
        val tilt = TiltMath.fromGravity(gravity) ?: return null
        return when (aim) {
            AimMode.EDGE -> tilt.y
            AimMode.CAMERA -> tilt.total - RIGHT_ANGLE
        }
    }

    /** 只瞄顶部：距离 × tan(仰角) + 眼高。角度超过 [MAX_ANGLE]、输入无效、结果不是正数时为 null。 */
    fun heightEyeLevel(distance: Float, topDegrees: Float, eyeHeight: Float): Float? {
        if (!valid(distance) || !eyeHeight.isFinite() || eyeHeight < 0f || !usableAngle(topDegrees)) return null
        val h = distance * tanDeg(topDegrees) + eyeHeight
        return h.takeIf { it.isFinite() && it > 0f }
    }

    /** 两次瞄准：距离 × (tan 顶部角 − tan 底部角)。顶部不比底部高、角度超范围、输入无效时为 null。 */
    fun heightTwoAngles(distance: Float, topDegrees: Float, baseDegrees: Float): Float? {
        if (!valid(distance) || !usableAngle(topDegrees) || !usableAngle(baseDegrees)) return null
        val h = distance * (tanDeg(topDegrees) - tanDeg(baseDegrees))
        return h.takeIf { it.isFinite() && it > 0f }
    }

    /** 距离差 1 m，高度差多少米：tan 顶部角 − tan 底部角（只瞄顶部时底部角当 0）。 */
    fun perMeterOfDistance(topDegrees: Float, baseDegrees: Float = 0f): Float? {
        if (!usableAngle(topDegrees) || !usableAngle(baseDegrees)) return null
        return abs(tanDeg(topDegrees) - tanDeg(baseDegrees))
    }

    /** 顶部角差 1°，高度差多少米：距离 × (π / 180) / cos²(顶部角)。 */
    fun perDegreeOfAngle(distance: Float, topDegrees: Float): Float? {
        if (!valid(distance) || !usableAngle(topDegrees)) return null
        val c = cos(Math.toRadians(topDegrees.toDouble()))
        return (distance * (PI / 180.0) / (c * c)).toFloat()
    }

    /** 角度在能用的范围里（有限、绝对值不超过 [MAX_ANGLE]）。 */
    fun usableAngle(degrees: Float): Boolean = degrees.isFinite() && abs(degrees) <= MAX_ANGLE

    /** 太陡了，误差放大得厉害。 */
    fun isSteep(degrees: Float): Boolean = degrees.isFinite() && abs(degrees) > STEEP_ANGLE

    /**
     * 按下按钮之前那一小段时间（[fromNanos]..[toNanos]）里的平均仰角：按下的那一下手指会把手机压歪，
     * 所以不用按下之后的读数。读数不够 [MIN_STEADY_SAMPLES] 条时为 null（调用方用当前的平滑值）。
     */
    fun steadyAngle(samples: List<GravitySample>, fromNanos: Long, toNanos: Long, aim: AimMode): RecordedAngle? {
        val angles = samples.asSequence()
            .filter { it.nanos in fromNanos..toNanos }
            .mapNotNull { elevation(it.values, aim) }
            .toList()
        if (angles.size < MIN_STEADY_SAMPLES) return null
        val mean = angles.average().toFloat()
        val spread = ((angles.max() - angles.min()) / 2f)
        return RecordedAngle(mean, spread)
    }

    /** 距离加减一步：10 m 以内每步 0.5 m，再远每步 1 m，夹在 [MIN_DISTANCE]..[MAX_DISTANCE]。 */
    fun stepDistance(current: Float, steps: Int): Float {
        var halves = (current * 2f).roundToInt()
        repeat(abs(steps)) {
            halves += if (steps > 0) {
                if (halves < FINE_DISTANCE_LIMIT * 2) 1 else 2 - halves % 2
            } else {
                if (halves <= FINE_DISTANCE_LIMIT * 2) -1 else -(if (halves % 2 == 0) 2 else 1)
            }
        }
        return (halves / 2f).coerceIn(MIN_DISTANCE, MAX_DISTANCE)
    }

    /** 眼高加减 5 cm，夹在范围里。用整数厘米运算，免得累积误差。 */
    fun stepEyeHeight(current: Float, steps: Int): Float {
        val cm = (current * 100f).roundToInt() + steps * EYE_STEP_CM
        return (cm / 100f).coerceIn(MIN_EYE_HEIGHT, MAX_EYE_HEIGHT)
    }

    /** 高度：一位小数（「11.3」）。 */
    fun formatHeight(meters: Float?): String =
        if (meters == null || !meters.isFinite()) NO_READING_TEXT else String.format(Locale.ROOT, "%.1f", meters)

    /** 距离：整数写整数（「20」），否则一位小数（「7.5」）。 */
    fun formatDistance(meters: Float): String {
        if (!meters.isFinite()) return NO_READING_TEXT
        val halves = (meters * 2f).roundToInt()
        return if (halves % 2 == 0) (halves / 2).toString() else String.format(Locale.ROOT, "%.1f", halves / 2f)
    }

    /** 眼高：两位小数（「1.50」）。 */
    fun formatEyeHeight(meters: Float): String = String.format(Locale.ROOT, "%.2f", meters)

    /** 角度的大小，一位小数（「26.3」），不带正负号：仰角 / 俯角由文字说明。 */
    fun formatAngle(degrees: Float): String =
        if (!degrees.isFinite()) NO_READING_TEXT else String.format(Locale.ROOT, "%.1f", abs((degrees * 10f).roundToInt()) / 10f)

    /** 误差放大系数：两位有效的小数（「0.49」「1.2」）。 */
    fun formatSensitivity(meters: Float): String = when {
        !meters.isFinite() -> NO_READING_TEXT
        meters < 10f -> String.format(Locale.ROOT, "%.2f", meters)
        else -> String.format(Locale.ROOT, "%.1f", meters)
    }

    private fun valid(distance: Float) = distance.isFinite() && distance > 0f

    private fun tanDeg(degrees: Float): Float = tan(Math.toRadians(degrees.toDouble())).toFloat()

    private const val RIGHT_ANGLE = 90f
    private const val EYE_STEP_CM = 5
}

/** 一条原始重力读数和它到达的时间（`System.nanoTime()`，和按下按钮的时间同一个基准）。 */
class GravitySample(val nanos: Long, val values: FloatArray)

/**
 * 最近一段原始重力读数的环形缓冲（记录时算「按下之前」的平均角度用）。传感器线程写、主线程读，加了锁。
 */
class GravityBuffer(private val capacity: Int = DEFAULT_CAPACITY) {
    private val items = ArrayDeque<GravitySample>(capacity)

    fun add(nanos: Long, values: FloatArray) {
        if (values.size < 3) return
        synchronized(items) {
            if (items.size == capacity) items.removeFirst()
            items.addLast(GravitySample(nanos, values.copyOf(3)))
        }
    }

    fun snapshot(): List<GravitySample> = synchronized(items) { items.toList() }

    fun clear() = synchronized(items) { items.clear() }

    private companion object {
        /** 60 Hz 下约 4 秒。 */
        const val DEFAULT_CAPACITY = 256
    }
}
