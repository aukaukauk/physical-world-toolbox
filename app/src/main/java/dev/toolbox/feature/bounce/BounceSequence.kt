package dev.toolbox.feature.bounce

import kotlin.math.min

/** [BounceSequence] 收下一个事件之后的结论。 */
sealed interface BounceStep {
    /** 还在数。 */
    data object Continue : BounceStep

    /**
     * 数完了。[times] 是用上的落地时刻（至少两个，升序）；[truncated] 表示后面还有落地，但间隔没有继续变短，没用上。
     * 数完后序列已经清空。
     */
    class Finished(val times: DoubleArray, val truncated: Boolean) : BounceStep

    /** 只有一声，过了 [BounceSequence.MAX_FLIGHT_SECONDS] 还没有第二声。序列已经清空。 */
    data object Single : BounceStep
}

/**
 * 落地序列的取舍和结束判断：按时间顺序喂落地时刻（[onImpact]）和当前时刻（[onTime]），不碰音频。
 *
 * 球自己弹到停时，相邻两段空中时间之比就是恢复系数，一定小于 1，所以：
 * - 新的一段比上一段短得太多（比值低于 [MIN_RATIO]）：一次落地被触发了两回，这一声不要。
 *   只有两个时刻时第一段还没对上过节奏：这一声离上一声已经超过 [RETRIGGER_SECONDS]，不会是二次触发，
 *   是第一声不属于这次弹跳（松手前碰到了东西），丢掉第一声、拿后两声重新开头。
 * - 新的一段短于 [MIN_FLIGHT_SECONDS]：球已经在地上颤了，到此为止（不含这一声）。
 * - 新的一段没有变短（比值高于 [MAX_RATIO]）：只有两个时刻时，多半第一声是别的响声，丢掉它、拿后两声重新开头；
 *   但比值超过 [MAX_LEADING_RATIO] 时，是第二声离第一声太近（第一次落地触发了两回），丢的是第二声。
 *   已经有三个以上时，是漏听了一次或混进了别的响声，到此为止，标记截短。
 * - 上一次落地后过了「上一段 + [END_MARGIN_SECONDS]」还没有新的一声：下一段一定比上一段短，不会再来了，数完。
 *   只有两个时刻时第一段还没验证过，要多等一会儿，让上面两条纠正的规则轮得到：第二声离第一声不到 [RETRIGGER_SECONDS]
 *   （可能是二次触发，真正的第二次落地最晚 [MAX_FLIGHT_SECONDS] 才来）时等满 [MAX_FLIGHT_SECONDS]；
 *   否则等到「上一段 × [MAX_LEADING_RATIO]」（第一声是松手声时，下一段是上一段的 2e 倍，不到 2 倍）。
 *
 * 有状态、不是线程安全的。
 */
class BounceSequence {
    private val times = DoubleArray(MAX_IMPACTS)
    private var count = 0

    /** 已经记下的落地次数。 */
    val size: Int get() = count

    /** 已经记下的落地时刻（新数组）。 */
    fun times(): DoubleArray = times.copyOf(count)

    fun reset() {
        count = 0
    }

