package dev.toolbox.core.measure

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp

/**
 * 某一刻的姿态，也是接下来一小会儿的走向：手在转的时候两条读数之间按现在的速度接着走，屏幕每一帧都有新的位置。
 *
 * @property rotation 去掉了手抖的朝向。水平方向上的零点是开始读的那一刻，不是北。
 * @property measured 没去手抖的，录制用。
 * @property generation 第几段连续的读数。读数断过以后水平方向从头算，这个数加一，断开之前记下的朝向就不能再比。
 * @property still 手机停稳了。
 */
class Pose internal constructor(
    val rotation: Rotation,
    val measured: Rotation,
    val generation: Int,
    val still: Boolean,
    /** 去手抖落下的那一点，和追上去的快慢（1 / 秒）。 */
    private val behind: Vector,
    private val rate: Double,
    /** 手机正在转的速度（rad/s，机身坐标系）。 */
    private val speed: Vector,
    private val nanos: Long,
) : Trajectory<Rotation> {

    override fun at(nanos: Long): Rotation {
        val t = (nanos - this.nanos).coerceIn(0L, MAX_AHEAD_NANOS) / 1e9
        if (t == 0.0) return rotation
        val caught = 1 - exp(-rate * t)
        return rotation * Rotation.ofVector(behind * caught + speed * (t - caught / rate))
    }

    override fun isSettled(nanos: Long): Boolean = nanos - this.nanos >= MAX_AHEAD_NANOS

    /** 换一个时钟：同一份姿态，时刻加上 [offset]。 */
    internal fun shifted(offset: Long) = Pose(rotation, measured, generation, still, behind, rate, speed, nanos + offset)

    private companion object {
        /** 最多往前猜这么久：再久还没有新读数，就是停了。界面每秒拿到 60 份，屏幕最多要往前猜两三帧。 */
        const val MAX_AHEAD_NANOS = 30_000_000L
    }
}

/**
 * 用加速度计和陀螺仪算姿态。
 *
 * 动的时候跟着陀螺仪走，快、不受手的加速影响；加速度计只慢慢把「上」拉回来。一停稳就改信加速度计，
 * 零点几秒里收到它量的方向上，所以同一个地方不管之前怎么动过，放回去都是同一个数。
 * 系统的重力传感器也是这么融合的，但动过以后剩下的偏差要拖很久才消掉，置零以后多拿放几次就回不到中间。
 *
 * 加速度计只改「上」，不改水平方向的转角。停稳时顺便量陀螺仪的零偏，之后的读数先减掉它。
 *
 * 两种读数各自按时间顺序喂进来，只在一个协程里用。时间都是读数自带的时间戳。
 *
 * @param hasGyroscope 没有陀螺仪的手机只靠加速度计。
 */
class PoseFusion(private val hasGyroscope: Boolean = true) {
    private var rotation: Rotation? = null
    private var generation = 0
    private var startNanos = 0L

    private var steady = Rotation.IDENTITY
    private var steadyNanos = NO_TIME
    private var swing = ZERO

    private var gyroNanos = NO_TIME
    private var turning = ZERO
    private val bias = GyroscopeBias()

    private var accelNanos = NO_TIME
    private var smoothAccel = ZERO
    private var gravity = STANDARD_GRAVITY

    /** 最近一次看出手机在动是什么时候。 */
    private var movedNanos = NO_TIME

