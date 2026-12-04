package dev.toolbox.feature.altitude

import kotlin.math.abs

/**
 * 数楼层：相对起点的高度（米）按每层 [floorHeightMeters] 折成整数层，带回差。
 *
 * 只有高度越过「当前层 ± 半层」再多 [hysteresisMeters] 时才换层，所以停在两层中间（比如楼梯平台上）、
 * 或者气压计噪声来回抖时数字不跳。一次变化很大（电梯一下走了几层）时直接跳到对应的层数。
 *
 * 层高是估计值：住宅约 2.8–3 m，办公楼、商场 3.5–4.5 m，所以楼层数只是参考。纯计算，单元测试覆盖。
 */
class FloorCounter(
    val floorHeightMeters: Double = DEFAULT_FLOOR_HEIGHT,
    val hysteresisMeters: Double = DEFAULT_HYSTERESIS,
) {
    init {
        require(floorHeightMeters > 0.0) { "层高必须为正" }
        require(hysteresisMeters >= 0.0 && hysteresisMeters < floorHeightMeters / 2) { "回差要小于半层" }
    }

    /** 当前的楼层变化（相对起点，向上为正）。 */
    var floors: Int = 0
        private set

    /** 输入相对起点的高度，返回楼层变化。非有限值不改变结果。 */
    fun update(relativeMeters: Double): Int {
        if (!relativeMeters.isFinite()) return floors
        val center = floors * floorHeightMeters
        val threshold = floorHeightMeters / 2 + hysteresisMeters
        if (abs(relativeMeters - center) > threshold) {
            // 越过了回差带：按离哪一层最近定层数（一次可以跳好几层）
            floors = Math.round(relativeMeters / floorHeightMeters).toInt()
        }
        return floors
    }

    fun reset() {
        floors = 0
    }

    companion object {
        const val DEFAULT_FLOOR_HEIGHT = 3.0
        const val DEFAULT_HYSTERESIS = 0.4
    }
}
