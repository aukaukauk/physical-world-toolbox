package dev.toolbox.feature.bounce

import kotlin.math.abs
import kotlin.math.ln

/** [BounceSequence] 收下一个事件之后的结论。 */
sealed interface BounceStep {
    /** 还在数。 */
    data object Continue : BounceStep

    /**
     * 数完了。[times] 是用上的落地时刻（至少两个，升序）；[truncated] 表示后面还有落地，但没用上
     * （间隔没有继续变短，或者和挑出来的那组对不上）。数完后序列已经清空。
     */
    class Finished(val times: DoubleArray, val truncated: Boolean) : BounceStep

    /** 只有一声（或者几声凑不出一段像样的空中时间），过了 [BounceSequence.MAX_FLIGHT_SECONDS] 还没有下文。序列已经清空。 */
    data object Single : BounceStep
}

/**
 * 落地序列的取舍和结束判断：按时间顺序喂落地时刻（[onImpact]）和当前时刻（[onTime]），不碰音频。
 *
 * 球自己弹到停时，相邻两段空中时间之比就是恢复系数，一定小于 1，并且前后几段的比值差不多。
 *
 * **开头还没对上节奏时**，哪一声是真的落地说不准：第一声可能是松手、下落途中碰响的，第一次落地后可能紧跟着二次触发，
 * 第二次落地后也可能混进一声。所以每一声都先留着（最多 [MAX_PENDING] 声），不急着定丢哪一声：
 * - 每来一声，在留着的声音里找以它结尾的 [LOCK_IMPACTS] 次落地：每段空中时间都在 [MIN_FLIGHT_SECONDS]..[MAX_FLIGHT_SECONDS]，
 *   比值都在 [MIN_RATIO]..[MAX_RATIO]，并且最大和最小的比值相差不到 [MATCH_TOLERANCE]。有就取比值最整齐的那组，
 *   开头算对上了；再往前看留着的声音里还有没有能接在前面的（比值在范围内，取和后面最接近的），一直接到接不上。
 *   接上的那一声和后面差多少，交给 [BounceMath.analyze] 判断要不要去掉。
 *   只看四次落地（两个比值）不够：第二、三次落地之间混进的一声，有时恰好和前后凑出两个差不多的比值。
 * - 还没对上时，最后一声之后要等满 [MAX_FLIGHT_SECONDS] 才数完：留着的声音里哪一声是真落地还说不准，
 *   比如第一声是下落途中的响声，真正的下一次落地会比「上一段」晚得多。数完时按 [pick] 从留着的声音里挑一组；
 *   一组也凑不出来就是只有一声。
 * - 挑出来的那组有三次以上落地、新的一声离它的最后一次不到 [MIN_FLIGHT_SECONDS]、比值又不低于 [MIN_RATIO]：
 *   球已经在地上颤了，到此为止（不含这一声）。
 *
 * **对上节奏之后**，按上一段判断新的一声：
 * - 比值低于 [MIN_RATIO]：一次落地触发了两回，这一声不要。
 * - 新的一段短于 [MIN_FLIGHT_SECONDS]：球已经在地上颤了，到此为止（不含这一声）。
 * - 比值高于 [MAX_RATIO]：漏听了一次或混进了别的响声，到此为止，标记截短。
 * - 上一次落地后过了「上一段 + [END_MARGIN_SECONDS]」还没有新的一声：下一段一定比上一段短，不会再来了，数完。
 *
 * 有状态、不是线程安全的。
 */
class BounceSequence {
    /** 对上节奏之后是用上的落地；之前是从留着的声音里眼下挑出来的一组。 */
    private val times = DoubleArray(MAX_IMPACTS)
    private var count = 0

    /** 开头已经对上节奏。 */
    private var locked = false

    /** 还没对上节奏时留着的每一声。 */
    private val pending = DoubleArray(MAX_PENDING)
    private var pendingCount = 0

    /** [times] 里眼下这一组在 [pending] 里的下标（没对上节奏时有效）。 */
    private val picked = IntArray(MAX_PENDING)