    /** 收下一声落地（秒）。 */
    fun onImpact(t: Double): BounceStep {
        if (count == 0) {
            times[count++] = t
            return BounceStep.Continue
        }
        val last = times[count - 1]
        val flight = t - last
        if (flight <= 0.0) return BounceStep.Continue
        if (count == 1) {
            when {
                flight < MIN_FLIGHT_SECONDS -> Unit
                // 隔得太久，前一声不是同一次弹跳：拿这一声重新开头
                flight > MAX_FLIGHT_SECONDS -> times[0] = t
                else -> times[count++] = t
            }
            return BounceStep.Continue
        }
        val prev = last - times[count - 2]
        val ratio = flight / prev
        // 先看比值：一次落地触发两回时，第二回离第一回很近，不能因为它短于下限就把整次测量结束掉
        if (ratio < MIN_RATIO) {
            // 只有两个时刻时，上一段可能是从一声杂音量起的：这一声来得够晚，不是二次触发，丢的是第一声
            if (count == 2 && flight >= RETRIGGER_SECONDS) {
                times[0] = times[1]
                times[1] = t
            }
            return BounceStep.Continue
        }
        if (flight < MIN_FLIGHT_SECONDS) return finish(truncated = false)
        if (ratio <= MAX_RATIO) {
            times[count++] = t
            return if (count >= MAX_IMPACTS) finish(truncated = false) else BounceStep.Continue
        }
        if (count == 2) {
            when {
                flight > MAX_FLIGHT_SECONDS -> {
                    times[0] = t
                    count = 1
                }
                // 比值大到连松手声也解释不了：中间那一声是第一次落地的二次触发，丢它，留第一声
                ratio > MAX_LEADING_RATIO -> {
                    if (t - times[0] > MAX_FLIGHT_SECONDS) {
                        times[0] = t
                        count = 1
                    } else {
                        times[1] = t
                    }
                }
                else -> {
                    times[0] = times[1]
                    times[1] = t
                }
            }
            return BounceStep.Continue
        }
        return finish(truncated = true)
    }

    /** 时间走到 [now]（秒）：看是不是该结束了。 */
    fun onTime(now: Double): BounceStep {
        if (count == 0) return BounceStep.Continue
        val last = times[count - 1]
        if (count == 1) {
            if (now - last > MAX_FLIGHT_SECONDS) {
                reset()
                return BounceStep.Single
            }
            return BounceStep.Continue
        }
        val prev = last - times[count - 2]
        val wait = if (count == 2) leadingWait(prev) else prev + END_MARGIN_SECONDS
        return if (now - last > wait) finish(truncated = false) else BounceStep.Continue
    }

    /** 只有两个时刻时，第二声之后等多久还没有新的一声才数完（上一段是 [prev]）。 */
    private fun leadingWait(prev: Double): Double =
        if (prev < RETRIGGER_SECONDS) {
            MAX_FLIGHT_SECONDS
        } else {
            min(MAX_FLIGHT_SECONDS, prev * MAX_LEADING_RATIO)
        }

    private fun finish(truncated: Boolean): BounceStep {
        val out = times.copyOf(count)
        reset()
        return BounceStep.Finished(out, truncated)
    }

    companion object {
        /** 最短的一段空中时间：弹起约 3 mm。再短时起点误差占比太大，房间的余音里也分不开。 */
        const val MIN_FLIGHT_SECONDS = 0.05

        /** 最长的一段空中时间：弹起约 7.7 m。 */
        const val MAX_FLIGHT_SECONDS = 2.5

        /** 相邻两段的比值低于它，新的一声当作同一次落地触发了两回。 */
        const val MIN_RATIO = 0.30

        /** 一次落地触发两回时，第二回最晚在第一回之后这么久；再晚的一声不当作二次触发。 */
        const val RETRIGGER_SECONDS = 0.2

        /** 相邻两段的比值高于它，算间隔没有变短。留给很弹的球和时刻误差。 */
        const val MAX_RATIO = 0.99

        /**
         * 只有两个时刻、新的一段没有变短时，比值高于它就丢中间那一声，否则丢第一声。
         * 第一声是松手的声音时，比值是「第一次弹起的空中时间 ÷ 下落时间」= 2e，不到 2；超过 2 只能是中间那声来得太早。
         */
        const val MAX_LEADING_RATIO = 2.0

        /** 上一次落地后过了「上一段 + 这么久」还没有新的一声，就数完了。 */
        const val END_MARGIN_SECONDS = 0.10

        /** 最多数这么多次落地：e = 0.9 的弹力球从 1 m 落下，弹到 0.05 s 大约 26 段。 */
        const val MAX_IMPACTS = 40
    }
}
