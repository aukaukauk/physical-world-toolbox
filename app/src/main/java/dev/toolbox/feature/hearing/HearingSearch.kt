package dev.toolbox.feature.hearing

import java.util.Locale
import kotlin.math.roundToInt

/** 一只耳朵（或双耳一起）测完的结果。 */
sealed interface HearingOutcome {
    /** 最低的 8 kHz 都没听到。 */
    data object BelowFloor : HearingOutcome

    /**
     * 能听到的上限落在 [lowHz]（最高的「听得见」）和 [highHz]（最低的「听不见」，没答过就是测试上限）之间。
     * [reachedCeiling] 为真表示一次「听不见」都没答过：上限只能说「不低于 [lowHz]」。
     */
    data class Limit(val lowHz: Int, val highHz: Int, val reachedCeiling: Boolean) : HearingOutcome
}

/**
 * 找听力上限的一问一答（不可变，纯数据，每次作答返回新的一份）。
 *
 * 第一问放 [FLOOR_HZ]：听不见就结束（[HearingOutcome.BelowFloor]）；听得见就在 [FLOOR_HZ]..[CEIL_HZ] 之间、
 * [GRID_HZ] 的格子上二分，区间缩到 [STOP_SPAN_HZ] 以内结束。格子上的二分没有随机数，答案序列和结果一一对应，
 * 最多问 [MAX_QUESTIONS] 次。
 *
 * @property probeHz 现在要放的频率；结束后是最后一问的频率。
 * @property lowHz 目前最高的「听得见」；第一问之前为 null。
 * @property highHz 目前最低的「听不见」（没答过时是 [CEIL_HZ]）；第一问之前为 null。
 * @property asked 已经答了几问。
 * @property missedAny 答过「听不见」（第一问之后）。
 * @property outcome 结束了才有。
 */
data class HearingSearch(
    val probeHz: Int = FLOOR_HZ,
    val lowHz: Int? = null,
    val highHz: Int? = null,
    val asked: Int = 0,
    val missedAny: Boolean = false,
    val outcome: HearingOutcome? = null,
) {
    val finished: Boolean get() = outcome != null

    /** 回答这一问。已经结束时原样返回。 */
    fun answer(heard: Boolean): HearingSearch {
        if (finished) return this
        val count = asked + 1
        if (lowHz == null || highHz == null) {
            if (!heard) return copy(asked = count, outcome = HearingOutcome.BelowFloor)
            return next(low = FLOOR_HZ, high = CEIL_HZ, count = count, missed = false)
        }
        return if (heard) {
            next(low = probeHz, high = highHz, count = count, missed = missedAny)
        } else {
            next(low = lowHz, high = probeHz, count = count, missed = true)
        }
    }

    private fun next(low: Int, high: Int, count: Int, missed: Boolean): HearingSearch {
        if (high - low <= STOP_SPAN_HZ) {
            return copy(
                lowHz = low,
                highHz = high,
                asked = count,
                missedAny = missed,
                outcome = HearingOutcome.Limit(low, high, reachedCeiling = !missed),
            )
        }
        return copy(probeHz = probeBetween(low, high), lowHz = low, highHz = high, asked = count, missedAny = missed)
    }

    companion object {
        const val FLOOR_HZ = 8_000

        /** 和音调发生器的上限一致。 */
        const val CEIL_HZ = 20_000
        const val GRID_HZ = 250
        const val STOP_SPAN_HZ = 500

        /** 8 kHz 那一问加五次二分（12 kHz 的区间是 48 格，每问至少减半，到 2 格以内为止）。 */
        const val MAX_QUESTIONS = 6

        /** [low] 和 [high] 中点就近对到格子上（遇半进一），夹在两端之内各留一格。 */
        fun probeBetween(low: Int, high: Int): Int {
            val mid = ((low + high) / 2.0 / GRID_HZ).roundToInt() * GRID_HZ
            return mid.coerceIn(low + GRID_HZ, high - GRID_HZ)
        }
    }
}

/** 频率、结果的显示文字。 */
object HearingFormat {

    /**
     * 赫兹 → 千赫：「15.5」「16.0」一位小数；格子上的 x.25、x.75 kHz 写两位「16.25」，不四舍五入成高 50 Hz 的数。
     */
    fun khz(hz: Int): String = String.format(Locale.ROOT, if (hz % 100 == 0) "%.1f" else "%.2f", hz / 1000.0)

    /**
     * 结果的读数：「16.0」；到了测试上限是「≥ 19.75」；8 kHz 都没听到时为 null（界面上是「—」）。
     */
    fun outcome(outcome: HearingOutcome?): String? = when (outcome) {
        null, HearingOutcome.BelowFloor -> null
        is HearingOutcome.Limit -> if (outcome.reachedCeiling) "≥ ${khz(outcome.lowHz)}" else khz(outcome.lowHz)
    }
}
