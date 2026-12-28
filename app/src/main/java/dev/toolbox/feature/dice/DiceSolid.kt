package dev.toolbox.feature.dice

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 三维向量。骰子自己的坐标里 z 朝外、桌面的坐标里 z 朝上。 */
internal data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Float) = Vec3(x * k, y * k, z * k)
    infix fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    val length: Float get() = sqrt(this dot this)
    fun unit() = this * (1f / length)

    companion object {
        val X = Vec3(1f, 0f, 0f)
        val Y = Vec3(0f, 1f, 0f)
        val Z = Vec3(0f, 0f, 1f)
    }
}

/** 姿势，用单位四元数表示。`a * b` 是先转 b 再转 a。 */
internal data class Quat(val w: Float, val x: Float, val y: Float, val z: Float) {
    operator fun times(o: Quat): Quat = Quat(
        w * o.w - x * o.x - y * o.y - z * o.z,
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w,
    ).unit()

    operator fun times(v: Vec3): Vec3 {
        val u = Vec3(x, y, z)
        val t = (u cross v) * 2f
        return v + t * w + (u cross t)
    }

    fun inverse() = Quat(w, -x, -y, -z)

    /** 同一个转动只转 [k] 成，走近的那一边。 */
    fun part(k: Float): Quat {
        val q = if (w < 0f) Quat(-w, -x, -y, -z) else this
        val half = acos(q.w.coerceIn(-1f, 1f))
        val s = sin(half)
        if (s < 1e-4f) return Identity
        val f = sin(half * k) / s
        return Quat(cos(half * k), q.x * f, q.y * f, q.z * f).unit()
    }

    fun unit(): Quat {
        val n = 1f / sqrt(w * w + x * x + y * y + z * z)
        return Quat(w * n, x * n, y * n, z * n)
    }

    companion object {
        val Identity = Quat(1f, 0f, 0f, 0f)

        /** 绕单位向量 [axis] 转 [angle] 弧度。 */
        fun turn(axis: Vec3, angle: Float): Quat {
            val s = sin(angle / 2f)
            return Quat(cos(angle / 2f), axis.x * s, axis.y * s, axis.z * s)
        }

        /** 把两两垂直的单位向量 [right]、[up]、[out] 分别转到 x、y、z 轴上。 */
        fun align(right: Vec3, up: Vec3, out: Vec3): Quat {
            // 先把 out 转到 z，再绕 z 把 up 转到 y
            val c = out dot Vec3.Z
            val first = when {
                c > 0.99999f -> Identity
                c < -0.99999f -> turn(Vec3.X, PI.toFloat())
                else -> turn((out cross Vec3.Z).unit(), acos(c.coerceIn(-1f, 1f)))
            }
            val r = first * right
            return turn(Vec3.Z, -atan2(r.y, r.x)) * first
        }
    }
}

/**
 * 骰子的形状。
 *
 * @property size 画出来的外接圆半径是名义半径的几倍：面越少看着越小，放大一点才显得一样大。
 */
internal enum class SolidShape(val faces: Int, val size: Float) {
    D4(4, 1.3f),
    D6(6, 1.16f),
    D8(8, 1.12f),
    D10(10, 1.1f),
    D12(12, 1.03f),
    D20(20, 1.06f),
}

/** 面上的一个数：写在哪、朝哪边正着看。四面骰一个面上有三个，别的只有一个。 */
internal class FaceMark(val number: Int, val at: Vec3, val right: Vec3, val up: Vec3)

/** 一个面：[corners] 是顶点的下标，沿边一圈。 */
internal class SolidFace(val corners: IntArray, val normal: Vec3, val marks: List<FaceMark>)

/** 一个正多面体（十面骰是五方偏方面体）：顶点、面和面上的数。对着的两面加起来是面数加一。 */
internal class Solid private constructor(val shape: SolidShape) {
    val vertices: List<Vec3> = rawVertices(shape).let { raw ->
        val far = raw.maxOf { it.length }
        raw.map { it * (shape.size / far) }
    }
    val faces: List<SolidFace>

    /** 掷出第几点时哪个方向朝上，以及那时哪边是数字的正上方。 */
    private val tops: Map<Int, Pair<Vec3, Vec3>>

    init {
        val planes = planes()
        if (shape == SolidShape.D4) {
            // 四面骰没有朝上的面，读的是顶上那个尖：每个尖旁边的三个面上写同一个数
            faces = planes.map { (corners, normal) ->
                val middle = middle(corners)
                SolidFace(corners, normal, corners.map { i ->
                    val up = (vertices[i] - middle).unit()
                    FaceMark(i + 1, middle + (vertices[i] - middle) * D4_MARK_REACH, up cross normal, up)
                })
            }
            tops = vertices.indices.associate { i ->
                val out = vertices[i].unit()
                // 正对着人的那一面在下方，它的数字正着看
                val front = faces.first { i in it.corners }.normal
                (i + 1) to (out to (front - out * (front dot out)).unit() * -1f)
            }
        } else {
            val numbers = number(planes.map { it.second })
            faces = planes.mapIndexed { i, (corners, normal) ->
                val toward = when (shape) {
                    SolidShape.D6 -> (vertices[corners[0]] + vertices[corners[1]]) * 0.5f
                    SolidShape.D10 -> vertices[corners.first { it < 2 }]
                    else -> vertices[corners[0]]
                }
                val up = (toward - normal * (toward dot normal)).unit()
                SolidFace(corners, normal, listOf(FaceMark(numbers[i], middle(corners), up cross normal, up)))
            }
            tops = faces.associate { f -> f.marks[0].number to (f.normal to f.marks[0].up) }
        }
    }