    // 找对上节奏的组合用的工作数组
    private val chain = IntArray(MAX_PENDING)
    private val lockBest = IntArray(LOCK_IMPACTS)
    private var lockSpread = 0.0
    private var lockFound = false

    // 挑组合用的工作数组
    private val trial = IntArray(MAX_PENDING)
    private val best = IntArray(MAX_PENDING)
    private var bestLength = 0
    private var bestSteady = false
    private var bestSpread = 0.0
    private var bestSuspects = 0
    private var bestSkips = 0

    /** 已经记下的落地次数（没对上节奏时是眼下挑出来的那组的次数）。 */
    val size: Int get() = count

    /** 已经记下的落地时刻（新数组）。 */
    fun times(): DoubleArray = times.copyOf(count)

    fun reset() {
        count = 0
        pendingCount = 0
        locked = false
    }

    /** 收下一声落地（秒）。 */
    fun onImpact(t: Double): BounceStep = if (locked) follow(t) else collect(t)

    /** 时间走到 [now]（秒）：看是不是该结束了。 */
    fun onTime(now: Double): BounceStep {
        if (locked) {
            val last = times[count - 1]
            val prev = last - times[count - 2]
            return if (now - last > prev + END_MARGIN_SECONDS) finish(truncated = false) else BounceStep.Continue
        }
        if (pendingCount == 0 || now - pending[pendingCount - 1] <= MAX_FLIGHT_SECONDS) return BounceStep.Continue
        if (count < 2) {
            reset()
            return BounceStep.Single
        }
        return finish(truncated = leftOver())
    }

    /** 对上节奏之后：按上一段判断这一声。 */
    private fun follow(t: Double): BounceStep {
        val last = times[count - 1]
        val flight = t - last
        if (flight <= 0.0) return BounceStep.Continue
        val ratio = flight / (last - times[count - 2])
        // 先看比值：一次落地触发两回时，第二回离第一回很近，不能因为它短于下限就把整次测量结束掉
        if (ratio < MIN_RATIO) return BounceStep.Continue
        if (flight < MIN_FLIGHT_SECONDS) return finish(truncated = false)
        if (ratio <= MAX_RATIO) {
            times[count++] = t
            return if (count >= MAX_IMPACTS) finish(truncated = false) else BounceStep.Continue
        }
        return finish(truncated = true)
    }

    /** 还没对上节奏：留下这一声，看能不能对上；对不上就重新挑一组。 */
    private fun collect(t: Double): BounceStep {
        if (pendingCount > 0) {
            val last = pending[pendingCount - 1]
            if (t <= last) return BounceStep.Continue
            // 隔得太久，留着的声音都接不上这一声：拿这一声重新开头
            if (t - last > MAX_FLIGHT_SECONDS) {
                pendingCount = 0
                count = 0
            }
        }
        if (count >= 3) {
            val end = times[count - 1]
            val flight = t - end
            if (flight < MIN_FLIGHT_SECONDS && flight / (end - times[count - 2]) >= MIN_RATIO) return finish(truncated = false)
        }
        if (pendingCount == MAX_PENDING) {
            pending.copyInto(pending, 0, 1, MAX_PENDING)
            pendingCount--
        }
        pending[pendingCount++] = t
        if (lock()) return BounceStep.Continue
        pick()
        return BounceStep.Continue
    }

    /**
     * 找以最新一声结尾、比值都对得上的 [LOCK_IMPACTS] 次落地，再往前接；找到了就把它定为用上的落地，返回 true。
     */
    private fun lock(): Boolean {
        if (pendingCount < LOCK_IMPACTS) return false
        chain[0] = pendingCount - 1
        lockFound = false
        searchBack(1)
        if (!lockFound) return false

        // 往前接：每次取接上之后比值和后面最接近的那一声
        lockBest.copyInto(trial)
        var head = LOCK_IMPACTS
        var first = trial[head - 1]
        var second = trial[head - 2]
        var ratio = (pending[trial[head - 3]] - pending[second]) / (pending[second] - pending[first])
        while (true) {
            var next = -1
            var nextRatio = 0.0
            var nextScore = Double.MAX_VALUE
            for (x in 0 until first) {
                val flight = pending[first] - pending[x]
                if (!isFlight(flight)) continue
                val r = (pending[second] - pending[first]) / flight
                if (!isRatio(r)) continue
                val score = abs(ln(r / ratio))
                if (score < nextScore) {
                    nextScore = score
                    next = x
                    nextRatio = r
                }
            }
            if (next < 0) break
            trial[head++] = next
            second = first
            first = next
            ratio = nextRatio
        }
        count = head
        for (i in 0 until head) times[i] = pending[trial[head - 1 - i]]
        locked = true
        pendingCount = 0
        return true
    }

