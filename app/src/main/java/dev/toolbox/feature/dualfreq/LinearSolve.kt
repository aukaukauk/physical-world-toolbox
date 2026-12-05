package dev.toolbox.feature.dualfreq

import kotlin.math.abs

/*
 * 小方阵的线性方程组和最小二乘。未知数最多五个，直接用列主元高斯消元，不引入矩阵库。
 */

/**
 * 解 a · x = b（a 是 n × n）。列主元高斯消元；消元中任一主元的绝对值小于 [minPivot] 时认为奇异，返回 null。
 * 不改动传入的数组。
 */
internal fun solve(a: Array<DoubleArray>, b: DoubleArray, minPivot: Double = 1e-12): DoubleArray? {
    val n = b.size
    require(a.size == n && a.all { it.size == n }) { "a 必须是 $n × $n" }
    val m = Array(n) { a[it].copyOf() }
    val v = b.copyOf()
    for (col in 0 until n) {
        var pivot = col
        for (row in col + 1 until n) if (abs(m[row][col]) > abs(m[pivot][col])) pivot = row
        if (!(abs(m[pivot][col]) >= minPivot)) return null
        if (pivot != col) {
            val t = m[pivot]; m[pivot] = m[col]; m[col] = t
            val tv = v[pivot]; v[pivot] = v[col]; v[col] = tv
        }
        for (row in col + 1 until n) {
            val f = m[row][col] / m[col][col]
            if (f == 0.0) continue
            for (k in col until n) m[row][k] -= f * m[col][k]
            v[row] -= f * v[col]
        }
    }
    val x = DoubleArray(n)
    for (row in n - 1 downTo 0) {
        var s = v[row]
        for (k in row + 1 until n) s -= m[row][k] * x[k]
        x[row] = s / m[row][row]
    }
    return if (x.all { it.isFinite() }) x else null
}

/**
 * 超定方程组 h · x ≈ y 的最小二乘解：解法方程 (hᵀh) x = hᵀy。h 的每一行是一个方程。
 * 方程比未知数少或法方程奇异（主元小于 [minPivot]）时返回 null。
 */
internal fun leastSquares(h: List<DoubleArray>, y: DoubleArray, minPivot: Double = 1e-12): DoubleArray? {
    require(h.size == y.size) { "方程数和观测数不一致" }
    if (h.isEmpty()) return null
    val n = h[0].size
    if (h.size < n) return null
    val normal = Array(n) { DoubleArray(n) }
    val rhs = DoubleArray(n)
    for ((r, row) in h.withIndex()) {
        for (i in 0 until n) {
            rhs[i] += row[i] * y[r]
            for (j in 0 until n) normal[i][j] += row[i] * row[j]
        }
    }
    return solve(normal, rhs, minPivot)
}
