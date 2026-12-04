package dev.toolbox.core.measure

import kotlin.math.abs
import kotlin.math.round

/**
 * 显示的最后一位不在两个数之间来回跳：新值离当前显示的值超过 [margin] 个 [step] 才换（默认 0.75 步，即越过取整边界
 * 再多 0.25 步）。平滑后的值仍然缓慢走动，显示跟着走，只是边界附近不闪。不是线程安全的。
 *
 * @param step 显示的最后一位代表多少，如一位小数的度数是 0.1。
 * @param period 周期量（角度）的周期；差值沿最短路径算，显示值归一化到 [0, period)。
 */
class DisplayHysteresis(
    private val step: Float,
    private val margin: Float = 0.75f,
    private val period: Float? = null,
) {
    init {
        require(step > 0f) { "步长必须为正" }
        require(margin >= 0.5f) { "余量小于半步就会有取不到的值" }
    }

    private var shown: Float = Float.NaN

    /** 这次该显示的值（已经按 [step] 取整）。非有限值原样返回，不影响之后的判断。 */
    fun apply(value: Float): Float {
        if (!value.isFinite()) return value
        val s = shown
        if (s.isNaN() || abs(difference(value, s)) >= step * margin) {
            shown = normalize(round(value / step) * step)
        }
        return shown
    }

    fun reset() {
        shown = Float.NaN
    }

    private fun difference(a: Float, b: Float): Float {
        val p = period ?: return a - b
        var d = (a - b) % p
        if (d > p / 2) d -= p
        if (d <= -p / 2) d += p
        return d
    }

    private fun normalize(v: Float): Float {
        val p = period ?: return v
        var r = v % p
        if (r < 0f) r += p
        return if (r >= p) 0f else r
    }
}
