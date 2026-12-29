package dev.toolbox.feature.hearing

import dev.toolbox.core.fixed
import kotlin.math.exp

/** 一只耳朵（或双耳同时）测完的结果。 */
sealed interface HearingOutcome {
    /** 估出来的上限在最低的 8 kHz 以下。 */
    data object BelowFloor : HearingOutcome

    /** 能听到的上限约为 [hz]。[reachedCeiling] 为真表示到了测试上限：只能说「不低于 [hz]」。 */
    data class Limit(val hz: Int, val reachedCeiling: Boolean = false) : HearingOutcome
}

/** 答过的一题：放的频率和答对没有。 */
data class HearingAnswer(val hz: Int, val correct: Boolean)

/**
 * 二选一找听力上限（不可变，纯数据，每次作答返回新的一份）。
 *
 * 每题两段里只有一段有声音，选是哪一段。听不见也有一半能蒙对，所以答对一次说明不了什么，不能「答对就升、答错就降」：
 * 那样会一直往上飘。这里对每个可能的上限算出「给出这些答案的可能性有多大」（[HearingEstimate]），下一题放在上限
 * 有四成可能低于它的频率上（两种答案都有用，又不至于一直在猜），八成把握的范围窄到 [STOP_SPAN_HZ] 以内就结束，
 * 最多 [MAX_QUESTIONS] 题。模拟出来一般二十题左右，一半的人误差在 200 Hz 以内，九成在 800 Hz 以内。
 *
 * @property answers 答过的每一题，按先后。
 * @property probeHz 现在要放的频率；结束后是最后一题的频率。
 * @property outcome 结束了才有。
 */
data class HearingSearch(
    val answers: List<HearingAnswer> = emptyList(),
    val probeHz: Int = FLOOR_HZ,
    val outcome: HearingOutcome? = null,
) {
    val finished: Boolean get() = outcome != null

    /** 回答这一题。已经结束时原样返回。 */
    fun answer(correct: Boolean): HearingSearch {
        if (finished) return this
        val all = answers + HearingAnswer(probeHz, correct)
        val estimate = HearingEstimate.of(all)
        val sure = all.size >= MIN_QUESTIONS && estimate.quantile(0.9) - estimate.quantile(0.1) <= STOP_SPAN_HZ
        if (sure || all.size >= MAX_QUESTIONS) {
            val hz = estimate.quantile(0.5)
            return copy(
                answers = all,
                outcome = when {
                    hz < FLOOR_HZ -> HearingOutcome.BelowFloor
                    hz >= CEIL_HZ -> HearingOutcome.Limit(CEIL_HZ, reachedCeiling = true)
                    else -> HearingOutcome.Limit(hz)
                },
            )
        }
        return copy(answers = all, probeHz = estimate.quantile(PROBE_QUANTILE).coerceIn(FLOOR_HZ, CEIL_HZ))
    }

    companion object {
        /** 第一题从这里开始：绝大多数人听得见，先知道要听的是什么。 */
        const val FLOOR_HZ = 8_000

        /** 和声音发生器的上限一致。 */
        const val CEIL_HZ = 20_000
        const val MIN_QUESTIONS = 8
        const val MAX_QUESTIONS = 24
        const val STOP_SPAN_HZ = 800
        const val PROBE_QUANTILE = 0.4
    }
}

/**
 * 上限在各个频率上的可能性：[STEP_HZ] 一格，从比最低题低 1 kHz 到比最高题高 1 kHz（两头之外的人也要有地方落）。
 * 开始时每一格一样可能，每答一题乘上「上限在这一格的人给出这个答案」的可能性。
 */
class HearingEstimate private constructor(private val weights: DoubleArray) {

    /** 上限不高于它的可能性达到 [q] 的那一格（Hz）。 */
    fun quantile(q: Double): Int {
        var sum = 0.0
        for (i in weights.indices) {
            sum += weights[i]
            if (sum >= q) return hzAt(i)
        }
        return hzAt(weights.lastIndex)
    }

    companion object {
        const val STEP_HZ = 100
        private const val LOW_HZ = HearingSearch.FLOOR_HZ - 1_000
        private const val HIGH_HZ = HearingSearch.CEIL_HZ + 1_000

        /** 听得见到听不见不是一刀切：频率差这么多时答对的可能性明显变化。 */
        private const val SLOPE_HZ = 200.0

        /** 听得见也会按错的比例。留一点余地，按错一次不会把结果拉偏很多。 */
        private const val LAPSE = 0.03

        private fun hzAt(index: Int) = LOW_HZ + index * STEP_HZ

        /** 上限为 [limitHz] 的人在 [hz] 这一题答对的可能性：听不见时一半，听得见时接近 1。 */
        fun chanceCorrect(hz: Int, limitHz: Int): Double =
            0.5 + 0.5 * (1 - 2 * LAPSE) / (1 + exp((hz - limitHz) / SLOPE_HZ))

        fun of(answers: List<HearingAnswer>): HearingEstimate {
            val weights = DoubleArray((HIGH_HZ - LOW_HZ) / STEP_HZ + 1) { 1.0 }
            for (answer in answers) {
                for (i in weights.indices) {
                    val p = chanceCorrect(answer.hz, hzAt(i))
                    weights[i] *= if (answer.correct) p else 1 - p
                }
            }
            val total = weights.sum()
            for (i in weights.indices) weights[i] /= total
            return HearingEstimate(weights)
        }
    }
}

/** 频率、结果的显示文字。 */
object HearingFormat {

    /** 赫兹 → 千赫，一位小数：「15.5」「16.0」。题和结果都在 100 Hz 的格子上，写出来就是准的。 */
    fun khz(hz: Int): String = fixed(hz / 1000.0, 1)

    /** 结果的读数：「16.0」；到了测试上限是「≥ 20.0」；8 kHz 以下为 null（界面上是「—」）。 */
    fun outcome(outcome: HearingOutcome?): String? = when (outcome) {
        null, HearingOutcome.BelowFloor -> null
        is HearingOutcome.Limit -> if (outcome.reachedCeiling) "≥ ${khz(outcome.hz)}" else khz(outcome.hz)
    }
}
