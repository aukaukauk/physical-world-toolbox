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

    /**
     * 转 [v]：`t = 2 (u × v)`，结果是 `v + w t + u × t`，u 是 (x, y, z)。
     * 滚动时每颗每帧要转几百个点，中间这几步不建对象，只建结果。
     */
    operator fun times(v: Vec3): Vec3 {
        val tx = (y * v.z - z * v.y) * 2f
        val ty = (z * v.x - x * v.z) * 2f
        val tz = (x * v.y - y * v.x) * 2f
        return Vec3(
            v.x + tx * w + (y * tz - z * ty),
            v.y + ty * w + (z * tx - x * tz),
            v.z + tz * w + (x * ty - y * tx),
        )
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
    D100(100, 1.02f),
}

/** 面上的一个数：写在哪、朝哪边正着看。四面骰一个面上有三个，别的只有一个。 */
internal class FaceMark(val number: Int, val at: Vec3, val right: Vec3, val up: Vec3)

/** 一条棱：两头的顶点和两边的面，都是下标。 */
internal class SolidEdge(val from: Int, val to: Int, val left: Int, val right: Int)

/** 一个面：[corners] 是顶点的下标，沿边一圈。 */
internal class SolidFace(val corners: IntArray, val normal: Vec3, val marks: List<FaceMark>)

/**
 * 一个正多面体（十面骰是五方偏方面体，百面骰是切出一百个面的球）：顶点、面和面上的数。
 * 对着的两面加起来是面数加一。
 */
internal class Solid private constructor(val shape: SolidShape) {
    val vertices: List<Vec3> = rawVertices(shape).let { raw ->
        val far = raw.maxOf { it.length }
        raw.map { it * (shape.size / far) }
    }
    val faces: List<SolidFace>

    /** 所有的棱，每条只有一份。 */
    val edges: List<SolidEdge>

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
        val sides = HashMap<Pair<Int, Int>, Int>()
        edges = buildList {
            faces.forEachIndexed { i, face ->
                face.corners.forEachIndexed { k, a ->
                    val b = face.corners[(k + 1) % face.corners.size]
                    val other = sides.put(minOf(a, b) to maxOf(a, b), i)
                    if (other != null) add(SolidEdge(a, b, other, i))
                }
            }
        }
    }

    /** 停在 [number] 点、数字歪 [yaw] 弧度时的姿势。 */
    fun rest(number: Int, yaw: Float): Quat {
        val (out, up) = tops.getValue(number)
        return Quat.turn(Vec3.Z, yaw) * Quat.align(up cross out, up, out)
    }

    /** 这个姿势下朝上的是几点。 */
    fun numberUp(pose: Quat): Int = tops.maxBy { (_, t) -> (pose * t.first).z }.key

    private fun middle(corners: IntArray): Vec3 =
        corners.fold(Vec3(0f, 0f, 0f)) { sum, i -> sum + vertices[i] } * (1f / corners.size)

    /** 从顶点求出所有的面：三个顶点定一个平面，别的顶点都在它里侧就是一个面。 */
    private fun planes(): List<Pair<IntArray, Vec3>> {
        // 百面骰的面朝哪边是定好的，不用找；顶点多，三个三个地试也太慢
        if (shape == SolidShape.D100) return HUNDRED.map { n ->
            val d = vertices.maxOf { it dot n }
            ring(vertices.indices.filter { (vertices[it] dot n) > d - EPSILON }, n) to n
        }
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
            found[on.toSet()] = ring(on, n) to n
        }
        return found.values.toList()
    }

    /** 把一个面上的顶点沿边排成一圈。 */
    private fun ring(on: List<Int>, n: Vec3): IntArray {
        val middle = middle(on.toIntArray())
        val u = (vertices[on[0]] - middle).unit()
        val w = n cross u
        return on.sortedBy { atan2((vertices[it] - middle) dot w, (vertices[it] - middle) dot u) }.toIntArray()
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

        /**
         * 百面骰一半的面朝哪边，另一半正好相反：纬度、经度，单位 0.1°。
         *
         * 是让五十对相对的点互相推开、推到不动算出来的，相邻的两面隔 19.5° 到 21.5°。
         */
        private val HALF = intArrayOf(
            778, 93, 777, 1300, 766, 2655, 665, 1951, 650, 650, 611, 3284, 582, 2409, 577, 1496, 573, 113, 570, 1060,
            567, 2893, 480, 427, 464, 2113, 458, 1802, 439, 736, 434, 2653, 417, 3431, 411, 1274, 407, 3139, 369, 101,
            363, 2401, 360, 1539, 357, 980, 330, 2891, 294, 320, 275, 564, 267, 1967, 261, 2194, 240, 1752, 232, 3301,
            229, 2662, 224, 1155, 214, 796, 212, 3551, 192, 1369, 191, 3069, 159, 2454, 137, 1573, 132, 157, 111, 2844,
            108, 390, 101, 988, 75, 2265, 71, 624, 68, 2042, 52, 3436, 41, 1826, 27, 3218, 19, 1210, 16, 2621,
        )

        private val HUNDRED: List<Vec3> by lazy {
            val half = List(HALF.size / 2) { i ->
                val lat = HALF[2 * i] * PI.toFloat() / 1800
                val lon = HALF[2 * i + 1] * PI.toFloat() / 1800
                Vec3(cos(lat) * cos(lon), cos(lat) * sin(lon), sin(lat))
            }
            half + half.map { it * -1f }
        }

        /** 相邻的面朝向的夹角余弦都比这个大。 */
        private const val NEAR = 0.8f

        /** 用时才算，各算各的：百面骰要算一会儿，没放它就不等。 */
        private val all: Map<SolidShape, Lazy<Solid>> = SolidShape.entries.associateWith { lazy { Solid(it) } }

        fun of(shape: SolidShape): Solid = all.getValue(shape).value

        /** 照着 [normals] 每个方向在单位球外切一刀，切出来的顶点：三个相邻的面交在一点，别的面都没把它切掉。 */
        private fun cut(normals: List<Vec3>): List<Vec3> = buildList {
            for (i in normals.indices) {
                val a = normals[i]
                val near = (i + 1 until normals.size).filter { (normals[it] dot a) > NEAR }
                for (j in near) for (k in near) {
                    val b = normals[j]
                    val c = normals[k]
                    if (k <= j || (b dot c) < NEAR) continue
                    val at = ((b cross c) + (c cross a) + (a cross b)) * (1 / (a dot (b cross c)))
                    if (normals.none { (it dot at) > 1 + EPSILON }) add(at)
                }
            }
        }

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
                SolidShape.D100 -> cut(HUNDRED)
                SolidShape.D20 -> signs.flatMap { a ->
                    signs.flatMap { b ->
                        listOf(Vec3(0f, a, b * golden), Vec3(a, b * golden, 0f), Vec3(b * golden, 0f, a))
                    }
                }
            }
        }
    }
}