    /** 喂一条加速度计读数（m/s²，机身坐标系）。没有陀螺仪时返回这一刻的姿态，有的话由 [gyroscope] 返回。 */
    fun accelerometer(x: Float, y: Float, z: Float, nanos: Long): Pose? {
        val reading = Vector(x.toDouble(), y.toDouble(), z.toDouble())
        val length = reading.length
        if (!length.isFinite() || length < MIN_LENGTH) return null
        val elapsed = nanos - accelNanos
        val current = rotation
        if (current == null || accelNanos == NO_TIME || elapsed !in 0..MAX_GAP_NANOS) {
            accelNanos = nanos
            smoothAccel = reading
            if (current == null || !hasGyroscope) start(reading, nanos)
            return if (hasGyroscope) null else steadied(nanos)
        }
        if (elapsed == 0L) return null
        accelNanos = nanos
        val dt = elapsed / 1e9
        smoothAccel += (reading - smoothAccel) * blend(dt, ACCEL_SECONDS)
        val shaken = (reading - smoothAccel).length
        if (shaken > MOVING_ACCELERATION) movedNanos = nanos
        val seconds = when {
            nanos - startNanos < START_NANOS -> START_SECONDS
            !hasGyroscope -> ALONE_SECONDS
            isStill(nanos) -> STILL_SECONDS
            else -> MOVING_SECONDS
        }
        // 手在推着手机加速时，读数里不全是重力：长度不对、来回变，都是推的，差得越多越不信
        val trust = if (isStill(nanos)) 1.0 else (1 - maxOf(abs(length - gravity), shaken) / DISTRUST).coerceAtLeast(0.0)
        if (isStill(nanos)) gravity += (length - gravity) * blend(dt, GRAVITY_SECONDS)
        rotation = levelled(current, reading, blend(dt, seconds) * trust)
        return if (hasGyroscope) null else steadied(nanos)
    }

    /** 喂一条陀螺仪读数（rad/s，机身坐标系），返回这一刻的姿态；加速度计还没来过时为 null。 */
    fun gyroscope(x: Float, y: Float, z: Float, nanos: Long): Pose? {
        val raw = Vector(x.toDouble(), y.toDouble(), z.toDouble())
        val before = turning
        val elapsed = nanos - gyroNanos
        val known = gyroNanos != NO_TIME && elapsed in 0..MAX_GAP_NANOS
        // 时间戳没变的是系统单独报精度变化时补发的
        if (known && elapsed == 0L) return null
        gyroNanos = nanos
        bias.watch(raw, nanos)
        turning = raw - bias.value
        if (turning.length > MOVING_TURN) movedNanos = nanos
        val current = rotation ?: return null
        if (!known) {
            // 断过：中间怎么转的不知道。等加速度计重新给出「上」
            if (generation > 0 && steadyNanos != NO_TIME) {
                rotation = null
                accelNanos = NO_TIME
                return null
            }
            return steadied(nanos)
        }
        val dt = elapsed / 1e9
        rotation = (current * Rotation.ofVector((before + turning) * (dt / 2))).normalized()
        swing += (turning - swing) * blend(dt, SWING_SECONDS)
        return steadied(nanos)
    }

    private fun start(up: Vector, nanos: Long) {
        // 从「屏幕朝上平放」转过去，水平方向上不转
        rotation = levelled(Rotation.IDENTITY, up, 1.0)
        generation++
        startNanos = nanos
        movedNanos = nanos
        steadyNanos = NO_TIME
        swing = ZERO
    }

    private fun isStill(nanos: Long) = nanos - movedNanos >= QUIET_NANOS

    /** 把 [from] 里的「上」往加速度计量的 [up] 拉过去 [share]（0–1）。转轴是水平的，不改水平方向。 */
    private fun levelled(from: Rotation, up: Vector, share: Double): Rotation {
        val old = from.up()
        val axis = up.cross(old)
        val sine = axis.length
        val angle = atan2(sine, up.dot(old))
        if (sine < 1e-9 * up.length) return if (angle < 1) from else from * Rotation.ofVector(Vector(angle * share, 0.0, 0.0))
        return (from * Rotation.ofVector(axis * (angle * share / sine))).normalized()
    }

    /**
     * 去掉手抖：低通，截止频率跟着手转得多快走。快慢取自陀螺仪，去掉来回的抖动以后再算，
     * 所以手一转马上就跟，停着抖不跟；光看读数变化的滤波器起步时要先黏一下再追上去。
     */
    private fun steadied(nanos: Long): Pose {
        val target = rotation!!
        val still = isStill(nanos)
        if (steadyNanos == NO_TIME) {
            steady = target
            steadyNanos = nanos
            return Pose(target, target, generation, still, ZERO, 1.0, ZERO, nanos)
        }
        val dt = (nanos - steadyNanos) / 1e9
        steadyNanos = nanos
        val rate = 2 * PI * (STEADY_HZ + STEADY_HZ_PER_SPEED * swing.length).coerceAtMost(FASTEST_HZ)
        val behind = (steady.inverse() * target).toVector()
        val left = exp(-rate * dt)
        steady = (steady * Rotation.ofVector(behind * (1 - left))).normalized()
        return Pose(steady, target, generation, still, behind * left, rate, swing, nanos)
    }

