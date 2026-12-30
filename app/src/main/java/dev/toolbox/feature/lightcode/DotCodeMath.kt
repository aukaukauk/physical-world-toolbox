package dev.toolbox.feature.lightcode

import kotlin.math.abs
import kotlin.math.hypot

/** 码坐标 → 画面像素的透视关系。 */
class Homography private constructor(private val h: DoubleArray) {

    fun map(u: Float, v: Float, out: FloatArray) {
        val w = h[6] * u + h[7] * v + 1
        out[0] = ((h[0] * u + h[1] * v + h[2]) / w).toFloat()
        out[1] = ((h[3] * u + h[4] * v + h[5]) / w).toFloat()
    }

    /** 码中心处相邻两点隔多少像素。 */
    fun pitch(): Float {
        val a = FloatArray(2)
        val b = FloatArray(2)
        map(-0.5f, -0.5f, a)
        map(0.5f, 0.5f, b)
        return hypot(b[0] - a[0], b[1] - a[1]) / 1.4142f
    }

    companion object {
        /** 用前 [n] 对点（x、y 交替排；[use] 为 null 时全用）拟合；点不够或退化时返回 null。 */
        fun fit(from: FloatArray, to: FloatArray, use: BooleanArray?, n: Int): Homography? {
            var mx = 0.0
            var my = 0.0
            var count = 0
            for (i in 0 until n) if (use == null || use[i]) {
                mx += to[2 * i]
                my += to[2 * i + 1]
                count++
            }
            if (count < 4) return null
            mx /= count
            my /= count
            // 两边都缩到 1 上下，方程才不病态
            val s = 1.0 / 36
            val t = 1.0 / 400
            val fit = LeastSquares(8, 1)
            val row = DoubleArray(8)
            val value = FloatArray(1)
            for (i in 0 until n) if (use == null || use[i]) {
                val u = from[2 * i] * s
                val v = from[2 * i + 1] * s
                for (axis in 0..1) {
                    val z = (to[2 * i + axis] - (if (axis == 0) mx else my)) * t
                    row.fill(0.0)
                    row[3 * axis] = u
                    row[3 * axis + 1] = v
                    row[3 * axis + 2] = 1.0
                    row[6] = -u * z
                    row[7] = -v * z
                    value[0] = z.toFloat()
                    fit.add(row, value, 0)
                }
            }
            val x = fit.solve() ?: return null
            val g = x[6] * s
            val k = x[7] * s
            return Homography(
                doubleArrayOf(
                    x[0] * s / t + mx * g, x[1] * s / t + mx * k, x[2] / t + mx,
                    x[3] * s / t + my * g, x[4] * s / t + my * k, x[5] / t + my,
                    g, k,
                ),
            )
        }
    }
}

/** 最小二乘：[n] 个未知数，同一组系数对应 [outputs] 列观测值。 */
internal class LeastSquares(private val n: Int, private val outputs: Int) {
    private val ata = DoubleArray(n * n)
    private val atb = DoubleArray(n * outputs)
    private val square = DoubleArray(outputs)
    private var rows = 0

    fun add(row: DoubleArray, values: FloatArray, at: Int) {
        for (i in 0 until n) {
            if (row[i] == 0.0) continue
            // AᵀA 对称，逐行累加时只算上三角。每一项的求和顺序不变。
            for (j in i until n) ata[i * n + j] += row[i] * row[j]
            for (k in 0 until outputs) atb[i * outputs + k] += row[i] * values[at + k]
        }
        for (k in 0 until outputs) square[k] += values[at + k].toDouble() * values[at + k]
        rows++
    }

    /** 解按「未知数 × 列」排；方程退化时返回 null。 */
    fun solve(): DoubleArray? {
        val a = ata.copyOf()
        for (i in 1 until n) for (j in 0 until i) a[i * n + j] = a[j * n + i]
        val b = atb.copyOf()
        for (c in 0 until n) {
            var p = c
            for (r in c + 1 until n) if (abs(a[r * n + c]) > abs(a[p * n + c])) p = r
            if (!(abs(a[p * n + c]) >= 1e-9)) return null
            if (p != c) {
                for (j in 0 until n) a[c * n + j] = a[p * n + j].also { a[p * n + j] = a[c * n + j] }
                for (k in 0 until outputs) b[c * outputs + k] = b[p * outputs + k].also { b[p * outputs + k] = b[c * outputs + k] }
            }
            for (r in 0 until n) {
                if (r == c) continue
                val m = a[r * n + c] / a[c * n + c]
                if (m == 0.0) continue
                for (j in c until n) a[r * n + j] -= m * a[c * n + j]
                for (k in 0 until outputs) b[r * outputs + k] -= m * b[c * outputs + k]
            }
        }
        for (c in 0 until n) for (k in 0 until outputs) b[c * outputs + k] /= a[c * n + c]
        return b
    }

    /** 第 [k] 列的残差均方。 */
    fun residual(x: DoubleArray, k: Int): Double {
        var s = square[k]
        for (i in 0 until n) s -= x[i * outputs + k] * atb[i * outputs + k]
        return maxOf(0.0, s) / maxOf(1, rows)
    }
}
