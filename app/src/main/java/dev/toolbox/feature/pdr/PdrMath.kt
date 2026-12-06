package dev.toolbox.feature.pdr

import dev.toolbox.core.measure.AngleMath
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** 室内步行轨迹的几何计算（纯函数，有单元测试）。 */
internal object PdrMath {
    /**
     * 机身 +Y（顶边）的水平分量在这两个值之间时，把顶边和背面（−Z）两支的指向按权重混起来：高于上限只用顶边，
     * 低于下限只用背面，中间随水平分量平滑地从一支换到另一支（纯俯仰时约在 50°–70° 之间）。
     * +Y 的水平分量不到 0.65 时 −Z 的水平分量一定不小于 0.76，所以混的这一段里两支都有定义。
     */
    const val BLEND_LOW = 0.35
    const val BLEND_HIGH = 0.65

    /**
     * 由旋转向量（游戏旋转向量或旋转向量）算「往前走」的方位角（度，0 = 参照系的北，顺时针到 360）。
     *
     * 手机拿得比较平时取顶边的指向；手机竖着拿（顶边朝上）时取背面的指向。手机只绕自己的横轴抬起时两种取法
     * 给出同一个方位；歪着拿（在屏幕平面里转了一点，或绕长边侧倾）时两支会差十几度，所以中间一段两支按权重
     * 混着取（见 [BLEND_LOW]），抬起、放下的过程中方向连续地变，不在某个角度上一下跳过去。
     *
     * @param values x、y、z，可能还有 w；没有 w 时按单位四元数补出来。
     * @return 0 ≤ 方位角 < 360；不足三个分量或含 NaN / 无穷大时为 null。
     */
    fun forwardHeading(values: FloatArray): Float? {
        if (values.size < 3) return null
        for (i in 0 until minOf(4, values.size)) if (!values[i].isFinite()) return null
        val x = values[0].toDouble()
        val y = values[1].toDouble()
        val z = values[2].toDouble()
        val w = if (values.size >= 4) values[3].toDouble() else sqrt((1.0 - x * x - y * y - z * z).coerceAtLeast(0.0))
        // 设备 → 世界的旋转矩阵里的四项：第 1 列是机身 +Y 的东、北分量，第 2 列是机身 +Z 的
        val r01 = 2 * x * y - 2 * z * w
        val r11 = 1 - 2 * x * x - 2 * z * z
        val r02 = 2 * x * z + 2 * y * w
        val r12 = 2 * y * z - 2 * x * w
        val top = hypot(r01, r11)
        val radians = when {
            top >= BLEND_HIGH -> atan2(r01, r11)
            top <= BLEND_LOW -> atan2(-r02, -r12)
            else -> {
                // 两支各取水平方向的单位向量，按 smoothstep 权重相加：两端的斜率为 0，接上只用一支的部分时也不折
                val back = hypot(r02, r12)
                val s = (top - BLEND_LOW) / (BLEND_HIGH - BLEND_LOW)
                val weight = s * s * (3 - 2 * s)
                atan2(weight * r01 / top - (1 - weight) * r02 / back, weight * r11 / top - (1 - weight) * r12 / back)
            }
        }
        return AngleMath.normalize(Math.toDegrees(radians).toFloat())
    }

    /** 从 [from] 朝 [headingDeg]（0 = 图的上方，顺时针）走 [strideMeters]；楼层不变。 */
    fun advance(from: PdrPoint, strideMeters: Double, headingDeg: Double): PdrPoint {
        val r = Math.toRadians(headingDeg)
        return from.copy(east = from.east + strideMeters * sin(r), north = from.north + strideMeters * cos(r))
    }

    /** 两个方位角之间的夹角（0–180 度）。 */
    fun angleBetween(a: Double, b: Double): Double {
        val d = abs((a - b) % 360.0)
        return if (d > 180) 360 - d else d
    }
}

/**
 * 最近一段时间的方位角，按传感器时间戳存，供步子按自己的时间戳回头去查（步伐检测的事件会晚到）。
 * 环形缓冲，满了覆盖最旧的；存的是 sin、cos，平均时不会被 0° / 360° 拉向 180°。不线程安全。
 *
 * @param capacity 存多少条；60 Hz 下 600 条是 10 秒，比步伐检测允许的晚到时间（2 秒）长得多。
 */
internal class HeadingHistory(val capacity: Int = DEFAULT_CAPACITY) {
    init {
        require(capacity > 0) { "容量要大于 0" }
    }

    private val nanos = LongArray(capacity)
    private val sines = DoubleArray(capacity)
    private val cosines = DoubleArray(capacity)
    private var next = 0

    /** 存了几条。 */
    var size = 0
        private set

    fun add(timestampNanos: Long, degrees: Float) {
        if (!degrees.isFinite()) return
        val r = Math.toRadians(degrees.toDouble())
        nanos[next] = timestampNanos
        sines[next] = sin(r)
        cosines[next] = cos(r)
        next = (next + 1) % capacity
        if (size < capacity) size++
    }

    fun clear() {
        size = 0
        next = 0
    }

    /**
     * [fromNanos, toNanos] 里各条的圆周平均（度，0–360）。区间里一条也没有时取时间离 [toNanos] 最近的一条；
     * 什么都没存时为 null。
     */
    fun mean(fromNanos: Long, toNanos: Long): Float? {
        if (size == 0) return null
        var s = 0.0
        var c = 0.0
        var count = 0
        var nearest = -1
        var nearestGap = Long.MAX_VALUE
        for (k in 0 until size) {
            val i = (next - 1 - k + capacity) % capacity
            val t = nanos[i]
            if (t in fromNanos..toNanos) {
                s += sines[i]
                c += cosines[i]
                count++
            }
            val gap = abs(t - toNanos)
            if (gap < nearestGap) {
                nearestGap = gap
                nearest = i
            }
        }
        if (count == 0) {
            s = sines[nearest]
            c = cosines[nearest]
        }
        return AngleMath.normalize(Math.toDegrees(atan2(s, c)).toFloat())
    }

    companion object {
        const val DEFAULT_CAPACITY = 600
    }
}
