package dev.toolbox.feature.gyroangle

import dev.toolbox.core.fixed
import dev.toolbox.core.measure.NO_READING_TEXT
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 一个朝向（单位四元数），不可变。乘法按机身坐标系：`a * b` 是先转 a、再在转过以后的机身上转 b，
 * 陀螺仪给的正是机身坐标系里的转速。
 */
class Rotation(val w: Double, val x: Double, val y: Double, val z: Double) {

    operator fun times(o: Rotation) = multiply(w, x, y, z, o.w, o.x, o.y, o.z, ::Rotation)

    /** 一次积分仍按「增量四元数 → 右乘 → 归一化」的顺序算，只把最后的姿态放进快照。 */
    internal fun advance(rx: Double, ry: Double, rz: Double): Rotation = vector(rx, ry, rz) { a, b, c, d ->
        multiply(w, x, y, z, a, b, c, d, ::unit)
    }

    /** 相对朝向只供这次读数用，不必构造逆四元数和乘积。 */
    internal inline fun <T> relative(to: Rotation, read: (Double, Double, Double, Double) -> T): T =
        multiply(w, -x, -y, -z, to.w, to.x, to.y, to.z, read)

    /** 反着转回去。 */
    fun inverse() = Rotation(w, -x, -y, -z)

    /** 连乘上万次以后长度会走样，每一步拉回 1。 */
    fun normalized(): Rotation = unit(w, x, y, z)

    companion object {
        val IDENTITY = Rotation(1.0, 0.0, 0.0, 0.0)

        internal inline fun <T> multiply(
            w: Double, x: Double, y: Double, z: Double,
            a: Double, b: Double, c: Double, d: Double,
            read: (Double, Double, Double, Double) -> T,
        ): T = read(
            w * a - x * b - y * c - z * d,
            w * b + x * a + y * d - z * c,
            w * c - x * d + y * a + z * b,
            w * d + x * c - y * b + z * a,
        )

        private fun unit(w: Double, x: Double, y: Double, z: Double): Rotation {
            val n = sqrt(w * w + x * x + y * y + z * z)
            return if (n > 0.0 && n.isFinite()) Rotation(w / n, x / n, y / n, z / n) else IDENTITY
        }

        /** 绕 ([rx], [ry], [rz]) 这个方向转，转的弧度是这个向量的长度。 */
        fun ofVector(rx: Double, ry: Double, rz: Double): Rotation = vector(rx, ry, rz) { w, x, y, z ->
            if (w == 1.0 && x == 0.0 && y == 0.0 && z == 0.0) IDENTITY else Rotation(w, x, y, z)
        }

        private inline fun vector(
            rx: Double, ry: Double, rz: Double,
            read: (Double, Double, Double, Double) -> Rotation,
        ): Rotation {
            val angle = sqrt(rx * rx + ry * ry + rz * rz)
            if (angle < 1e-12) return read(1.0, 0.0, 0.0, 0.0)
            val k = sin(angle / 2.0) / angle
            return read(cos(angle / 2.0), rx * k, ry * k, rz * k)
        }
    }
}

/**
 * 积分到某一刻的朝向。
 *
 * @property generation 第几段连续的读数：读数断过（切到后台、数据源中断）以后朝向从头算，这个数加一，
 *   断开之前记下的零点就不能再用。
 */
class GyroPose(val generation: Int, val rotation: Rotation)

/**
 * 把陀螺仪的转速一条条加成朝向。每条读数都要喂进来（一条不能丢），只在一个协程里用。
 *
 * - 相邻两条读数的转速取平均再乘时间（梯形），时间用读数自己的时间戳。
 * - 两条读数隔得太久（[MAX_GAP_NANOS]）说明中间断过：朝向从头算，[GyroPose.generation] 加一。
 *   时间戳没变的重复读数（系统单独报精度变化时会重发一条）跳过。
 * - 手机停稳时（半秒里三轴转速几乎不变、又都接近 0）把这半秒的平均转速当零偏，之后的读数先减掉它。
 *   拿在手里时手的抖动超过这个门槛，零偏不动。
 */
class GyroIntegrator {
    private var rotation = Rotation.IDENTITY
    private var generation = 0
    private var lastNanos = NO_TIME
    private var lastX = 0.0
    private var lastY = 0.0
    private var lastZ = 0.0
    private val bias = DoubleArray(AXES)

    // 判断「停稳」的窗口：起点、条数、三轴的和与最小、最大值
    private var windowStart = NO_TIME
    private var windowCount = 0
    private val windowSum = DoubleArray(AXES)
    private val windowMin = DoubleArray(AXES)
    private val windowMax = DoubleArray(AXES)

    /** 喂一条读数（rad/s，机身坐标系），返回这一刻的朝向。 */
    fun step(wx: Float, wy: Float, wz: Float, timestampNanos: Long): GyroPose {
        val x = wx.toDouble()
        val y = wy.toDouble()
        val z = wz.toDouble()
        val last = lastNanos
        val elapsed = timestampNanos - last
        when {
            last == NO_TIME || elapsed < 0L || elapsed > MAX_GAP_NANOS -> {
                rotation = Rotation.IDENTITY
                generation++
                windowStart = NO_TIME
            }
            elapsed == 0L -> return GyroPose(generation, rotation)
            else -> {
                val dt = elapsed / NANOS_PER_SECOND
                rotation = rotation.advance(
                    ((lastX + x) / 2.0 - bias[0]) * dt,
                    ((lastY + y) / 2.0 - bias[1]) * dt,
                    ((lastZ + z) / 2.0 - bias[2]) * dt,
                )
            }
        }
        lastNanos = timestampNanos
        lastX = x
        lastY = y
        lastZ = z
        watchStillness(x, y, z, timestampNanos)
        return GyroPose(generation, rotation)
    }