    /**
     * 倒着找：[chain] 的前 [length] 个（从最新一声往前）已经定了，再往前接一声。凑够 [LOCK_IMPACTS] 个时，
     * 最大和最小的比值相差不到 [MATCH_TOLERANCE] 的，留下相差最小的那组。
     */
    private fun searchBack(length: Int) {
        if (length == LOCK_IMPACTS) {
            val spread = spread(chain, length, reversed = true)
            if (spread <= ln(1 + MATCH_TOLERANCE) && (!lockFound || spread < lockSpread)) {
                chain.copyInto(lockBest, 0, 0, length)
                lockSpread = spread
                lockFound = true
            }
            return
        }
        val later = chain[length - 1]
        for (x in later - 1 downTo LOCK_IMPACTS - 1 - length) {
            val flight = pending[later] - pending[x]
            if (flight < MIN_FLIGHT_SECONDS) continue
            // 再往前只会更长
            if (flight > MAX_FLIGHT_SECONDS) break
            if (length >= 2 && !isRatio((pending[chain[length - 2]] - pending[later]) / flight)) continue
            chain[length] = x
            searchBack(length + 1)
        }
    }

    /**
     * [indices] 前 [length] 个下标对应的落地（[reversed] 时从晚到早放）里，最大和最小的比值之比取对数。
     * 至少三次落地。
     */
    private fun spread(indices: IntArray, length: Int, reversed: Boolean): Double {
        var lo = Double.MAX_VALUE
        var hi = 0.0
        for (i in 0 until length - 2) {
            val a = pending[indices[i]]
            val b = pending[indices[i + 1]]
            val c = pending[indices[i + 2]]
            val r = if (reversed) (a - b) / (b - c) else (c - b) / (b - a)
            if (r < lo) lo = r
            if (r > hi) hi = r
        }
        return ln(hi / lo)
    }

    /**
     * 还没对上节奏时，从留着的声音里挑一组放进 [times]：相邻两段都在范围内、比值也都在范围内的组合里，依次比
     * 0. 四次以上落地、比值之间相差不到 [MATCH_TOLERANCE] 的优先（混进一声杂音的组合，次数多一次，比值却对不上）；
     * 1. 落地次数多的；
     * 2. 四次以上落地时，比值之间相差小的；
     * 3. 用上的二次触发少的：像二次触发的一声（[isEcho]），而它前面紧挨着的那一声没用上，
     *    或者用上了但只有两次落地、这一段没有比值可以验证；
     * 4. 中间跳过的声音少的；
     * 5. 结束得晚的；
     * 6. 开头晚的（开头之前的声音当作松手、下落途中的响声）。
     */
    private fun pick() {
        bestLength = 0
        for (start in 0 until pendingCount) {
            trial[0] = start
            extend(1)
        }
        if (bestLength == 0 && pendingCount > 0) {
            // 几声都挨得太近，凑不出一段空中时间：算听到了一次，就是第一声
            best[0] = 0
            bestLength = 1
        }
        count = bestLength
        for (i in 0 until bestLength) {
            picked[i] = best[i]
            times[i] = pending[best[i]]
        }
    }

