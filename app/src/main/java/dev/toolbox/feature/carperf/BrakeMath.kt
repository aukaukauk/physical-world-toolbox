package dev.toolbox.feature.carperf

import kotlin.math.max
import kotlin.math.min

/**
 * 一次卫星定位里用得到的部分。
 *
 * @property nanos 定位时刻（`elapsedRealtimeNanos` 基准）。
 * @property speed 水平速度（m/s）。
 * @property accuracy 系统给的速度精度（m/s，68%）；没给为 null。
 */
internal data class SpeedFix(val nanos: Long, val speed: Double, val accuracy: Double? = null)

/** 成绩所依据的那两次定位，速度精度怎么样。 */
internal enum class FixQuality {
    GOOD,

    /** 速度精度超过 [POOR_ACCURACY]。 */
    POOR,

    /** 系统没给速度精度。 */
    UNKNOWN;

    companion object {
        /** 速度精度（m/s）超过它就标「定位精度差」。待真机定。 */
        const val POOR_ACCURACY = 1.5

        fun of(fixes: List<SpeedFix>): FixQuality = when {
            fixes.any { it.accuracy == null } -> UNKNOWN
            fixes.any { (it.accuracy ?: 0.0) > POOR_ACCURACY } -> POOR
            else -> GOOD
        }
    }
}

/**
 * 一次刹车的结果。
 *
 * @property initialSpeed 刹车前的车速（m/s）。
 * @property distance 从踩下刹车到停下走的距离（米）。
 * @property distanceFrom100 初速不低于 100 km/h 时，从 100 km/h 刹到停的距离；否则为 null。
 * @property meanDecelG 平均减速度（g）：`v² / (2·距离)`。
 * @property folded100 按「距离和初速平方成正比」折算到 100 km/h 的距离（米）。
 * @property peakDecelG 加速度计看到的峰值减速度（g）；那时还没有支架姿态时为 null。
 * @property onsetNanos 推算的踩刹车时刻。
 * @property stopNanos 推算的停下时刻。
 */
internal data class BrakeResult(
    val initialSpeed: Double,
    val distance: Double,
    val distanceFrom100: Double?,
    val meanDecelG: Double,
    val folded100: Double,
    val quality: FixQuality,
    val onsetNanos: Long,
    val stopNanos: Long,
    val peakDecelG: Double? = null,
)

/**
 * 刹车距离：只用卫星速度算。
 *
 * 为什么不用加速度计定刹车起点：卫星速度比真实速度晚（晚多少不知道），用加速度计的起点去积分晚到的速度曲线，
 * 会多算「初速 × 延迟」这么长；全用卫星速度时整条曲线一起晚，面积不变。
 */
internal object BrakeMath {

    /** 一次定位比上一次少这么多（m/s）才算明显下降；要连续两个间隔都下降（第二次之前已经停下的也算）。 */
    const val DROP = 1.0

    /** 低于它（m/s）算停下。 */
    const val STOP_SPEED = 0.5

    /** 停下之前速度回升超过它（m/s）：松了刹车，作废。 */
    const val REBOUND = 0.5

    /** 刹车前至少这么快（m/s，30 km/h）才测。 */
    const val MIN_START_SPEED = 30.0 / 3.6

    /** 相邻两次定位隔得比这久（纳秒）：定位断了，作废。 */
    const val MAX_GAP_NANOS = 2_500_000_000L

    /** 最后一段按末段斜率外推到 0，最多外推这么久（纳秒）。 */
    const val MAX_EXTRAPOLATE_NANOS = 1_500_000_000L

    /**
     * 第一次「连续两个间隔都明显下降」时，第一个明显下降的定位下标 k（`v_k < v_{k−1} − 1` 且 `v_{k+1} < v_k − 1`）。
     * 下一次定位已经低于 [STOP_SPEED] 时第二个间隔降多少都算：急刹一秒左右就停了，定位只跟上一次下降。
     * 没有时为 null。
     */
    fun onsetIndex(fixes: List<SpeedFix>): Int? {
        for (k in 1 until fixes.size - 1) {
            if (isOnset(fixes, k)) return k
        }
        return null
    }

    fun isOnset(fixes: List<SpeedFix>, k: Int): Boolean =
        k >= 1 && k + 1 < fixes.size &&
            fixes[k].speed < fixes[k - 1].speed - DROP &&
            (fixes[k + 1].speed < fixes[k].speed - DROP || fixes[k + 1].speed < STOP_SPEED)

    /** 刹车前的车速：明显下降之前三次定位里最快的。 */
    fun cruiseSpeed(fixes: List<SpeedFix>, k: Int): Double {
        var v = 0.0
        for (i in max(0, k - 3) until k) v = max(v, fixes[i].speed)
        return v
    }

    /** 找到刹车起点再分析，见 [analyzeFrom]。 */
    fun analyze(fixes: List<SpeedFix>): BrakeResult? = onsetIndex(fixes)?.let { analyzeFrom(fixes, it) }