    private fun watchStillness(x: Double, y: Double, z: Double, nanos: Long) {
        if (windowStart == NO_TIME) startWindow(nanos)
        addToWindow(0, x)
        addToWindow(1, y)
        addToWindow(2, z)
        windowCount++
        if ((0 until AXES).any { windowMax[it] - windowMin[it] > STILL_RANGE }) {
            // 动了：从这一条重新开始看
            startWindow(nanos)
            addToWindow(0, x)
            addToWindow(1, y)
            addToWindow(2, z)
            windowCount = 1
            return
        }
        if (nanos - windowStart >= STILL_WINDOW_NANOS && windowCount >= MIN_STILL_SAMPLES) {
            if ((0 until AXES).all { abs(windowSum[it] / windowCount) <= MAX_BIAS }) {
                for (i in 0 until AXES) bias[i] = windowSum[i] / windowCount
            }
            windowStart = NO_TIME
        }
    }

    private fun startWindow(nanos: Long) {
        windowStart = nanos
        windowCount = 0
        for (i in 0 until AXES) {
            windowSum[i] = 0.0
            windowMin[i] = Double.MAX_VALUE
            windowMax[i] = -Double.MAX_VALUE
        }
    }

    private fun addToWindow(axis: Int, value: Double) {
        windowSum[axis] += value
        if (value < windowMin[axis]) windowMin[axis] = value
        if (value > windowMax[axis]) windowMax[axis] = value
    }

    companion object {
        private const val AXES = 3
        private const val NO_TIME = Long.MIN_VALUE
        private const val NANOS_PER_SECOND = 1e9

        /** 两条读数隔了这么久就算断过（正常是十几毫秒一条）。 */
        const val MAX_GAP_NANOS = 250_000_000L

        /** 停稳要持续这么久才取一次零偏。 */
        const val STILL_WINDOW_NANOS = 500_000_000L
        private const val MIN_STILL_SAMPLES = 10

        /** 这段时间里每个轴的转速最大、最小值相差不超过这么多才算停稳（rad/s，约 0.7°/s）。 */
        const val STILL_RANGE = 0.012

        /**
         * 平均转速不超过这么多才当成零偏（rad/s，约 0.23°/s）：系统校过的陀螺仪剩下的零偏比这小，
         * 比这大的更可能是人在很慢地转手机，不能吃掉。
         */
        const val MAX_BIAS = 0.004
    }
}

/** 转角仪的纯计算和格式化。 */
object GyroAngleMath {

    /** 从 [from] 转到 [to] 一共转了多少度（0–180）。绕哪个方向转都算；转过半圈以后往回减。 */
    fun angleDegrees(from: Rotation, to: Rotation): Float = from.relative(to) { w, x, y, z ->
        degrees(w, sqrt(x * x + y * y + z * z))
    }

    /** 页面同时显示角度和方向。相对转动只算一次，显示到零时再按规则抑制方向。 */
    internal inline fun <T> reading(from: Rotation, to: Rotation, read: (Float, Boolean) -> T): T =
        from.relative(to) { w, x, y, z ->
            val v = sqrt(x * x + y * y + z * z)
            read(degrees(w, v), clockwise(w, z, v))
        }

    internal fun degrees(w: Double, v: Double): Float = Math.toDegrees(2.0 * atan2(v, abs(w))).toFloat()

    /**
     * 从屏幕这一面看，手机是不是顺时针转过去的。只给示意图定画在哪一边用：
     * 转轴和屏幕的垂线差得远（把手机掀起来这种）时没有顺逆可言，一律按逆时针画。
     *
     * @param shown 页面上写着的度数。写着 0.0° 时两条线重合，画在哪边都一样，也按逆时针：这时的转轴全是噪声，
     *   手机放着不动也会来回翻。
     */
    fun isClockwise(from: Rotation, to: Rotation, shown: Float = Float.NaN): Boolean {
        if (shown == 0f) return false
        return from.relative(to) { w, x, y, z -> clockwise(w, z, sqrt(x * x + y * y + z * z)) }
    }

    internal fun clockwise(w: Double, z: Double, v: Double): Boolean {
        if (v < 1e-9) return false
        val axisZ = (if (w < 0.0) -z else z) / v
        return axisZ < -CLOCKWISE_AXIS
    }

    /** 补角：量墙角这样的内角时，手机转过的角度和内角加起来是 180°。 */
    fun supplement(degrees: Float): Float = 180f - degrees

    /** 半角：拼角、切斜口时每一边要切的角度。 */
    fun half(degrees: Float): Float = degrees / 2f

    /** 角度保留一位小数；没有读数时是「—」。 */
    fun format(degrees: Float?): String =
        if (degrees == null || !degrees.isFinite()) NO_READING_TEXT else fixed(abs(degrees), 1)

    /** 转轴在屏幕垂线上的分量小于这么多（负的）才算顺时针。 */
    private const val CLOCKWISE_AXIS = 0.5
}