    companion object {
        private const val NO_TIME = Long.MIN_VALUE / 2
        private val ZERO = Vector(0.0, 0.0, 0.0)
        private const val STANDARD_GRAVITY = 9.80665

        /** 自由落体时没有方向可言。 */
        private const val MIN_LENGTH = 1.0

        /** 读数断了这么久就从头算（切到后台、数据源中断）。更短的空当按前后两条的平均接上。 */
        const val MAX_GAP_NANOS = 1_000_000_000L

        // 加速度计把「上」拉回来的时间常数（秒）：刚开始、停稳、在动、没有陀螺仪
        private const val START_NANOS = 200_000_000L
        private const val START_SECONDS = 0.05
        private const val STILL_SECONDS = 0.12
        private const val MOVING_SECONDS = 1.5
        private const val ALONE_SECONDS = 0.1

        /** 不动满这么久才算停稳。 */
        private const val QUIET_NANOS = 150_000_000L

        /** 转得比这快（rad/s，约 3°/s）、加速度变得比这多（m/s²）就是在动。手拿着的时候一直算在动。 */
        private const val MOVING_TURN = 0.06
        private const val MOVING_ACCELERATION = 0.3
        private const val ACCEL_SECONDS = 0.1

        /** 差到这么多（m/s²）就完全不信。 */
        private const val DISTRUST = 1.0

        /** 加速度计自己的刻度误差：停稳时慢慢记下它量到的重力有多大。 */
        private const val GRAVITY_SECONDS = 1.0

        // 去手抖：停着时的截止频率、每 rad/s 加多少、最多多少（Hz）；手转得多快按这个时间常数取
        private const val STEADY_HZ = 1.2
        private const val STEADY_HZ_PER_SPEED = 11.5
        private const val FASTEST_HZ = 8.0
        private const val SWING_SECONDS = 0.06

        private fun blend(dt: Double, seconds: Double) = 1 - exp(-dt / seconds)
    }
}

/**
 * 陀螺仪的零偏：手机停稳时（半秒里三轴转速几乎不变、又都接近 0）这半秒的平均转速。
 * 拿在手里时手的抖动超过这个门槛，零偏不动。
 */
private class GyroscopeBias {
    var value = Vector(0.0, 0.0, 0.0)
        private set

    private var start = 0L
    private var count = 0
    private val sum = DoubleArray(AXES)
    private val min = DoubleArray(AXES)
    private val max = DoubleArray(AXES)

    fun watch(raw: Vector, nanos: Long) {
        val v = doubleArrayOf(raw.x, raw.y, raw.z)
        if (count == 0 || nanos - start !in 0..2 * WINDOW_NANOS) restart(nanos)
        add(v)
        if ((0 until AXES).any { max[it] - min[it] > STILL_RANGE }) {
            // 动了：从这一条重新开始看
            restart(nanos)
            add(v)
            return
        }
        if (nanos - start >= WINDOW_NANOS && count >= MIN_SAMPLES) {
            val mean = sum.map { it / count }
            if (mean.all { abs(it) <= MAX_BIAS }) value = Vector(mean[0], mean[1], mean[2])
            count = 0
        }
    }

    private fun restart(nanos: Long) {
        start = nanos
        count = 0
        sum.fill(0.0)
        min.fill(Double.MAX_VALUE)
        max.fill(-Double.MAX_VALUE)
    }

    private fun add(v: DoubleArray) {
        for (i in 0 until AXES) {
            sum[i] += v[i]
            min[i] = minOf(min[i], v[i])
            max[i] = maxOf(max[i], v[i])
        }
        count++
    }

    private companion object {
        const val AXES = 3
        const val WINDOW_NANOS = 500_000_000L
        const val MIN_SAMPLES = 10

        /** 每个轴最大、最小值相差不超过这么多才算停稳（rad/s，约 0.7°/s）。 */
        const val STILL_RANGE = 0.012

        /** 平均转速比这大的更可能是人在很慢地转手机，不能当零偏吃掉（rad/s，约 0.23°/s）。 */
        const val MAX_BIAS = 0.004
    }
}
