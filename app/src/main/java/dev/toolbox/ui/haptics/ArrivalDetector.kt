package dev.toolbox.ui.haptics

import kotlin.math.abs
import kotlin.math.sign

/**
 * 「到位」检测：读数进入目标附近的那一刻报一次，带回差、最小间隔和触感后的屏蔽期。纯 Kotlin，有单元测试。
 *
 * - **回差**：进入的判定（[update] 的 `inside`）比离开的判定（`beyondExit`）窄。报过一次之后，
 *   读数要先走到离开阈值以外（重新「上膛」），再回来才会再报；在两个阈值之间抖动不会连发。
 * - **一开始不上膛**：页面打开时读数已经在目标上（手机平放着打开水平仪）不报，免得一打开就振一下。
 *   第一次走到离开阈值以外以后才开始工作。没有读数（`inside`、`beyondExit` 都为 false）不上膛。
 * - **屏蔽期**（[holdoffNanos]）：报出以后这段时间里的读数不能让它重新上膛。触感本身会让加速度计、磁力计抖一下，
 *   这一下哪怕越过了离开阈值也不算离开，不会「离开 → 再进入 → 再振」地循环。
 * - **最小间隔**（[minIntervalNanos]）：两次报出至少隔这么久。间隔没到时回到目标上，这一次直接作废（不上膛），
 *   不会等间隔到了再补一下，触感总是和「进入」的那一刻对得上。
 *
 * @param crossWindow 只用于 [update] 的带符号偏差：上一次和这一次的偏差正负号相反、绝对值都小于它，
 *   就算「穿过了目标」（拖得快、转得快时一帧跳过了很窄的进入区间）。0 表示不判断穿过。
 */
class ArrivalDetector(
    private val minIntervalNanos: Long = SENSOR_MIN_INTERVAL_NANOS,
    private val holdoffNanos: Long = SENSOR_HOLDOFF_NANOS,
    private val crossWindow: Float = 0f,
) {
    private var armed = false
    private var fired = false
    private var lastFiredNanos = 0L
    private var previousOffset: Float? = null

    /**
     * 喂一次读数的判定结果，返回这一刻要不要出「到位」触感。
     *
     * @param inside 在目标上（和页面的视觉强调用同一个判定）。
     * @param beyondExit 离开得够远（离开阈值以外，或者超出量程）。和 [inside] 不会同时为 true。
     */
    fun update(inside: Boolean, beyondExit: Boolean, nowNanos: Long): Boolean {
        val sinceFired = nowNanos - lastFiredNanos
        if (beyondExit) {
            if (!fired || sinceFired >= holdoffNanos) armed = true
            return false
        }
        if (!inside || !armed) return false
        armed = false
        if (fired && sinceFired < minIntervalNanos) return false
        fired = true
        lastFiredNanos = nowNanos
        return true
    }

    /**
     * 按带符号的偏差判定：|偏差| < [enter] 算在目标上，≥ [exit] 算离开；偏差为 null（没有读数）两者都不算。
     * [crossWindow] > 0 时一帧里穿过目标也算在目标上。
     */
    fun update(offset: Float?, enter: Float, exit: Float, nowNanos: Long): Boolean {
        require(enter < exit) { "进入阈值要比离开阈值窄" }
        val previous = previousOffset
        previousOffset = offset
        if (offset == null || !offset.isFinite()) return update(inside = false, beyondExit = false, nowNanos = nowNanos)
        val crossed = crossWindow > 0f && previous != null && previous.isFinite() &&
            previous.sign * offset.sign < 0f && abs(previous) < crossWindow && abs(offset) < crossWindow
        val inside = abs(offset) < enter || crossed
        val beyond = !inside && abs(offset) >= exit
        return update(inside, beyond, nowNanos)
    }

    companion object {
        /** 读数驱动的「到位」（水平仪、指南针）：两次至少隔 1.5 秒。 */
        const val SENSOR_MIN_INTERVAL_NANOS = 1_500_000_000L

        /** 读数驱动的「到位」：报出后 0.4 秒里的读数不能重新上膛（马达振动的余波、平滑器追上来的时间）。 */
        const val SENSOR_HOLDOFF_NANOS = 400_000_000L

        /** 手拖动的「到位」（量角器）：两次至少隔 0.3 秒，没有马达干扰，不要屏蔽期。 */
        const val DRAG_MIN_INTERVAL_NANOS = 300_000_000L
    }
}
