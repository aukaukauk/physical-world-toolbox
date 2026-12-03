package dev.toolbox.core.measure

/**
 * 角度在 0° / 360° 交界处的处理，单位度。纯函数，不依赖 Android。
 *
 * 表盘动画的写法：动画的目标值不要直接用 0–360 的方向角，而用 [unwrap] 得到的连续角度，
 * 这样从 359° 到 1° 是转 2°，而不是倒转 358°。
 */
object AngleMath {

    /** 归一化到 [0, 360)。 */
    fun normalize(degrees: Float): Float {
        var d = degrees % 360f
        if (d < 0f) d += 360f
        // -1e-6 % 360 + 360 在浮点下会得到 360.0
        return if (d >= 360f) 0f else d
    }

    /** 从 [from] 转到 [to] 的最短有符号角度，范围 (-180, 180]，顺时针为正。 */
    fun difference(from: Float, to: Float): Float {
        var d = (to - from) % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    /** 沿最短路径在两个角度之间插值，[fraction] 0 → [from]，1 → [to]。结果归一化到 [0, 360)。 */
    fun lerp(from: Float, to: Float, fraction: Float): Float =
        normalize(from + difference(from, to) * fraction)

    /**
     * 把新的方向角展开成和上一个连续角度最接近的值：`unwrap(359, 1) = 361`，`unwrap(361, 358) = 358`。
     * [previous] 可以是任意展开过的连续角度；[next] 是任意角度（不必归一化）。
     */
    fun unwrap(previous: Float, next: Float): Float = previous + difference(previous, next)
}