    /** 深度优先：[trial] 的前 [length] 个已经定了，试着往后接一声。每个至少两次落地的组合都和眼下最好的比一比。 */
    private fun extend(length: Int) {
        if (length >= 2) consider(length)
        val last = trial[length - 1]
        for (next in last + 1 until pendingCount) {
            val flight = pending[next] - pending[last]
            if (!isFlight(flight)) continue
            if (length >= 2 && !isRatio(flight / (pending[last] - pending[trial[length - 2]]))) continue
            trial[length] = next
            extend(length + 1)
        }
    }

    private fun consider(length: Int) {
        var suspects = 0
        for (i in 0 until length) {
            val k = trial[i]
            if (!isEcho(k)) continue
            val checked = length >= 3 && i > 0 && trial[i - 1] == k - 1
            if (!checked) suspects++
        }
        val skips = trial[length - 1] - trial[0] + 1 - length
        val spread = if (length >= 4) spread(trial, length, reversed = false) else 0.0
        val steady = length >= 4 && spread <= ln(1 + MATCH_TOLERANCE)
        if (bestLength > 0) {
            val better = when {
                steady != bestSteady -> steady
                length != bestLength -> length > bestLength
                spread != bestSpread -> spread < bestSpread
                suspects != bestSuspects -> suspects < bestSuspects
                skips != bestSkips -> skips < bestSkips
                trial[length - 1] != best[bestLength - 1] -> trial[length - 1] > best[bestLength - 1]
                else -> trial[0] > best[0]
            }
            if (!better) return
        }
        trial.copyInto(best, 0, 0, length)
        bestLength = length
        bestSteady = steady
        bestSpread = spread
        bestSuspects = suspects
        bestSkips = skips
    }

    /** 挑出来的那组后面还有留着的声音，并且不只是二次触发。 */
    private fun leftOver(): Boolean {
        for (k in picked[count - 1] + 1 until pendingCount) if (!isEcho(k)) return true
        return false
    }

    /**
     * 留着的第 [k] 声像不像前一声的二次触发（或者前一声是紧挨着它的一声杂音，两声里只有一声是落地）：
     * 离前一声不到 [RETRIGGER_SECONDS]，也不到它前后两段间隔里较长那段的 [ECHO_FRACTION]。
     * 后一条让很矮的弹跳（几段都不到 0.2 s）不至于每一声都像二次触发。
     */
    private fun isEcho(k: Int): Boolean {
        if (k <= 0) return false
        val gap = pending[k] - pending[k - 1]
        if (gap >= RETRIGGER_SECONDS) return false
        val before = if (k >= 2) pending[k - 1] - pending[k - 2] else 0.0
        val after = if (k + 1 < pendingCount) pending[k + 1] - pending[k] else 0.0
        return gap < ECHO_FRACTION * maxOf(before, after)
    }

    private fun isFlight(flight: Double) = flight >= MIN_FLIGHT_SECONDS && flight <= MAX_FLIGHT_SECONDS

    private fun isRatio(ratio: Double) = ratio >= MIN_RATIO && ratio <= MAX_RATIO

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

        /** 一次落地触发两回时，第二回最晚在第一回之后这么久。 */
        const val RETRIGGER_SECONDS = 0.2

        /** 离前一声的间隔还不到前后两段较长那段的这么多倍，才像二次触发（见 [isEcho]）。 */
        const val ECHO_FRACTION = 0.5

        /** 相邻两段的比值高于它，算间隔没有变短。留给很弹的球和时刻误差。 */
        const val MAX_RATIO = 0.99

        /** 开头连着这么多次落地的比值都对得上，才算对上了节奏。 */
        const val LOCK_IMPACTS = 5

        /** 最大和最小的比值相差不到这么多（相对），就算对得上。 */
        const val MATCH_TOLERANCE = 0.15

        /** 上一次落地后过了「上一段 + 这么久」还没有新的一声，就数完了。 */
        const val END_MARGIN_SECONDS = 0.10

        /** 最多数这么多次落地：e = 0.9 的弹力球从 1 m 落下，弹到 0.05 s 大约 26 段。 */
        const val MAX_IMPACTS = 40

        /** 还没对上节奏时最多留这么多声；再多就丢最早的。 */
        const val MAX_PENDING = 12
    }
}