    /** 停在 [number] 点、数字歪 [yaw] 弧度时的姿势。 */
    fun rest(number: Int, yaw: Float): Quat {
        val (out, up) = tops.getValue(number)
        return Quat.turn(Vec3.Z, yaw) * Quat.align(up cross out, up, out)
    }

    /** 有一个面平着朝上、那个面的数正着看时的姿势。四面骰站不成这样，只给小图标用。 */
    fun facing(): Quat = faces[0].let { f -> Quat.align(f.marks[0].right, f.marks[0].up, f.normal) }

    /** 这个姿势下朝上的是几点。 */
    fun numberUp(pose: Quat): Int = tops.maxBy { (_, t) -> (pose * t.first).z }.key

    private fun middle(corners: IntArray): Vec3 =
        corners.fold(Vec3(0f, 0f, 0f)) { sum, i -> sum + vertices[i] } * (1f / corners.size)

    /** 从顶点求出所有的面：三个顶点定一个平面，别的顶点都在它里侧就是一个面。 */
    private fun planes(): List<Pair<IntArray, Vec3>> {
        val found = LinkedHashMap<Set<Int>, Pair<IntArray, Vec3>>()
        for (i in vertices.indices) for (j in i + 1 until vertices.size) for (k in j + 1 until vertices.size) {
            var n = (vertices[j] - vertices[i]) cross (vertices[k] - vertices[i])
            if (n.length < EPSILON) continue
            n = n.unit()
            if (n dot vertices[i] < 0f) n *= -1f
            val d = n dot vertices[i]
            if (vertices.any { (it dot n) > d + EPSILON }) continue
            val on = vertices.indices.filter { abs((vertices[it] dot n) - d) < EPSILON }
            if (on.toSet() in found) continue
            val middle = middle(on.toIntArray())
            val u = (vertices[on[0]] - middle).unit()
            val w = n cross u
            val ring = on.sortedBy { atan2((vertices[it] - middle) dot w, (vertices[it] - middle) dot u) }
            found[on.toSet()] = ring.toIntArray() to n
        }
        return found.values.toList()
    }

    /** 给每个面编号：对面加起来是面数加一，大小数错开。 */
    private fun number(normals: List<Vec3>): IntArray {
        val count = normals.size
        val half = count / 2
        val stride = if (half % 3 == 0) 5 else 3
        val numbers = IntArray(count)
        var next = 0
        for (i in normals.indices) {
            if (numbers[i] != 0) continue
            val v = next * stride % half
            next++
            numbers[i] = if (next % 2 == 0) v + 1 else count - v
            numbers[normals.indices.first { (normals[it] dot normals[i]) < -0.999f }] = count + 1 - numbers[i]
        }
        return numbers
    }

    companion object {
        private const val EPSILON = 1e-3f

        /** 四面骰的数离面中心多远，1 是顶点。 */
        private const val D4_MARK_REACH = 0.45f

        private val all: Map<SolidShape, Solid> by lazy { SolidShape.entries.associateWith { Solid(it) } }

        fun of(shape: SolidShape): Solid = all.getValue(shape)

        private fun rawVertices(shape: SolidShape): List<Vec3> {
            val golden = (1 + sqrt(5f)) / 2
            val signs = listOf(-1f, 1f)
            val cube = signs.flatMap { a -> signs.flatMap { b -> signs.map { Vec3(a, b, it) } } }
            return when (shape) {
                SolidShape.D4 -> listOf(Vec3(1f, 1f, 1f), Vec3(1f, -1f, -1f), Vec3(-1f, 1f, -1f), Vec3(-1f, -1f, 1f))
                SolidShape.D6 -> cube
                SolidShape.D8 -> signs.flatMap { listOf(Vec3(it, 0f, 0f), Vec3(0f, it, 0f), Vec3(0f, 0f, it)) }
                SolidShape.D10 -> {
                    // 腰上十个点一高一低，高低差正好让四边形的四个点在一个平面里
                    val fifth = PI.toFloat() / 5
                    val tip = 1.12f
                    val z = tip * (1 - cos(fifth)) / (1 + cos(fifth))
                    listOf(Vec3(0f, 0f, tip), Vec3(0f, 0f, -tip)) +
                        (0..9).map { Vec3(cos(it * fifth), sin(it * fifth), if (it % 2 == 0) z else -z) }
                }
                SolidShape.D12 -> cube + signs.flatMap { a ->
                    signs.flatMap { b ->
                        listOf(
                            Vec3(0f, a / golden, b * golden),
                            Vec3(a / golden, b * golden, 0f),
                            Vec3(b * golden, 0f, a / golden),
                        )
                    }
                }
                SolidShape.D20 -> signs.flatMap { a ->
                    signs.flatMap { b ->
                        listOf(Vec3(0f, a, b * golden), Vec3(a, b * golden, 0f), Vec3(b * golden, 0f, a))
                    }
                }
            }
        }
    }
}
