package dev.toolbox.feature.hid

import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * 光标位移的换算：手指在触摸板上的位移换成鼠标计数，以及把小数累加成整数计数。
 * 纯函数，单元测试覆盖。系数都没在真机上调过，写成常量好改。
 */

/** 一步光标位移（鼠标计数，向右、向下为正）。 */
data class PointerDelta(val dx: Float, val dy: Float) {
    companion object {
        val ZERO = PointerDelta(0f, 0f)
    }
}

/** 灵敏度三档：手指走 1 dp 是多少计数。 */
enum class PointerSpeed(val touchCountsPerDp: Float) {
    SLOW(1.0f),
    MEDIUM(1.6f),
    FAST(2.6f),
}

/** 触摸板的一步：手指位移（dp）乘灵敏度。 */
fun touchpadStep(dxDp: Float, dyDp: Float, countsPerDp: Float): PointerDelta =
    PointerDelta(dxDp * countsPerDp, dyDp * countsPerDp)

/**
 * 把小数位移累加成整数计数：每次取整数部分发出、余数留着下次；一次超出 ±127 的部分丢掉（余数也清掉，免得之后一直追）。
 * 只在一个线程上用。
 */
class PointerAccumulator {
    private val x = Axis()
    private val y = Axis()

    fun reset() {
        x.rest = 0f
        y.rest = 0f
    }

    /** 加上这一步，返回这次要发的整数计数（dx, dy）。 */
    fun add(delta: PointerDelta): Pair<Int, Int> = x.take(delta.dx) to y.take(delta.dy)

    // 余数直接留在对应的轴里，避免每个输入事件为两轴分别装箱和拆箱。
    private class Axis {
        var rest = 0f

        fun take(step: Float): Int {
            val total = rest + step
            if (!total.isFinite() || abs(total) > MOUSE_AXIS_LIMIT) {
                rest = 0f
                if (!total.isFinite()) return 0
                return if (total > 0) MOUSE_AXIS_LIMIT else -MOUSE_AXIS_LIMIT
            }
            // 向零取整，余数和位移同号。浮点误差导致差一点才满一个计数时按最接近的整数取。
            val whole = total.toInt()
            val next = if (abs(total - whole) > 1f - ROUNDING_SLACK) total.roundToInt() else whole
            rest = total - next
            return next
        }
    }

    private companion object {
        const val ROUNDING_SLACK = 1e-4f
    }
}
