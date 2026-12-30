package dev.toolbox.core.measure

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 一个朝向（单位四元数），不可变：把机身坐标系里的方向转成地面坐标系（z 朝上）里的。乘法按机身坐标系：
 * `a * b` 是先转 a、再在转过以后的机身上转 b，陀螺仪给的正是机身坐标系里的转速。
 */
class Rotation(val w: Double, val x: Double, val y: Double, val z: Double) {

    operator fun times(o: Rotation) = Rotation(
        w * o.w - x * o.x - y * o.y - z * o.z,
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w,
    )

    /** 反着转回去。 */
    fun inverse() = Rotation(w, -x, -y, -z)

    /** 连乘上万次以后长度会走样，每一步拉回 1。 */
    fun normalized(): Rotation {
        val n = sqrt(w * w + x * x + y * y + z * z)
        return if (n > 0.0 && n.isFinite()) Rotation(w / n, x / n, y / n, z / n) else IDENTITY
    }

    /** 「上」在机身坐标系里指向哪（单位向量），和手机静止时加速度计、重力传感器的读数同一个方向。 */
    fun up() = Vector(2 * (x * z - w * y), 2 * (y * z + w * x), w * w - x * x - y * y + z * z)

    /** 转轴乘以转过的弧度，走近的那一边（不超过半圈）。[ofVector] 的反函数。 */
    fun toVector(): Vector {
        val sine = sqrt(x * x + y * y + z * z)
        if (sine < 1e-12) return Vector(0.0, 0.0, 0.0)
        val sign = if (w < 0) -1 else 1
        val k = sign * 2 * atan2(sine, sign * w) / sine
        return Vector(x * k, y * k, z * k)
    }

    companion object {
        val IDENTITY = Rotation(1.0, 0.0, 0.0, 0.0)

        /** 绕 [v] 这个方向转，转的弧度是它的长度。 */
        fun ofVector(v: Vector): Rotation {
            val angle = v.length
            if (angle < 1e-12) return IDENTITY
            val k = sin(angle / 2.0) / angle
            return Rotation(cos(angle / 2.0), v.x * k, v.y * k, v.z * k)
        }

        /** 两个朝向的「上」差多少度，水平方向转了多少不管。 */
        fun leanDegrees(a: Rotation, b: Rotation): Double {
            val up = a.up()
            return Math.toDegrees(atan2(up.cross(b.up()).length, up.dot(b.up())))
        }

        /**
         * 从 [from] 到 [to] 绕机身的 [axis] 转了多少度（−180 到 180，轴朝着自己看时逆时针为正）。轴的位置按 [from] 那一刻算。
         * 只算绕这根轴的那部分：中途拿起来、往别处歪一下再放回来，都不影响。
         */
        fun turnDegrees(from: Rotation, to: Rotation, axis: TurnAxis): Float {
            val r = from.inverse() * to
            val along = Vector(r.x, r.y, r.z).dot(axis.direction)
            val half = if (r.w < 0) atan2(-along, -r.w) else atan2(along, r.w)
            return Math.toDegrees(2 * half).toFloat()
        }
    }
}

/** 机身的三根轴，竖着拿手机时：[X] 朝右，[Y] 朝上，[Z] 从屏幕朝外。 */
enum class TurnAxis(val direction: Vector) {
    X(Vector(1.0, 0.0, 0.0)),
    Y(Vector(0.0, 1.0, 0.0)),
    Z(Vector(0.0, 0.0, 1.0)),
}

/** 三个分量的向量（双精度，算姿态用）。 */
class Vector(val x: Double, val y: Double, val z: Double) {
    val length: Double get() = sqrt(x * x + y * y + z * z)

    operator fun plus(o: Vector) = Vector(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vector) = Vector(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = Vector(x * k, y * k, z * k)

    fun cross(o: Vector) = Vector(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun dot(o: Vector) = x * o.x + y * o.y + z * o.z

    fun toFloatArray() = floatArrayOf(x.toFloat(), y.toFloat(), z.toFloat())
}