    /**
     * 从第 [k] 次定位开始明显下降的一次刹车。没停下、停下之前速度回升、或中间定位断了时返回 null。
     *
     * 1. 起点：`vCruise` = 下降前三次里最快的，`aB = (v_k − v_{k+1}) / Δt`，
     *    `tOn = t_k − (vCruise − v_k)/aB`，夹在 `[t_{k−2}, t_k]`。直接取「下降前最后一次定位」会少算约 3 m（1 Hz 时）。
     *    第 k+1 次已经停下时，这一段只量到刹车的一部分，`aB` 偏小；改取它和前一段下降率里大的那个。
     * 2. 折线：`(tOn, vCruise)`、`(t_k, v_k)`、之后每次定位，直到速度低于 [STOP_SPEED]；最后一点按末段斜率外推到 0
     *    （最多 1.5 s，也不超过那次低于 0.5 的定位）。
     * 3. 距离 = 折线下的面积；初速不低于 100 km/h 时，100→0 取折线越过 100 km/h 之后的面积。
     */
    fun analyzeFrom(fixes: List<SpeedFix>, k: Int): BrakeResult? {
        if (!isOnset(fixes, k)) return null
        // 起点之前的几次也不能断
        for (i in max(1, k - 2)..k + 1) {
            if (fixes[i].nanos - fixes[i - 1].nanos !in 1..MAX_GAP_NANOS) return null
        }
        val vCruise = cruiseSpeed(fixes, k)
        val fk = fixes[k]
        val next = fixes[k + 1]
        var aB = (fk.speed - next.speed) / ((next.nanos - fk.nanos) / 1e9)
        if (next.speed < STOP_SPEED) {
            // 下一次已经停下：车在这一段里（或更早）就停了，这一段只量到刹车的一部分，前一段也一样，
            // 两个下降率都不会比真实的大，取大的那个；只用这一段时起点往回推得太早，距离会多算到近一倍
            val prev = fixes[k - 1]
            aB = max(aB, (prev.speed - fk.speed) / ((fk.nanos - prev.nanos) / 1e9))
        }
        val back = ((vCruise - fk.speed) / aB * 1e9).toLong()
        val tOn = (fk.nanos - back).coerceIn(fixes[max(0, k - 2)].nanos, fk.nanos)

        // 停下的那次定位；之前不许回升、不许断
        var stop = -1
        var lowest = fk.speed
        for (i in k + 1 until fixes.size) {
            val f = fixes[i]
            if (f.nanos - fixes[i - 1].nanos !in 1..MAX_GAP_NANOS) return null
            if (f.speed > lowest + REBOUND) return null
            lowest = min(lowest, f.speed)
            if (f.speed < STOP_SPEED) {
                stop = i
                break
            }
        }
        if (stop < 0) return null

        // 折线的点
        val times = ArrayList<Long>(stop - k + 3)
        val speeds = ArrayList<Double>(stop - k + 3)
        times += tOn
        speeds += vCruise
        for (i in k until stop) {
            if (fixes[i].nanos <= times.last()) continue
            times += fixes[i].nanos
            speeds += fixes[i].speed
        }
        // 末段斜率外推到 0
        val lastT = times.last()
        val lastV = speeds.last()
        val slope = if (times.size >= 2) {
            (speeds[speeds.size - 2] - lastV) / ((lastT - times[times.size - 2]) / 1e9)
        } else {
            0.0
        }
        var dtStop = fixes[stop].nanos - lastT
        if (slope > 0.0) dtStop = min(dtStop, (lastV / slope * 1e9).toLong())
        dtStop = dtStop.coerceIn(0L, MAX_EXTRAPOLATE_NANOS)
        times += lastT + dtStop
        speeds += 0.0

        val distance = area(times, speeds, fromIndex = 0, startT = times[0], startV = speeds[0])
        if (distance <= 0.0) return null
        val from100 = if (vCruise >= PerfMath.SPEED_100) areaAfterFalling(times, speeds, PerfMath.SPEED_100) else null
        return BrakeResult(
            initialSpeed = vCruise,
            distance = distance,
            distanceFrom100 = from100,
            meanDecelG = PerfMath.toG(vCruise * vCruise / (2 * distance)),
            folded100 = distance * (PerfMath.SPEED_100 / vCruise) * (PerfMath.SPEED_100 / vCruise),
            quality = FixQuality.of(listOf(fixes[k - 1], fk)),
            onsetNanos = tOn,
            stopNanos = times.last(),
        )
    }

    /** 折线从点 [fromIndex] 起的面积（米），第一段从 `(startT, startV)` 开始。 */
    private fun area(times: List<Long>, speeds: List<Double>, fromIndex: Int, startT: Long, startV: Double): Double {
        var sum = 0.0
        var t = startT
        var v = startV
        for (i in fromIndex + 1 until times.size) {
            sum += (v + speeds[i]) * 0.5 * ((times[i] - t) / 1e9)
            t = times[i]
            v = speeds[i]
        }
        return sum
    }

    /** 折线第一次降到 [target] 之后的面积。 */
    private fun areaAfterFalling(times: List<Long>, speeds: List<Double>, target: Double): Double? {
        for (i in 1 until times.size) {
            val v0 = speeds[i - 1]
            val v1 = speeds[i]
            if (v0 >= target && v1 < target) {
                val frac = (v0 - target) / (v0 - v1)
                val t = times[i - 1] + ((times[i] - times[i - 1]) * frac).toLong()
                return area(times, speeds, fromIndex = i - 1, startT = t, startV = target)
            }
        }
        return null
    }
}
