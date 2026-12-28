package dev.toolbox.feature.dice

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 骰子栏里的小图标：每种骰子一个简单的平面形状。
 *
 * 大小按面积统一，不按宽高：同样宽的三角形和方块，三角形看着会小一大圈。
 */
internal object DockShape {
    /** 三角形尖角伸得远，面积一样时看着反而更大，收一点。 */
    private const val TRIANGLE_SIDE = 0.95f

    /**
     * [kind] 的各个角，以图标正中为原点，y 向下。
     *
     * @param side 面积和边长这么大的方块相同。
     * @param round 圆角半径。返回的角已经往里收了这么多，画的时候再描一圈 2 × [round] 宽的圆角边补回来。
     */
    fun corners(kind: DieKind, side: Float, round: Float): List<Pair<Float, Float>> {
        val raw = outline(kind)
        val k = side * (if (kind == DieKind.D4) TRIANGLE_SIDE else 1f) / sqrt(area(raw))
        val inner = edges(raw).minOf { (a, b) -> cross(a, b) / hypot(b.first - a.first, b.second - a.second) } * k
        val shrink = k * (1 - round / inner)
        // 三角形和五边形的重心不在上下正中，挪过去
        val middle = (raw.minOf { it.second } + raw.maxOf { it.second }) / 2 * k
        return raw.map { (x, y) -> x * shrink to y * shrink - middle }
    }

    private fun outline(kind: DieKind): List<Pair<Float, Float>> = when (kind) {
        DieKind.D4 -> regular(3)
        DieKind.D6 -> listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to 1f)
        DieKind.D8 -> listOf(0f to -1.12f, 0.95f to 0f, 0f to 1.12f, -0.95f to 0f)
        DieKind.D10 -> listOf(0f to -1.05f, 1f to -0.22f, 1f to 0.22f, 0f to 1.05f, -1f to 0.22f, -1f to -0.22f)
        DieKind.D12 -> regular(5)
        DieKind.D20 -> regular(6)
        // 一百个面看着就是圆的
        DieKind.D100 -> regular(36)
    }

    /** 正 [n] 边形，尖朝上。 */
    private fun regular(n: Int) = List(n) { i ->
        val a = -PI / 2 + 2 * PI * i / n
        cos(a).toFloat() to sin(a).toFloat()
    }

    private fun edges(points: List<Pair<Float, Float>>) = points.indices.map { points[it] to points[(it + 1) % points.size] }

    private fun cross(a: Pair<Float, Float>, b: Pair<Float, Float>) = a.first * b.second - b.first * a.second

    fun area(points: List<Pair<Float, Float>>): Float = abs(edges(points).map { (a, b) -> cross(a, b) }.sum()) / 2
}
